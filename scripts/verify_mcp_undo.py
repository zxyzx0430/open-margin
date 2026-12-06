"""AC-20261206-13 evidence: undo one batch write, one import and one deletion.

Every call goes through the real HTTP MCP endpoint with OAuth tokens. Each
scenario records the ledger id set and total before, after and after undo.
The deletion scenario also pulls the sync journal through the device endpoint
to show the restored record arrives as a newer upsert than the tombstone.

Usage (from the repository root):

    python scripts/verify_mcp_undo.py \
      --output docs/evidence/2026-12-06-ac13-undo
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import sys
import tempfile
import uuid
from pathlib import Path
from unittest.mock import patch

REPO_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO_ROOT / "backend"))

os.environ.setdefault("FINANCE_BACKUP_DIR", str(REPO_ROOT / ".tmp-ac13-backups"))

from fastapi.testclient import TestClient  # noqa: E402

import app as core  # noqa: E402
import ledger_catalog  # noqa: E402
import mcp_access  # noqa: E402
import oauth_support as oauth  # noqa: E402

TS = 1791756000000
DEVICE_TOKEN = "ac13-evidence-device-token"


def _json(path: Path, value) -> None:
    path.write_bytes((json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))


def _rpc(client: TestClient, token: str, payload: dict) -> tuple[int, dict]:
    response = client.post("/mcp/", headers={
        "Authorization": "Bearer " + token,
        "Accept": "application/json, text/event-stream",
        "Content-Type": "application/json",
        "MCP-Protocol-Version": "2025-06-18",
    }, json=payload)
    return response.status_code, response.json()


def _tool(client: TestClient, token: str, name: str, arguments: dict) -> tuple[int, dict]:
    status, body = _rpc(client, token, {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                                        "params": {"name": name, "arguments": arguments}})
    result = (body.get("result") or {}).get("content") or [{}]
    text = result[0].get("text")
    return status, (json.loads(text) if text else body)


def _ledger_state() -> dict:
    with core.db_connection() as db:
        rows = [dict(row) for row in db.execute(
            """SELECT id,event_id,amount_cents,merchant,category,direction
               FROM transactions ORDER BY id""")]
    return {"ids": [row["id"] for row in rows], "count": len(rows),
            "total_cents": sum(row["amount_cents"] for row in rows), "items": rows}


def _compare(before: dict, after: dict) -> dict:
    return {
        "ids_equal": before["ids"] == after["ids"],
        "count_equal": before["count"] == after["count"],
        "total_cents_equal": before["total_cents"] == after["total_cents"],
        "before": {"ids": before["ids"], "count": before["count"],
                   "total_cents": before["total_cents"]},
        "after": {"ids": after["ids"], "count": after["count"],
                  "total_cents": after["total_cents"]},
    }


def _insert(event_id: str, amount: int, merchant: str, category: str = "OTHER",
            direction: str = "EXPENSE") -> int:
    with core.db_connection() as db:
        return int(db.execute("""INSERT INTO transactions
            (event_id,timestamp_ms,amount_cents,currency,direction,source,
             category,merchant,review_status)
            VALUES(?,?,?,?,?,?,?,?,?)""",
            (event_id, TS, amount, "CNY", direction, "MANUAL",
             category, merchant, "confirmed")).lastrowid)


def _csv(rows) -> str:
    lines = ["timestamp_ms,amount_cents,currency,direction,merchant,source"]
    lines += [f"{TS + index * 1000},{amount},CNY,EXPENSE,{merchant},WECHAT"
              for index, (amount, merchant) in enumerate(rows)]
    return base64.b64encode(("\n".join(lines) + "\n").encode()).decode()


def _pull(client: TestClient, since: int = 0) -> dict:
    response = client.get("/api/v2/sync/changes",
                          params={"since": since, "limit": 500},
                          headers={"X-Device-Token": DEVICE_TOKEN})
    assert response.status_code == 200, response.text
    return response.json()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=True)
    checks: dict[str, bool] = {}

    with tempfile.TemporaryDirectory(prefix="openmargin-ac13-") as tmp_name:
        tmp = Path(tmp_name)
        core.DB = tmp / "transactions.sqlite3"
        oauth.OAUTH_DB = tmp / "oauth.sqlite3"
        core.ADMIN_TOKEN = "ac13-evidence-admin-token"
        core.DEVICE_TOKEN = DEVICE_TOKEN

        with patch.object(oauth, "owner_credential_version",
                          return_value="ac13-owner-version"):
            with oauth.store() as db:
                token_a = oauth.new_tokens(
                    db, "ac13-client-a", "finance:read finance:write", oauth.RESOURCE,
                    "ac13-owner-version")["access_token"]
                token_b = oauth.new_tokens(
                    db, "ac13-client-b", "finance:read finance:write", oauth.RESOURCE,
                    "ac13-owner-version")["access_token"]
                # Same client as A, but without finance:read: it may undo A's
                # own operation and must not receive the recorded old values.
                token_write_only = oauth.new_tokens(
                    db, "ac13-client-a", "finance:write", oauth.RESOURCE,
                    "ac13-owner-version")["access_token"]

            with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
                with core.db_connection() as db:
                    pass
                checks["tokens_are_different"] = token_a != token_b

                # --- scenario 1a: create_transactions -------------------
                seed_create = _insert("test:ac13:seed", 800, "Seed Shop")
                before = _ledger_state()
                status, created = _tool(client, token_a, "create_transactions", {
                    "request_id": "ac13-batch-create",
                    "items": [
                        {"timestamp_ms": TS + 1000, "amount_cents": 1200,
                         "currency": "CNY", "direction": "EXPENSE",
                         "category": "FOOD", "merchant": "Batch Cafe"},
                        {"timestamp_ms": TS + 2000, "amount_cents": 3000,
                         "currency": "CNY", "direction": "EXPENSE",
                         "category": "SHOPPING", "merchant": "Batch Store"}]})
                after_create = _ledger_state()
                checks["batch_create_succeeded"] = status == 200 and created.get("ok") is True
                status, undone_create = _tool(client, token_a, "undo_operation", {
                    "operation_id": created.get("operation_id")})
                after_create_undo = _ledger_state()
                create_comparison = _compare(before, after_create_undo)
                _json(output / "batch-create.json", {
                    "scenario": "create_transactions",
                    "before": before,
                    "created": created,
                    "after_create": after_create,
                    "undo": undone_create,
                    "after_undo": after_create_undo,
                    "comparison": create_comparison,
                    "checks": {
                        "create_wrote_two_rows": after_create["count"] == before["count"] + 2,
                        "undo_removed_the_two_rows": after_create_undo["count"] == before["count"],
                        **create_comparison,
                    },
                })
                checks["batch_create_undo_restores_state"] = (
                    undone_create.get("ok") is True
                    and create_comparison["ids_equal"]
                    and create_comparison["total_cents_equal"]
                    and after_create["count"] == before["count"] + 2)
                checks["batch_create_undo_removed_two"] = undone_create.get("removed") == 2

                # --- scenario 1b: update_transactions -------------------
                first = _insert("test:ac13:update:1", 1000, "Old One")
                second = _insert("test:ac13:update:2", 2000, "Old Two")
                with core.db_connection() as db:
                    update_before = [dict(row) for row in db.execute(
                        """SELECT id,amount_cents,merchant,category FROM transactions
                           WHERE id IN (?,?) ORDER BY id""", (first, second))]
                status, updated = _tool(client, token_a, "update_transactions", {
                    "request_id": "ac13-batch-update",
                    "items": [{"id": first, "amount_cents": 1500,
                               "merchant": "New One"},
                              {"id": second, "category": "SHOPPING"}]})
                with core.db_connection() as db:
                    update_after = [dict(row) for row in db.execute(
                        """SELECT id,amount_cents,merchant,category FROM transactions
                           WHERE id IN (?,?) ORDER BY id""", (first, second))]
                status, undone_update = _tool(client, token_a, "undo_operation", {
                    "operation_id": updated.get("operation_id")})
                with core.db_connection() as db:
                    update_restored = [dict(row) for row in db.execute(
                        """SELECT id,amount_cents,merchant,category FROM transactions
                           WHERE id IN (?,?) ORDER BY id""", (first, second))]
                _json(output / "batch-update.json", {
                    "scenario": "update_transactions",
                    "before": update_before,
                    "updated": updated,
                    "after_update": update_after,
                    "undo": undone_update,
                    "after_undo": update_restored,
                    "comparison": {"rows_equal": update_before == update_restored},
                })
                checks["batch_update_succeeded"] = updated.get("ok") is True
                checks["batch_update_undo_restores_old_values"] = (
                    undone_update.get("ok") is True
                    and update_before == update_restored
                    and update_before != update_after)

                # --- scenario 2: execute_import -------------------------
                status, seed_import = _tool(client, token_a, "execute_import", {
                    "content_base64": _csv([(900, "Import Seed")]),
                    "filename": "import-seed.csv"})
                import_before = _ledger_state()
                status, imported = _tool(client, token_a, "execute_import", {
                    "content_base64": _csv([(1100, "Import One"),
                                            (1300, "Import Two")]),
                    "filename": "import-two.csv"})
                import_after = _ledger_state()
                status, undone_import = _tool(client, token_a, "undo_operation", {
                    "operation_id": imported.get("operation_id")})
                import_restored = _ledger_state()
                import_comparison = _compare(import_before, import_restored)
                _json(output / "import.json", {
                    "scenario": "execute_import",
                    "seed_import": seed_import,
                    "before": import_before,
                    "imported": imported,
                    "after_import": import_after,
                    "undo": undone_import,
                    "after_undo": import_restored,
                    "comparison": import_comparison,
                })
                checks["import_wrote_two_new_rows"] = (
                    import_after["count"] == import_before["count"] + 2)
                checks["import_undo_restores_ids_and_total"] = (
                    undone_import.get("ok") is True
                    and undone_import.get("removed") == 2
                    and import_comparison["ids_equal"]
                    and import_comparison["total_cents_equal"])
                checks["import_undo_keeps_pre_import_rows"] = (
                    seed_import.get("valid") == 1
                    and any(row["merchant"] == "Import Seed"
                            for row in import_restored["items"]))

                # --- idempotent second undo -----------------------------
                status, replay = _tool(client, token_a, "undo_operation", {
                    "operation_id": imported.get("operation_id")})
                replay_state = _ledger_state()
                _json(output / "idempotency.json", {
                    "operation_id": imported.get("operation_id"),
                    "first_undo": undone_import,
                    "second_undo": replay,
                    "after_second_undo": replay_state,
                })
                checks["second_undo_reports_already_undone"] = (
                    replay.get("already_undone") is True
                    and replay.get("undone") is False)
                checks["second_undo_changes_nothing"] = (
                    replay_state["ids"] == import_restored["ids"]
                    and replay_state["total_cents"] == import_restored["total_cents"])

                # --- scenario 3: delete_record --------------------------
                deleted_id = _insert("test:ac13:delete", 4321, "Come Back")
                with core.db_connection() as db:
                    db.execute("""INSERT INTO transaction_splits
                        (transaction_id,category,amount_cents) VALUES(?,?,?)""",
                        (deleted_id, "FOOD", 4321))
                    ledger_catalog.set_transaction_tags(db, deleted_id, ["ac13-delete"])
                with core.db_connection() as db:
                    delete_before = dict(db.execute(
                        "SELECT * FROM transactions WHERE id=?", (deleted_id,)).fetchone())
                    tags_before = ledger_catalog.tag_names(db, deleted_id)
                status, deleted = _tool(client, token_a, "delete_record", {
                    "tx_id": deleted_id, "confirm": True})
                delete_tombstone = {
                    "revision": deleted.get("tombstone_revision"),
                    "action": deleted.get("tombstone_action")}
                pull_after_delete = _pull(client, since=max(0, delete_tombstone["revision"] - 1))
                with core.db_connection() as db:
                    tags_after_delete = ledger_catalog.tag_names(db, deleted_id)
                    tag_rows_after_delete = db.execute(
                        """SELECT COUNT(*) FROM transaction_tags WHERE tx_id=?""",
                        (deleted_id,)).fetchone()[0]
                status, undone_delete = _tool(client, token_a, "undo_operation", {
                    "operation_id": deleted.get("operation_id")})
                with core.db_connection() as db:
                    delete_restored = dict(db.execute(
                        "SELECT * FROM transactions WHERE id=?", (deleted_id,)).fetchone())
                    splits_restored = db.execute(
                        """SELECT COUNT(*) FROM transaction_splits WHERE transaction_id=?""",
                        (deleted_id,)).fetchone()[0]
                    tags_after_undo = ledger_catalog.tag_names(db, deleted_id)
                    tag_rows_after_undo = db.execute(
                        """SELECT COUNT(*) FROM transaction_tags WHERE tx_id=?""",
                        (deleted_id,)).fetchone()[0]
                pull_after_undo = _pull(client, since=max(0, delete_tombstone["revision"] - 1))
                delete_compare_fields = ("id", "event_id", "timestamp_ms", "amount_cents",
                                         "currency", "direction", "source", "category",
                                         "merchant", "review_status")
                # Replay the pulled changes the way an existing client does:
                # delete marks the local row deleted, a later upsert revives it.
                client_rows = {}
                for item in pull_after_undo["items"]:
                    if item["event_id"] != "test:ac13:delete":
                        continue
                    if item["action"] == "delete":
                        client_rows[item["event_id"]] = {
                            "syncDeleted": True, "revision": item["revision"]}
                    else:
                        client_rows[item["event_id"]] = {
                            "syncDeleted": False, "revision": item["revision"],
                            "record": item["record"]}
                _json(output / "delete.json", {
                    "scenario": "delete_record",
                    "before": delete_before,
                    "deleted": deleted,
                    "after_delete": pull_after_delete,
                    "undo": undone_delete,
                    "after_undo": delete_restored,
                    "splits_restored": splits_restored,
                    "tags_before": tags_before,
                    "tags_after_delete": tags_after_delete,
                    "tag_rows_after_delete": tag_rows_after_delete,
                    "tags_after_undo": tags_after_undo,
                    "tag_rows_after_undo": tag_rows_after_undo,
                    "journal_after_delete": pull_after_delete["items"],
                    "journal_after_undo": pull_after_undo["items"],
                    "client_replay": client_rows,
                    "comparison": {
                        "same_id": delete_restored["id"] == delete_before["id"],
                        "same_fields": all(delete_restored[field] == delete_before[field]
                                           for field in delete_compare_fields),
                    },
                })
                checks["delete_succeeded"] = deleted.get("deleted") is True
                checks["delete_undo_restores_same_id_and_fields"] = (
                    undone_delete.get("ok") is True
                    and delete_restored["id"] == delete_before["id"]
                    and all(delete_restored[field] == delete_before[field]
                            for field in delete_compare_fields)
                    and splits_restored == 1)
                restored_upsert = [item for item in pull_after_undo["items"]
                                   if item["event_id"] == "test:ac13:delete"
                                   and item["action"] == "upsert"]
                checks["undo_publishes_newer_upsert_revision"] = bool(
                    restored_upsert
                    and restored_upsert[-1]["revision"] > delete_tombstone["revision"])
                checks["old_client_converges_to_restored_record"] = bool(
                    client_rows.get("test:ac13:delete", {}).get("syncDeleted") is False)
                checks["delete_undo_restores_tags"] = (
                    tags_before == ["ac13-delete"]
                    and tags_after_delete == []
                    and tag_rows_after_delete == 0
                    and tags_after_undo == ["ac13-delete"]
                    and tag_rows_after_undo == 1)

                # --- ownership -----------------------------------------
                owned = _tool(client, token_a, "create_transactions", {
                    "request_id": "ac13-ownership",
                    "items": [{"timestamp_ms": TS + 5000, "amount_cents": 700,
                               "currency": "CNY", "direction": "EXPENSE",
                               "category": "OTHER", "merchant": "Owned By A"}]})[1]
                state_before_other = _ledger_state()
                status, other_undo = _tool(client, token_b, "undo_operation", {
                    "operation_id": owned.get("operation_id")})
                state_after_other = _ledger_state()
                status, own_undo = _tool(client, token_a, "undo_operation", {
                    "operation_id": owned.get("operation_id")})
                _json(output / "ownership.json", {
                    "owner_token": "client a",
                    "other_token": "client b",
                    "operation": owned,
                    "other_token_undo": other_undo,
                    "owner_undo": own_undo,
                })
                checks["other_client_cannot_undo"] = (
                    other_undo.get("ok") is False
                    and "different MCP client" in str(other_undo.get("error")))
                checks["other_client_undo_changes_nothing"] = (
                    state_before_other["ids"] == state_after_other["ids"]
                    and state_before_other["total_cents"] == state_after_other["total_cents"])
                checks["owner_can_still_undo"] = own_undo.get("ok") is True

                # --- scenario 5: write-only undo response ----------------
                redact_id = _insert("test:ac13:redact", 2600, "Redacted Merchant")
                status, redact_update = _tool(client, token_a, "update_transactions", {
                    "request_id": "ac13-redaction",
                    "items": [{"id": redact_id, "amount_cents": 3100,
                               "merchant": "Visible After Update"}]})
                status, redact_undo = _tool(
                    client, token_write_only, "undo_operation",
                    {"operation_id": redact_update.get("operation_id")})
                with core.db_connection() as db:
                    redact_row = dict(db.execute(
                        """SELECT amount_cents,merchant FROM transactions
                           WHERE id=?""", (redact_id,)).fetchone())
                redacted_items = redact_undo.get("items") or []
                body = json.dumps(redact_undo, ensure_ascii=False)
                _json(output / "write-only.json", {
                    "scenario": "write-only undo response",
                    "token_scope": "finance:write",
                    "update": redact_update,
                    "undo": redact_undo,
                    "restored_row": redact_row,
                    "checks": {
                        "undo_succeeded": redact_undo.get("ok") is True,
                        "row_restored": redact_row == {
                            "amount_cents": 2600, "merchant": "Redacted Merchant"},
                        "items_have_no_old_or_new": all(
                            "old" not in item and "new" not in item
                            for item in redacted_items),
                        "no_old_values_in_body": (
                            "Redacted Merchant" not in body
                            and "Visible After Update" not in body),
                    },
                })
                checks["write_only_undo_hides_old_values"] = (
                    status == 200 and redact_undo.get("ok") is True
                    and redact_row == {"amount_cents": 2600,
                                       "merchant": "Redacted Merchant"}
                    and redacted_items == [{"id": redact_id, "changed_fields": [
                        "amount_cents", "merchant"]}]
                    and "Redacted Merchant" not in body
                    and "Visible After Update" not in body)

                # --- registry and audit ---------------------------------
                _, listed = _rpc(client, token_a, {
                    "jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}})
                tools = {tool["name"]: tool for tool in listed["result"]["tools"]}
                undo_tool = tools.get("undo_operation", {})
                _json(output / "registry.json", {
                    "tool_count": len(tools),
                    "read_count": len(mcp_access.READ_TOOLS),
                    "write_count": len(mcp_access.WRITE_TOOLS),
                    "undo_operation": {
                        "registered": "undo_operation" in tools,
                        "scope": mcp_access.TOOL_SCOPES.get("undo_operation"),
                        "read_only_hint": (undo_tool.get("annotations") or {}).get("readOnlyHint"),
                        "idempotent_hint": (undo_tool.get("annotations") or {}).get("idempotentHint"),
                    },
                })
                checks["undo_operation_registered_write"] = (
                    mcp_access.TOOL_SCOPES.get("undo_operation") == "finance:write"
                    and set(tools) == set(mcp_access.TOOL_SCOPES))

                with core.db_connection() as db:
                    audit_rows = [dict(row) for row in db.execute(
                        """SELECT tool,scope,success FROM mcp_audit
                           WHERE tool='undo_operation' ORDER BY rowid""")]
                _json(output / "audit.json", {
                    "undo_operation_rows": audit_rows,
                    "count": len(audit_rows),
                })
                checks["undo_calls_are_audited"] = (
                    len(audit_rows) >= 4
                    and all("finance:write" in row["scope"].split()
                            for row in audit_rows)
                    and any(row["success"] == 0 for row in audit_rows))

                # --- ledger identity ------------------------------------
                ledger_op = _tool(client, token_a, "create_transactions", {
                    "request_id": "ac13-ledger-identity",
                    "items": [{"timestamp_ms": TS + 6000, "amount_cents": 100,
                               "currency": "CNY", "direction": "EXPENSE",
                               "category": "OTHER", "merchant": "Old Ledger"}]})[1]
                with core.db_connection() as db:
                    db.execute("UPDATE ledger_settings SET value='rotated-evidence-ledger' "
                               "WHERE key='sync_v2_server_id'")
                status, ledger_undo = _tool(client, token_a, "undo_operation", {
                    "operation_id": ledger_op.get("operation_id")})
                _json(output / "ledger-identity.json", {
                    "operation": ledger_op,
                    "undo_after_rotation": ledger_undo,
                })
                checks["other_ledger_undo_is_rejected"] = (
                    ledger_undo.get("ok") is False
                    and "different ledger" in str(ledger_undo.get("error")))

    checks["all_checks_pass"] = all(checks.values())
    _json(output / "summary.json", {
        "generated_at": "2026-12-06",
        "checks": checks,
        "ok": checks["all_checks_pass"],
    })
    for name, passed in checks.items():
        print(f"{name}: {passed}")
    print("ok:", checks["all_checks_pass"])
    return 0 if checks["all_checks_pass"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
