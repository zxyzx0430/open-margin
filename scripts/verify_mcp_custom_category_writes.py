"""Evidence: MCP manual and batch writes accept existing custom categories.

Runs the real ASGI app (device auth, OAuth scope gate, FastMCP) against a
temporary synthetic SQLite database.

The App side is represented by a v2 sync push from a synthetic device: that is
how a phone-created custom category reaches the server catalog today
(``sync_v2.push`` calls ``ledger_catalog.ensure_category``). The MCP side then
records another row with the same category through ``add_record``. Additional
steps cover display-name and parent-category writes, edit and batch writes, and
the rejection of a category the ledger does not know.

Usage (from the repository root):

    python scripts/verify_mcp_custom_category_writes.py \
      --output docs/evidence/2026-12-06-mcp-custom-category-writes/evidence.json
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
READ_HEADERS = {"Authorization": "Bearer <finance:read token>"}
WRITE_HEADERS = {"Authorization": "Bearer <finance:write token>"}
DEVICE_HEADERS = {"X-Device-Token": "<device token>"}


def tool_payload(envelope: dict) -> dict:
    result = envelope.get("result") or {}
    if result.get("isError"):
        return {"error": result["content"][0]["text"]}
    return json.loads(result["content"][0]["text"])


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    operations: list[dict] = []
    with tempfile.TemporaryDirectory(prefix="openmargin-custom-category-") as tmp:
        core.DB = Path(tmp) / "transactions.sqlite3"
        oauth.OAUTH_DB = Path(tmp) / "oauth.sqlite3"
        core.ADMIN_TOKEN = "custom-category-evidence-admin-token"
        core.DEVICE_TOKEN = "custom-category-evidence-device-token"
        with patch.object(oauth, "owner_credential_version",
                          return_value="evidence-owner-version"):
            with oauth.store() as db:
                read_token = oauth.new_tokens(
                    db, "evidence-reader", "finance:read", oauth.RESOURCE,
                    "evidence-owner-version")["access_token"]
                write_token = oauth.new_tokens(
                    db, "evidence-writer", "finance:write", oauth.RESOURCE,
                    "evidence-owner-version")["access_token"]
            with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
                def call(token: str, redacted: dict, name: str, arguments: dict) -> dict:
                    payload = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                               "params": {"name": name, "arguments": arguments}}
                    response = client.post("/mcp/", headers={
                        "Authorization": "Bearer " + token,
                        "Accept": "application/json, text/event-stream",
                        "Content-Type": "application/json",
                        "MCP-Protocol-Version": "2025-06-18",
                    }, json=payload)
                    envelope = response.json()
                    return {
                        "request": {"method": "POST", "path": "/mcp/",
                                    "headers": redacted, "body": payload},
                        "response": {"status": response.status_code, "body": envelope},
                        "tool": tool_payload(envelope),
                    }

                def write(name: str, arguments: dict) -> dict:
                    return call(write_token, WRITE_HEADERS, name, arguments)

                def read(name: str, arguments: dict) -> dict:
                    return call(read_token, READ_HEADERS, name, arguments)

                def record(step: str, result: dict) -> dict:
                    operations.append({"step": step, **result})
                    return result["tool"]

                def category_rows() -> list[dict]:
                    with core.db_connection() as db:
                        return [dict(row) for row in db.execute(
                            "SELECT id,name,parent_id,is_hidden,deleted_at_ms "
                            "FROM categories ORDER BY id")]

                def transaction_rows() -> list[dict]:
                    with core.db_connection() as db:
                        return [dict(row) for row in db.execute(
                            "SELECT id,event_id,category,merchant FROM transactions "
                            "ORDER BY id")]

                # --- MCP creates a custom parent/child pair -----------------
                record("create_category 饮品",
                       write("create_category", {"name": "饮品"}))
                record("create_category 咖啡 parent_id=饮品",
                       write("create_category", {"name": "咖啡",
                                                 "parent_id": "饮品"}))
                record("rename_category 咖啡 -> 咖啡饮品",
                       write("rename_category", {"category": "咖啡",
                                                 "new_name": "咖啡饮品"}))
                categories_before_app_push = category_rows()

                # --- App side: a device pushes a row in a brand-new custom
                # category. This is the real path that teaches the server the
                # category (the phone has no separate category-definition sync).
                app_push = {
                    "method": "POST", "path": "/api/v2/sync/push",
                    "headers": DEVICE_HEADERS,
                    "body": {"operations": [{
                        "mutation_id": "evidence-app-custom-category-001",
                        "event_id": "android:evidence-device:9001",
                        "base_revision": 0,
                        "action": "upsert",
                        "record": {
                            "timestamp_ms": TS,
                            "amount_cents": 2200,
                            "currency": "CNY",
                            "direction": "EXPENSE",
                            "source": "WECHAT",
                            "category": "夜宵",
                            "merchant": "Synthetic Night Market",
                        },
                    }]},
                }
                push_response = client.post(
                    "/api/v2/sync/push", headers={"X-Device-Token": core.DEVICE_TOKEN},
                    json=app_push["body"])
                operations.append({
                    "step": "sync push (App path) category=夜宵",
                    "request": app_push,
                    "response": {"status": push_response.status_code,
                                 "body": push_response.json()},
                })
                categories_after_app_push = category_rows()

                # --- MCP side: the same category, plus display name and parent
                app_category = record(
                    "add_record category=夜宵 (created by the App push)",
                    write("add_record", {
                        "request_id": "55555555-5555-4555-8555-555555555555",
                        "timestamp_ms": TS + 1000, "amount_cents": 2300,
                        "category": "夜宵", "merchant": "MCP Night Market"}))
                display_name = record(
                    "add_record category=咖啡饮品 (renamed display name)",
                    write("add_record", {
                        "request_id": "66666666-6666-4666-8666-666666666666",
                        "timestamp_ms": TS + 2000, "amount_cents": 1800,
                        "category": "咖啡饮品", "merchant": "MCP Coffee"}))
                parent = record(
                    "add_record category=饮品 (parent)",
                    write("add_record", {
                        "request_id": "77777777-7777-4777-8777-777777777777",
                        "timestamp_ms": TS + 3000, "amount_cents": 500,
                        "category": "饮品", "merchant": "MCP Parent"}))
                edited = record(
                    "edit_record transaction -> 咖啡饮品",
                    write("edit_record", {"tx_id": parent["id"],
                                          "category": "咖啡饮品"}))
                batch = record(
                    "create_transactions [咖啡, 饮品]",
                    write("create_transactions", {
                        "request_id": "custom-category-evidence-batch",
                        "items": [
                            {"timestamp_ms": TS + 4000, "amount_cents": 900,
                             "category": "咖啡", "merchant": "Batch Coffee"},
                            {"timestamp_ms": TS + 5000, "amount_cents": 700,
                             "category": "饮品", "merchant": "Batch Parent"},
                        ]}))
                transactions_after_batch_create = transaction_rows()
                batch_updated = record(
                    "update_transactions -> 咖啡饮品",
                    write("update_transactions", {
                        "request_id": "custom-category-evidence-update",
                        "items": [{"id": batch["items"][1]["id"],
                                   "category": "咖啡饮品"}]}))
                transactions_after_batch_update = transaction_rows()

                # --- Unknown categories stay rejected ----------------------
                unknown_add = record(
                    "add_record category=NO_SUCH_CATEGORY (rejected)",
                    write("add_record", {
                        "request_id": "88888888-8888-4888-8888-888888888888",
                        "timestamp_ms": TS + 6000, "amount_cents": 100,
                        "category": "NO_SUCH_CATEGORY"}))
                with core.db_connection() as db:
                    count_before_bad_batch = db.execute(
                        "SELECT COUNT(*) FROM transactions").fetchone()[0]
                unknown_batch = record(
                    "create_transactions [咖啡, NO_SUCH_CATEGORY] (rejected)",
                    write("create_transactions", {
                        "request_id": "custom-category-evidence-bad-batch",
                        "items": [
                            {"timestamp_ms": TS + 7000, "amount_cents": 100,
                             "category": "咖啡", "merchant": "Should Not Exist"},
                            {"timestamp_ms": TS + 8000, "amount_cents": 100,
                             "category": "NO_SUCH_CATEGORY"},
                        ]}))
                listed = record(
                    "list_transactions category=咖啡",
                    read("list_transactions", {"category": "咖啡"}))
                with core.db_connection() as db:
                    count_after_bad_batch = db.execute(
                        "SELECT COUNT(*) FROM transactions").fetchone()[0]
                    stored_rows = [dict(row) for row in db.execute(
                        "SELECT id,event_id,category,merchant FROM transactions "
                        "ORDER BY id")]
                    audited_tools = sorted(
                        row[0] for row in db.execute(
                            "SELECT DISTINCT tool FROM mcp_audit ORDER BY tool"))

    by_merchant = {row["merchant"]: row for row in stored_rows}
    night_rows = [row for row in stored_rows
                  if row["merchant"] in ("Synthetic Night Market", "MCP Night Market")]
    category_by_id = {row["id"]: row for row in categories_after_app_push}
    checks = {
        "app_push_applied": push_response.status_code == 200
        and push_response.json().get("results", [{}])[0].get("status") == "applied",
        "app_push_category_was_new": "夜宵" not in
        {row["id"] for row in categories_before_app_push},
        "app_push_creates_category": "夜宵" in category_by_id,
        "app_category_is_custom_top_level": category_by_id.get("夜宵", {}).get("parent_id") is None,
        "mcp_add_accepts_app_created_category": app_category.get("created") is True
        and by_merchant["MCP Night Market"]["category"] == "夜宵",
        "same_category_on_both_sides": len(night_rows) == 2
        and {row["category"] for row in night_rows} == {"夜宵"},
        "mcp_add_accepts_display_name": display_name.get("created") is True
        and by_merchant["MCP Coffee"]["category"] == "咖啡",
        "mcp_add_accepts_parent": parent.get("created") is True
        and parent.get("category") == "饮品",
        "mcp_edit_accepts_custom_name": edited.get("ok") is True
        and by_merchant["MCP Parent"]["category"] == "咖啡",
        "mcp_batch_create_accepts_custom_categories": batch.get("applied") is True
        and batch.get("written") == 2
        and {row["merchant"]: row["category"]
             for row in transactions_after_batch_create}["Batch Coffee"] == "咖啡"
        and {row["merchant"]: row["category"]
             for row in transactions_after_batch_create}["Batch Parent"] == "饮品",
        "mcp_batch_update_accepts_custom_name": batch_updated.get("applied") is True
        and {row["merchant"]: row["category"]
             for row in transactions_after_batch_update}["Batch Parent"] == "咖啡",
        "unknown_category_rejected": "unknown category" in unknown_add.get("error", ""),
        "unknown_batch_item_rejected": unknown_batch.get("applied") is False
        and any("unknown category" in item.get("error", "")
                for item in unknown_batch.get("items", [])),
        "unknown_batch_writes_nothing": count_after_bad_batch == count_before_bad_batch,
        "list_transactions_reads_custom_category": len(listed.get("items", [])) == 4,
        "existing_tools_audited": {"add_record", "edit_record",
                                   "create_transactions",
                                   "update_transactions"}.issubset(
                                       set(audited_tools)),
    }
    evidence = {
        "generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
        "note": ("Synthetic temporary SQLite; real ASGI app, device auth, OAuth "
                 "middleware and FastMCP. Amounts are integer cents. The App side "
                 "is a real /api/v2/sync/push from a synthetic device, which is how "
                 "a phone-created custom category reaches the server catalog."),
        "operations": operations,
        "snapshots": {
            "categories_before_app_push": categories_before_app_push,
            "categories_after_app_push": categories_after_app_push,
            "transactions": stored_rows,
            "audited_tools": audited_tools,
        },
        "checks": checks,
    }
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                      encoding="utf-8")
    failed = [name for name, ok in checks.items() if not ok]
    print(json.dumps({"checks": checks, "failed": failed}, ensure_ascii=False, indent=2))
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
