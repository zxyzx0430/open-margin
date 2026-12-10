"""Evaluate actual Asgi endpoints and reconciliation against isolated SQLite."""
import argparse
from copy import deepcopy
import json
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager, ExitStack
from datetime import datetime, timezone
import importlib.metadata
import logging
import os
from pathlib import Path
import platform
import sqlite3
import sys
import tempfile
from time import perf_counter
from zoneinfo import ZoneInfo
from unittest.mock import patch

from eval_data import ROOT, envelope, json_write, load_dataset, result

NOW = 1795062000000
DEVICE = {"X-Device-Token": "synthetic-eval-device"}
ADMIN = {"X-Admin-Token": "synthetic-eval-admin"}
SYNC = "/api/v2/sync"
V1 = "/api/v1/transactions/batch"
CLIENT_ID = "public-eval-client"


def wallos_scope(wallos_api, standin):
    stack = ExitStack()
    for name in ("get_all", "add", "edit", "delete"):
        stack.enter_context(patch.object(wallos_api, name, getattr(standin, name)))
    return stack


class Backend:
    def __init__(self, core, oauth, integration, backup, wallos, fake_wallos, client):
        self.core, self.oauth, self.integration = core, oauth, integration
        self.backup, self.wallos, self.fake_wallos, self.client = backup, wallos, fake_wallos, client

    @contextmanager
    def isolate(self, directory):
        from wallos_ledger import __name__ as ledger_name
        import sys
        self.core.DB = directory / "finance.sqlite3"
        self.oauth.OAUTH_DB = directory / "oauth.sqlite3"
        self.oauth.WALLOS_DB = self.wallos.WALLOS_DB = directory / "wallos.sqlite3"
        ledger = sys.modules[ledger_name]
        with closing(sqlite3.connect(self.oauth.WALLOS_DB)) as db, db:
            db.execute("CREATE TABLE user(id INTEGER PRIMARY KEY, username TEXT, password TEXT)")
            db.execute("INSERT INTO user VALUES(1,'synthetic-owner','synthetic-credential-version')")
        if hasattr(ledger, "WALLOS_DB"):
            ledger.WALLOS_DB = self.oauth.WALLOS_DB
        try:
            yield
        finally:
            self.core._DB_INITIALIZED.discard(str(self.core.DB.resolve()))

    def event(self, key, amount, **changes):
        return {"event_id": f"eval:fictional:{key}", "timestamp_ms": NOW,
                "amount_cents": amount, "direction": "EXPENSE", "currency": "CNY",
                "source": "WECHAT", "category": "FOOD", "merchant": "North Pier Deli", **changes}

    def row(self, event):
        with self.core.db_connection() as db:
            return db.execute("SELECT * FROM transactions WHERE event_id=?",
                              (event["event_id"],)).fetchone()

    def rows(self):
        with self.core.db_connection() as db:
            return [dict(row) for row in db.execute("SELECT * FROM transactions ORDER BY event_id")]

    def batch(self, events):
        return self.client.post(V1, headers=DEVICE, json={"events": events})

    def push(self, key, event, revision=0, action="upsert"):
        op = {"mutation_id": f"public-eval-{key}", "event_id": event["event_id"],
              "base_revision": revision, "action": action}
        if action == "upsert":
            op["record"] = {k: v for k, v in event.items() if k != "event_id"}
        response = self.client.post(SYNC + "/push", headers=DEVICE, json={"operations": [op]})
        if response.status_code != 200:
            return {"status": f"HTTP_{response.status_code}"}
        return response.json()["results"][0]

    def pull(self, **params):
        response = self.client.get(SYNC + "/changes", params=params, headers=DEVICE)
        response.raise_for_status()
        return response.json()

    def csv(self, data):
        return self.client.post("/api/v1/reconciliation/import-csv", headers=ADMIN,
                                files={"file": ("evaluation.csv", data.encode("utf-8-sig"), "text/csv")})

    def standard_csv(self, spec):
        initial = self.csv(spec["data"])
        replay = self.csv(spec["data"])
        actual = {"status": initial.status_code, "reimport_status": replay.status_code}
        if initial.is_success:
            actual["count"] = initial.json()["imported_rows"]
        if replay.is_success:
            actual["reimport_count"] = replay.json()["imported_rows"]
        with self.core.db_connection() as db:
            row = db.execute("SELECT amount_cents,direction,merchant,timestamp_ms FROM statement_rows ORDER BY id LIMIT 1").fetchone()
            if row:
                actual.update({key: row[key] for key in ("amount_cents", "direction", "merchant")})
                actual["occurred_date"] = datetime.fromtimestamp(
                    row["timestamp_ms"] / 1000, ZoneInfo("Asia/Shanghai")).date().isoformat()
        return actual

    def reconcile(self, spec):
        for i, tx in enumerate(spec["transactions"]):
            self.push(f"statement-{i}", self.event(
                f"statement-{i}", spec["amount"], direction=spec["direction"],
                timestamp_ms=NOW + tx["offset"], merchant=tx["merchant"],
            ))
        imported = self.csv(spec["data"])
        review = self.client.get("/api/v1/reconciliation/review", headers=ADMIN)
        if not imported.is_success or not review.is_success:
            return {"status": [imported.status_code, review.status_code]}
        items = review.json()["items"]
        return {"expected_action": items[0]["status"] if items else "EMPTY",
                "statuses": [row["status"] for row in items],
                "candidate_count": len(items[0]["candidate_ids"]) if items else 0}

    def server_backup(self, spec):
        for i, amount in enumerate(spec["amounts"]):
            event = self.event(
                f"backup-{i}", amount, timestamp_ms=NOW + 300000 * i,
                direction="INCOME" if spec["scenario"] == "server_mixed_direction" and i == 1 else "EXPENSE",
                currency="USD" if spec["scenario"] == "server_multi_currency" and i == 1 else "CNY",
                merchant=f"Backwater Market {i + 1}",
            )
            # Legacy v1 permits historical zero-cent records; v2 correctly rejects new zero amounts.
            # Seed via the actual legacy API so the backup scenario evaluates existing records.
            if amount == 0:
                response = self.batch([event])
                if response.status_code != 200 or response.json().get("inserted") != 1:
                    raise RuntimeError("legacy backup fixture failed to seed")
            else:
                if self.push(f"backup-{i}", event).get("status") != "applied":
                    raise RuntimeError("backup fixture failed to seed")
        before = self.rows()
        original = self.core.DB
        restored = original.with_name("restore.sqlite3")
        self.backup.snapshot_one(original, restored, mark_finance_restore=True)
        self.core.DB = restored
        try:
            after = self.rows()
            self.core._DB_INITIALIZED.discard(str(restored.resolve()))
        finally:
            self.core.DB = original
        wanted = {f"eval:fictional:backup-{i}": amount for i, amount in enumerate(spec["amounts"])}
        observed = {row["event_id"]: row["amount_cents"] for row in after}
        deviation = sum(abs(wanted.get(k, 0) - observed.get(k, 0)) for k in wanted.keys() | observed.keys())
        return {"backup_fidelity": before == after and wanted == observed,
                "backup_amount_deviation_cents": deviation, "before_count": len(before),
                "after_count": len(after)}

    def subscription(self, scenario, amount):
        standin = self.fake_wallos()
        attempts = []

        def add(*args, **kwargs):
            identity = kwargs.get("creation_key")
            attempts.append(identity)
            value = standin.add(*args, **kwargs)
            if scenario == "subscription_503" and len(attempts) == 1:
                raise self.wallos.WallosError("Synthetic timeout after commit")
            return value

        payload = {"items": [{"sync_uuid": "eval-fictional-sub",
                              "name": "East Bank Bicycle Storage",
                              "amount_cents": amount, "currency": "CNY", "cadence": "monthly",
                              "next_due_ms": 1796054400000, "updated_at_ms": NOW, "base_revision": 0}],
                   "protocol_version": 2}
        with wallos_scope(self.wallos, standin), patch.object(self.wallos, "add", add):
            replies = [self.client.post(SYNC + "/subscriptions/push", headers=DEVICE, json=payload)
                       for _ in range(3)]
        status = [r.status_code for r in replies]
        last = replies[-1].json()
        snapshot = last.get("items", [])
        correct = sum(row["amount_cents"] == amount for row in snapshot)
        count = len(standin.rows)
        return {"ok": status == ([503, 200, 200] if scenario == "subscription_503" else [200, 200, 200])
                and correct == 1 and len(snapshot) == 1,
                "loss": max(0, 1 - correct), "duplicate_creation": max(0, count-1),
                "statuses": status, "wallos_rows": count, "add_attempts": len(attempts)}

    def sync(self, spec):
        name, amount = spec["scenario"], spec["amount"]
        if name.startswith("subscription_"):
            return self.subscription(name, amount)
        event = self.event("first", amount)
        if name == "batch_201":
            # Exercise an actual 201-record upload, not three toy records.
            events = [self.event(f"bulk-{i:03}", amount+i, timestamp_ms=NOW+i*121000) for i in range(201)]
            oversize = self.batch(events)
            empty_after_rejection = len(self.rows()) == 0
            chunks = [events[i:i+100] for i in range(0, len(events), 100)]
            responses = [self.batch(chunk) for chunk in chunks]
            replay = [self.batch(chunk) for chunk in chunks]
            statuses = [r.status_code for r in responses]
            replay_statuses = [r.status_code for r in replay]
            inserted = sum(r.json().get("inserted", 0) for r in responses if r.is_success)
            replay_inserted = sum(r.json().get("inserted", 0) for r in replay if r.is_success)
            invariant = (oversize.status_code == 422 and empty_after_rejection
                         and statuses == [200, 200, 200] and replay_statuses == [200, 200, 200]
                         and inserted == 201 and replay_inserted == 0)
            return self.sync_outcome(events, invariant, oversize_status=oversize.status_code,
                                     chunk_sizes=[len(c) for c in chunks], statuses=statuses,
                                     inserted=inserted, replay_inserted=replay_inserted)
        if name == "month_timezone":
            month_start, month_end = self.integration.boundaries("2026-11")
            expected = int(datetime(2026, 10, 31, 16, tzinfo=timezone.utc).timestamp()*1000)
            return self.sync_outcome([], month_start == expected and month_end-month_start == 30*86400000,
                                     month_start_ms=month_start, month_end_ms=month_end)
        if name == "delete_before_upload":
            deleted = self.push("pre-delete", event, action="delete")
            response = self.batch([event])
            body = response.json()
            journal = self.pull()["items"]
            return self.sync_outcome([], deleted["status"] == "applied" and response.status_code == 200
                                     and body.get("inserted") == 0 and body.get("already_present") == 1
                                     and bool(journal) and journal[-1]["action"] == "delete",
                                     upload_status=response.status_code, inserted=body.get("inserted"))
        if name == "date_flag_legacy":
            event["event_time_needs_confirmation"] = True
        created = self.push("create", event)
        if created.get("status") != "applied":
            return self.sync_outcome([event], False, create_status=created["status"])
        revision = created["revision"]
        if name == "push_replay":
            replay = self.push("create", event)
            return self.sync_outcome([event], replay.get("replayed") is True and replay.get("revision") == revision,
                                     replayed=replay.get("replayed"))
        if name == "changed_mutation":
            rejected = self.push("create", {**event, "amount_cents": amount+32})
            return self.sync_outcome([event], rejected["status"] == "HTTP_409", response=rejected["status"])
        if name == "edit_mid_upload":
            local = {**event, "amount_cents": amount+69}
            tx_id = self.row(event)["id"]
            self.integration.edit_transaction(tx_id, self.integration.Edit(amount_cents=amount+104))
            stale = self.push("offline-update", local, revision)
            return self.sync_outcome([{**event, "amount_cents": amount+104}], stale["status"] == "conflict",
                                     response=stale["status"])
        if name == "competing_updates":
            changes = [{**event, "amount_cents": amount+delta} for delta in (128, 313)]
            def send(item):
                index, change = item
                return self.push(f"worker-{index}", change, revision)
            with ThreadPoolExecutor(max_workers=2) as pool:
                responses = list(pool.map(send, enumerate(changes)))
            status = sorted(row["status"] for row in responses)
            winners = [event for event, response in zip(changes, responses) if response["status"] == "applied"]
            return self.sync_outcome(winners if len(winners) == 1 else [event],
                                     status == ["applied", "conflict"], statuses=status)
        if name in {"tombstone_resurrection", "replay_after_delete", "delete_id_reuse"}:
            old_id = self.row(event)["id"]
            deleted = self.push("delete", event, revision, action="delete")
            if name == "delete_id_reuse":
                replacement = self.event("replacement", amount+3)
                self.push("replacement", replacement)
                new_row = self.row(replacement)
                return self.sync_outcome([replacement], deleted["status"] == "applied"
                                         and new_row is not None and new_row["id"] > old_id,
                                         previous_id=old_id, replacement_id=new_row["id"] if new_row else None)
            replay = (self.push("stale", event, revision) if name == "tombstone_resurrection"
                      else self.push("create", event))
            return self.sync_outcome([], deleted["status"] == "applied" and (
                replay["status"] == "conflict" if name == "tombstone_resurrection"
                else replay.get("replayed") is True),
                replay_status=replay["status"])
        if name in {"concurrent_over_refund", "refund_unlink"}:
            return self.refund(name, event)
        if name == "cursor_paging":
            others = [self.event(f"page-{i}", amount+i+1) for i in range(3)]
            for i, item in enumerate(others):
                self.push(f"page-{i}", item)
            seen, cursor = [], 0
            for _ in range(5):
                page = self.pull(since=cursor, limit=2)
                seen.extend(item["event_id"] for item in page["items"])
                cursor = page["cursor"]
                if not page["items"]:
                    break
            ids = {item["event_id"] for item in [event, *others]}
            return self.sync_outcome([event, *others], len(seen) == len(ids) and set(seen) == ids,
                                     pulled_events=len(seen),
                                     lost_from_pull=len(ids-set(seen)), repeated_in_pull=len(seen)-len(set(seen)))
        if name == "excluded_roundtrip":
            reply = self.push("exclude", {**event, "review_status": "excluded"}, revision)
            pulled = self.pull(since=revision)["items"]
            status = pulled[0]["record"]["review_status"] if pulled else None
            return self.sync_outcome([{**event, "review_status": "excluded"}],
                                     reply["status"] == "applied" and status == "excluded", review_status=status)
        if name == "date_flag_legacy":
            legacy = {k: v for k, v in event.items() if k != "event_time_needs_confirmation"}
            before = self.pull()["items"]
            response = self.batch([legacy])
            after = self.pull()["items"]
            flag = bool(self.row(event)["event_time_needs_confirmation"])
            invariant = (response.status_code == 200 and response.json().get("already_present") == 1
                         and flag and after == before and bool(after[-1]["record"]["event_time_needs_confirmation"]))
            return self.sync_outcome([event], invariant, upload_status=response.status_code, date_flag=flag)
        if name in {"restore_epoch", "new_db_identity"}:
            former = self.pull()
            original = self.core.DB
            restored = original.with_name("other.sqlite3")
            if name == "restore_epoch":
                self.backup.snapshot_one(original, restored, mark_finance_restore=True)
            self.core.DB = restored
            try:
                current = self.pull()
                return self.sync_outcome([event] if name == "restore_epoch" else [],
                                         former["server_id"] != current["server_id"],
                                         identity_changed=former["server_id"] != current["server_id"],
                                         head_revision=current["head_revision"])
            finally:
                self.core._DB_INITIALIZED.discard(str(restored.resolve()))
                self.core.DB = original
        raise ValueError("unsupported sync operation")

    def sync_outcome(self, events, invariant, **evidence):
        expected = {row["event_id"]: row for row in events}
        observed = {row["event_id"]: row for row in self.rows()}
        changed = sum(any(observed.get(key, {}).get(k) != v for k, v in row.items())
                      for key, row in expected.items())
        loss = changed + evidence.get("lost_from_pull", 0)
        copies = len(observed.keys() - expected.keys()) + evidence.get("repeated_in_pull", 0)
        return {"loss": loss, "duplicate_creation": copies, "ok": invariant and loss == copies == 0,
                "ledger_count": len(observed), **evidence}

    def refund(self, name, event):
        from fastapi import HTTPException
        income_amount = event["amount_cents"] * 3 // 5
        incomes = [self.event(f"refund-{i}", income_amount, direction="INCOME") for i in range(2)]
        for i, item in enumerate(incomes):
            self.push(f"refund-{i}", item)
        tx_id = self.row(event)["id"]
        candidates = [self.row(item)["id"] for item in incomes]

        def link(refund_id):
            try:
                self.integration.refund(self.integration.Refund(
                    original_tx_id=tx_id, refund_tx_id=refund_id, amount_cents=income_amount))
                return 200
            except HTTPException as exc:
                return exc.status_code

        if name == "refund_unlink":
            code = link(candidates[0])
            self.integration.unlink_refund(candidates[0])
            wanted = 0
            invariant = code == 200 and self.row(incomes[0])["review_status"] == "unverified"
            statuses = [code]
        else:
            with ThreadPoolExecutor(max_workers=2) as pool:
                statuses = sorted(pool.map(link, candidates))
            wanted = income_amount
            invariant = statuses == [200, 422]
        with self.core.db_connection() as db:
            total = db.execute("SELECT COALESCE(SUM(amount_cents),0) FROM refund_links").fetchone()[0]
        return self.sync_outcome([event, *incomes], invariant and total == wanted,
                                 statuses=statuses, linked_cents=total)

    def mcp(self, spec):
        from mcp_access import TOOL_SCOPES, required_scope
        tool, scope = spec["tool"], spec["scope"]
        with self.oauth.store() as db:
            db.execute("INSERT INTO clients VALUES(?,?,?,?,?)", (CLIENT_ID, "[]", "Synthetic client", 1, 1))
            version = self.oauth.owner_credential_version()
            if not version:
                raise RuntimeError("temporary OAuth owner not initialized")
            tokens = {s: self.oauth.new_tokens(db, CLIENT_ID, s, self.oauth.RESOURCE, version)["access_token"]
                      for s in ("finance:read", "finance:write", "finance:delete",
                                "finance:read finance:write",
                                "finance:read finance:write finance:delete")}
        tokens["admin"] = ADMIN["X-Admin-Token"]

        def rpc(grant, method, params):
            return self.client.post("/mcp/", headers={
                "Authorization": "Bearer " + tokens[grant], "Accept": "application/json, text/event-stream",
                "MCP-Protocol-Version": "2025-06-18",
            }, json={"jsonrpc": "2.0", "id": 2, "method": method, "params": params})

        catalog = rpc("admin", "tools/list", {})
        tools = catalog.json().get("result", {}).get("tools", []) if catalog.is_success else []
        names = {entry["name"] for entry in tools}

        scoped_catalog = rpc(scope, "tools/list", {})
        scoped_tools = (scoped_catalog.json().get("result", {}).get("tools", [])
                        if scoped_catalog.is_success else [])
        scoped_names = {entry["name"] for entry in scoped_tools}
        expected_scoped_names = {name for name, scope_required in TOOL_SCOPES.items()
                                 if scope_required in scope.split()}
        descriptor = next((entry for entry in scoped_tools if entry["name"] == tool), {})
        # Pick a grant that genuinely lacks the required scope, whatever the
        # split happens to be: read-only for writes/deletes, write-only for reads.
        other = ("finance:write" if scope == "finance:read"
                 else "finance:read")
        fixture = self.event("mcp-ledger", 1910)
        ref = self.event("mcp-refund", 336, direction="INCOME")
        self.push("ledger", fixture)
        self.push("refund", ref)
        first, second = self.row(fixture)["id"], self.row(ref)["id"]
        standin = self.fake_wallos()
        subscription = standin.add("Riverside workshop", 2415, "CNY", "monthly", 1796054400000)
        arguments = {
            "spending_summary": {"start_ms": NOW-1000, "end_ms": NOW+1000},
            "get_monthly_budget": {"month": "2026-11"},
            "add_subscription": {"name": "Harbor gym", "amount_cents": 6050, "currency": "CNY",
                                 "cadence": "monthly", "next_due_ms": 1796054400000},
            "edit_subscription": {"subscription_id": subscription, "amount_cents": 2620},
            "edit_record": {"tx_id": first, "amount_cents": 2225},
            "register_merchant_rule": {"needle": "North Pier", "category": "FOOD"},
            "link_refund": {"original_tx_id": first, "refund_tx_id": second, "amount_cents": 336},
            "delete_subscription": {"subscription_id": subscription, "confirm": True},
            "add_record": {"request_id": "3114aacf-a0ca-4c63-b11a-f4b65089cb32",
                           "timestamp_ms": NOW+987000, "amount_cents": 793, "merchant": "Harbor kiosk"},
            "exclude_record": {"tx_id": first}, "delete_record": {"tx_id": first, "confirm": True},
            "set_monthly_budget": {"month": "2026-11", "amount_cents": 169900},
        }
        params = {"name": tool, "arguments": arguments.get(tool, {})}
        def ledger_snapshot():
            with self.core.db_connection() as db:
                return tuple(db.iterdump())

        def tool_contents(response):
            if response is None or not response.is_success:
                return False, []
            payload = response.json().get("result", {})
            representations = []
            if isinstance(payload.get("structuredContent"), dict):
                representations.append(payload["structuredContent"])
            for block in payload.get("content", []):
                if block.get("type") == "text":
                    try:
                        value = json.loads(block["text"])
                    except (KeyError, ValueError):
                        continue
                    if isinstance(value, dict):
                        representations.append(value)
            succeeded = bool(representations) and not payload.get("isError") and all(
                "error" not in value for value in representations)
            # Tools answer with the uniform envelope, so the fields a caller
            # reads live under data. Expose that level too: the redaction checks
            # look for a specific key, and it is no longer top-level.
            for value in list(representations):
                if isinstance(value.get("data"), dict):
                    representations.append(value["data"])
            return succeeded, representations

        before, wallos_before = ledger_snapshot(), deepcopy(standin.rows)
        with wallos_scope(self.wallos, standin):
            denied = rpc(other, "tools/call", params)
            unchanged = before == ledger_snapshot() and standin.rows == wallos_before
            allowed = rpc(scope, "tools/call", params)
            replay = rpc(scope, "tools/call", params) if tool == "add_record" else None
            control_args = dict(params["arguments"])
            if tool == "add_subscription":
                control_args["name"] = "Harbor annex gym"
            if tool == "delete_subscription":
                control_args["subscription_id"] = standin.add(
                    "South wharf library", 1890, "CNY", "monthly", 1796054400000)
            control = (rpc("finance:read finance:write finance:delete", "tools/call",
                           {"name": tool, "arguments": control_args})
                       if tool in {"add_subscription", "edit_subscription", "delete_subscription", "add_record"}
                       else None)
        succeeded, response_data = tool_contents(allowed)
        replay_ok, replay_data = tool_contents(replay)
        control_ok, control_data = tool_contents(control)
        redacted_keys = {"add_subscription": "subscription", "edit_subscription": "subscription",
                         "delete_subscription": "deleted_subscription", "add_record": "current_record_differs"}
        key = redacted_keys.get(tool)
        leak = key is not None and any(key in data for data in response_data + replay_data)
        redaction_checked = (key is not None and succeeded and (replay is None or replay_ok)
                             and control_ok and any(key in data for data in control_data))
        return {"authorized_status": allowed.status_code, "denied_status": denied.status_code,
                "registered": names == set(TOOL_SCOPES) and scoped_names == expected_scoped_names and
                tool in scoped_names and
                required_scope({"method": "tools/call", "params": params}) == scope and
                descriptor.get("annotations", {}).get("readOnlyHint") is (scope == "finance:read"),
                "unauthorized_access": int(denied.status_code != 403 or not unchanged or leak),
                "catalog_tool_count": len(tools), "catalog_only": sorted(names-set(TOOL_SCOPES)),
                "policy_only": sorted(set(TOOL_SCOPES)-names), "redaction_checked": redaction_checked,
                "tool_succeeded": succeeded}


