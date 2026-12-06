"""Evidence for AC-20261206-5: atomic, idempotent MCP batch writes.

Runs the real ASGI app with a finance:write OAuth token and records, for every
scenario, the full JSON-RPC request/response plus the row counts before and
after the call. Scenarios: a normal batch, a batch with one invalid item, the
same batch replayed three times, and the equivalent update batches.

Usage (from the repository root):

    python scripts/verify_mcp_batch_writes.py \
      --output docs/evidence/2026-12-06-chain2b-context-batch-audit/batch-writes.json
"""
from __future__ import annotations

import argparse
import json
import sys
import tempfile
from datetime import datetime
from pathlib import Path
from unittest.mock import patch

REPO_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO_ROOT / "backend"))

from fastapi.testclient import TestClient  # noqa: E402

import app as core  # noqa: E402
import oauth_support as oauth  # noqa: E402
import wallos_ledger  # noqa: E402

TS = 1791756000000


def tool_payload(envelope: dict) -> dict:
    return json.loads(envelope["result"]["content"][0]["text"])


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    with tempfile.TemporaryDirectory(prefix="openmargin-ac5-") as tmp:
        core.DB = Path(tmp) / "transactions.sqlite3"
        oauth.OAUTH_DB = Path(tmp) / "oauth.sqlite3"
        core.ADMIN_TOKEN = "ac5-evidence-admin-token"
        core.DEVICE_TOKEN = "ac5-evidence-device-token"
        with patch.object(oauth, "owner_credential_version", return_value="evidence-owner-version"):
            with oauth.store() as db:
                write_token = oauth.new_tokens(
                    db, "evidence-writer", "finance:write", oauth.RESOURCE,
                    "evidence-owner-version")["access_token"]
            with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
                def counts() -> dict:
                    with core.db_connection() as db:
                        return {
                            "transactions": db.execute(
                                "SELECT COUNT(*) FROM transactions").fetchone()[0],
                            "transaction_edits": db.execute(
                                "SELECT COUNT(*) FROM transaction_edits").fetchone()[0],
                            "mcp_batch_operations": db.execute(
                                "SELECT COUNT(*) FROM mcp_batch_operations").fetchone()[0],
                        }

                def call(name: str, arguments: dict) -> dict:
                    payload = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                               "params": {"name": name, "arguments": arguments}}
                    response = client.post("/mcp/", headers={
                        "Authorization": "Bearer " + write_token,
                        "Accept": "application/json, text/event-stream",
                        "Content-Type": "application/json",
                        "MCP-Protocol-Version": "2025-06-18",
                    }, json=payload)
                    envelope = response.json()
                    return {
                        "request": {"headers": {"Authorization": "Bearer <finance:write token>"},
                                    "body": payload},
                        "response": {"status": response.status_code, "body": envelope},
                        "tool": tool_payload(envelope),
                    }

                def scenario(fn) -> dict:
                    before = counts()
                    call_record = fn()
                    after = counts()
                    return {**call_record, "counts_before": before, "counts_after": after}

                def create_normal():
                    return call("create_transactions", {
                        "request_id": "ac5-create-normal",
                        "items": [
                            {"timestamp_ms": TS, "amount_cents": 1200, "currency": "CNY",
                             "direction": "EXPENSE", "category": "FOOD",
                             "merchant": "Synthetic Cafe"},
                            {"timestamp_ms": TS + 1000, "amount_cents": 5000,
                             "currency": "CNY", "direction": "INCOME", "category": "SALARY",
                             "merchant": "Synthetic Payroll"},
                        ]})

                def create_invalid():
                    return call("create_transactions", {
                        "request_id": "ac5-create-invalid",
                        "items": [
                            {"timestamp_ms": TS, "amount_cents": 1200, "category": "FOOD",
                             "merchant": "Would Be Rolled Back"},
                            {"timestamp_ms": TS, "amount_cents": 0, "category": "FOOD",
                             "merchant": "Invalid Amount"},
                            {"timestamp_ms": TS, "amount_cents": 700, "category": "NOT_A_CATEGORY",
                             "merchant": "Invalid Category"},
                        ]})

                def create_replay():
                    arguments = {
                        "request_id": "ac5-create-replay",
                        "items": [
                            {"timestamp_ms": TS + 2000, "amount_cents": 800,
                             "category": "TRANSPORT", "merchant": "Synthetic Metro"},
                            {"timestamp_ms": TS + 3000, "amount_cents": 900,
                             "category": "SHOPPING", "merchant": "Synthetic Shop"},
                        ]}
                    return {"attempts": [scenario(
                        lambda: call("create_transactions", arguments)) for _ in range(3)]}

                def seed_update_targets() -> list[int]:
                    with core.db_connection() as db:
                        return [
                            db.execute("""INSERT INTO transactions
                                (event_id,timestamp_ms,amount_cents,currency,direction,
                                 source,category,merchant,review_status)
                                VALUES(?,?,?,?,?,?,?,?,?)""",
                                (event_id, TS, 1000, "CNY", "EXPENSE", "MANUAL",
                                 "OTHER", merchant, "confirmed")).lastrowid
                            for event_id, merchant in (
                                ("ac5:update:1", "Update Before One"),
                                ("ac5:update:2", "Update Before Two"))]

                def update_normal(ids):
                    return call("update_transactions", {
                        "request_id": "ac5-update-normal",
                        "items": [
                            {"id": ids[0], "merchant": "Update After One"},
                            {"id": ids[1], "merchant": "Update After Two",
                             "category": "SHOPPING"},
                        ]})

                def update_invalid(ids):
                    return call("update_transactions", {
                        "request_id": "ac5-update-invalid",
                        "items": [
                            {"id": ids[0], "merchant": "Should Not Persist"},
                            {"id": 999999, "merchant": "Missing Transaction"},
                        ]})

                def update_replay(ids):
                    arguments = {
                        "request_id": "ac5-update-replay",
                        "items": [{"id": ids[1], "merchant": "Update Replayed"}],
                    }
                    return {"attempts": [scenario(
                        lambda: call("update_transactions", arguments)) for _ in range(3)]}

                scenarios = {
                    "create_normal": scenario(create_normal),
                    "create_invalid": scenario(create_invalid),
                    "create_replay_three_times": create_replay(),
                }
                update_ids = seed_update_targets()
                scenarios["update_normal"] = scenario(lambda: update_normal(update_ids))
                with core.db_connection() as db:
                    update_rows_normal = {
                        str(row["id"]): dict(row)
                        for row in db.execute("SELECT id,merchant,category FROM transactions "
                                              "WHERE id IN (?,?)", tuple(update_ids))
                    }
                scenarios["update_invalid"] = scenario(lambda: update_invalid(update_ids))
                scenarios["update_replay_three_times"] = update_replay(update_ids)

        create_normal_tool = scenarios["create_normal"]["tool"]
        create_invalid_tool = scenarios["create_invalid"]["tool"]
        create_replay = scenarios["create_replay_three_times"]
        update_normal_tool = scenarios["update_normal"]["tool"]
        update_invalid_tool = scenarios["update_invalid"]["tool"]
        update_replay = scenarios["update_replay_three_times"]
        checks = {
            "create_normal_wrote_two": create_normal_tool["written"] == 2
            and create_normal_tool["applied"] is True,
            "create_normal_counts": scenarios["create_normal"]["counts_before"]["transactions"] + 2
            == scenarios["create_normal"]["counts_after"]["transactions"],
            "create_invalid_wrote_zero": create_invalid_tool["written"] == 0
            and create_invalid_tool["applied"] is False,
            "create_invalid_counts_unchanged": scenarios["create_invalid"]["counts_before"]
            == scenarios["create_invalid"]["counts_after"],
            "create_invalid_reports_the_bad_columns": any(
                "amount_cents" in item.get("error", "") for item in create_invalid_tool["items"])
            and any("Invalid currency" in item.get("error", "")
                    for item in create_invalid_tool["items"]),
            "create_replay_one_copy": (
                create_replay["attempts"][0]["counts_after"]["transactions"]
                == create_replay["attempts"][0]["counts_before"]["transactions"] + 2
                and create_replay["attempts"][1]["counts_after"]["transactions"]
                == create_replay["attempts"][0]["counts_after"]["transactions"]
                and create_replay["attempts"][2]["counts_after"]["transactions"]
                == create_replay["attempts"][0]["counts_after"]["transactions"]),
            "create_replay_flags": [attempt["tool"]["idempotent_replay"]
                                    for attempt in create_replay["attempts"]]
            == [False, True, True],
            "create_replay_returns_same_ids": len({
                json.dumps([item["id"] for item in attempt["tool"]["items"]])
                for attempt in create_replay["attempts"]}) == 1,
            "update_normal_wrote_two": update_normal_tool["written"] == 2,
            "update_normal_rows": update_rows_normal[str(update_ids[0])]["merchant"]
            == "Update After One"
            and update_rows_normal[str(update_ids[1])]["merchant"] == "Update After Two"
            and update_rows_normal[str(update_ids[1])]["category"] == "SHOPPING",
            "update_invalid_wrote_zero": update_invalid_tool["written"] == 0
            and scenarios["update_invalid"]["counts_before"]
            == scenarios["update_invalid"]["counts_after"],
            "update_replay_one_history": (
                update_replay["attempts"][0]["counts_after"]["transaction_edits"]
                == update_replay["attempts"][1]["counts_after"]["transaction_edits"]
                == update_replay["attempts"][2]["counts_after"]["transaction_edits"]),
            "update_replay_flags": [attempt["tool"]["idempotent_replay"]
                                    for attempt in update_replay["attempts"]]
            == [False, True, True],
        }
        evidence = {
            "generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
            "note": ("Synthetic temporary SQLite; real ASGI app, finance:write OAuth token "
                     "and MCP JSON-RPC. Amounts are integer cents. Counts are measured "
                     "before and after each call."),
            "scenarios": scenarios,
            "checks": checks,
        }
        output = Path(args.output)
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                          encoding="utf-8")
        for name, ok in checks.items():
            print(f"{name}: {ok}")
        for name in ("create_normal", "create_invalid", "update_normal", "update_invalid"):
            record = scenarios[name]
            print(f"{name}: before={record['counts_before']} after={record['counts_after']} "
                  f"written={record['tool'].get('written')}")
        for name in ("create_replay_three_times", "update_replay_three_times"):
            print(f"{name}: counts=" + ", ".join(
                str(attempt["counts_after"]) for attempt in scenarios[name]["attempts"]))
        print(f"ok: {all(checks.values())}")
        return 0 if all(checks.values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