def execute(owned):
    with tempfile.TemporaryDirectory(prefix="open-margin-eval-") as raw:
        root = Path(raw)
        env = {
            "FINANCE_DATA_DIR": str(root), "FINANCE_DB": str(root/"empty.sqlite3"),
            "FINANCE_OAUTH_DB": str(root/"empty-oauth.sqlite3"),
            "FINANCE_WALLOS_DB": str(root/"empty-wallos.sqlite3"),
            "FINANCE_BACKUP_DIR": str(root/"backups"), "FINANCE_TIMEZONE": "Asia/Shanghai",
            "FINANCE_PUBLIC_URL": "https://finance.example.com/finance",
            "FINANCE_DEVICE_TOKEN": DEVICE["X-Device-Token"], "FINANCE_ADMIN_TOKEN": ADMIN["X-Admin-Token"],
            "WALLOS_API_URL": "http://127.0.0.1:1", "FINANCE_WALLOS_OWNER_ID": "1",
            "FINANCE_WALLOS_LEDGER_TOKEN": "synthetic-wallos-bridge",
        }
        with patch.dict(os.environ, env, clear=True):
            sys.path[:0] = [str(ROOT / "backend"), str(ROOT / "deploy")]
            from fastapi.testclient import TestClient
            import app as core
            import oauth_support as oauth
            import integration
            import backup
            import wallos_api
            from test_subscription_sync import FakeWallos
            for logger in ("httpx", "mcp"):
                logging.getLogger(logger).setLevel(logging.WARNING)
            with TestClient(core.app, base_url="http://127.0.0.1:8767", follow_redirects=False) as client:
                backend = Backend(core, oauth, integration, backup, wallos_api, FakeWallos, client)
                for case in owned:
                    tick = perf_counter()
                    op = case["input"]["op"]
                    folder = root / case["id"]
                    folder.mkdir()
                    try:
                        with backend.isolate(folder):
                            actual = getattr(backend, op)(case["input"])
                        yield result(case, f"backend/{op}", actual, duration_ms=round((perf_counter()-tick)*1000, 3))
                    except Exception as exc:
                        name = type(exc).__name__
                        # Keep reports free of paths, exception payloads, SQL data, and credentials.
                        yield result(case, f"backend/{op}", status="error",
                                     error=f"{op} raised {name}",
                                     duration_ms=round((perf_counter()-tick)*1000, 3))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    cases = [case for case in load_dataset() if case["subset"] != "08"]
    owned = [case for case in cases if case["owner"] == "backend"]
    try:
        results = list(execute(owned))
    except (ImportError, RuntimeError, OSError) as exc:
        print(f"Backend startup error: {type(exc).__name__}: {exc}", file=sys.stderr)
        results = [result(case, "backend", status="error",
                          error=f"backend setup raised {type(exc).__name__}") for case in owned]
    report = envelope(cases, results, python=platform.python_version(),
                      sqlite=sqlite3.sqlite_version,
                      packages={name: importlib.metadata.version(name)
                                for name in ("fastapi", "starlette", "mcp", "httpx")})
    json_write(args.out, report)
    print(f"Backend results: {sum(row['status'] == 'executed' for row in results)}/{len(owned)} executed")
    return int(any(row["status"] != "executed" for row in results))


if __name__ == "__main__":
    raise SystemExit(main())
