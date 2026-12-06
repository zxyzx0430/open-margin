"""Evidence for AC-20261206-6 and AC-20261206-7.

Runs the real ASGI app (host check, OAuth scope gate, FastMCP) against a
temporary synthetic SQLite database. Every recorded operation is a real MCP
JSON-RPC ``tools/call`` with a ``finance:write`` or ``finance:read`` token.

AC-6: create a category, create a child with parent_id, rename it, hide and
restore a built-in category (with get_bookkeeping_context before and after),
then delete a custom category that still has a referencing transaction.

AC-7: add -> list -> update -> delete -> list merchant rules.

Usage (from the repository root):

    python scripts/verify_mcp_category_merchant_rules.py \
      --output docs/evidence/2026-12-06-chain3-category-merchant-rules/evidence.json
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
import mcp_access  # noqa: E402
import oauth_support as oauth  # noqa: E402
import wallos_ledger  # noqa: E402

TS = 1791756000000
READ_HEADERS = {"Authorization": "Bearer <finance:read token>"}
WRITE_HEADERS = {"Authorization": "Bearer <finance:write token>"}


def tool_payload(envelope: dict) -> dict:
    return json.loads(envelope["result"]["content"][0]["text"])


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    operations: list[dict] = []
    with tempfile.TemporaryDirectory(prefix="openmargin-chain3-") as tmp:
        core.DB = Path(tmp) / "transactions.sqlite3"
        oauth.OAUTH_DB = Path(tmp) / "oauth.sqlite3"
        core.ADMIN_TOKEN = "chain3-evidence-admin-token"
        core.DEVICE_TOKEN = "chain3-evidence-device-token"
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

                def context(arguments: dict) -> tuple[dict, dict]:
                    result = read("get_bookkeeping_context", arguments)
                    return result, record(
                        f"get_bookkeeping_context {json.dumps(arguments, ensure_ascii=False)}",
                        result)

                # --- AC-6: create, rename, hide, restore, delete -----------
                parent = record("create_category 饮品",
                                write("create_category", {"name": "饮品"}))
                child = record("create_category 咖啡 parent_id=饮品",
                               write("create_category", {"name": "咖啡",
                                                         "parent_id": "饮品"}))
                grandchild = record("create_category 拿铁 parent_id=咖啡 (rejected)",
                                    write("create_category", {"name": "拿铁",
                                                              "parent_id": "咖啡"}))
                _, context_after_create = context({})

                renamed = record("rename_category 咖啡 -> 咖啡饮品",
                                 write("rename_category", {"category": "咖啡",
                                                           "new_name": "咖啡饮品"}))

                # A historical built-in row must stay readable after its
                # category is hidden, so seed one through the real add_record.
                history_tx = record(
                    "add_record category=ENTERTAINMENT",
                    write("add_record", {
                        "request_id": "22222222-2222-4222-8222-222222222222",
                        "timestamp_ms": TS, "amount_cents": 1800,
                        "currency": "CNY", "direction": "EXPENSE",
                        "category": "ENTERTAINMENT", "merchant": "Synthetic Cinema"}))
                hidden = record("hide_category ENTERTAINMENT",
                                write("hide_category", {"category": "ENTERTAINMENT"}))
                _, context_after_hide = context({})
                _, context_after_hide_include = context({"include_hidden": True})
                history_after_hide = record(
                    "list_transactions category=ENTERTAINMENT after hide",
                    read("list_transactions", {"category": "ENTERTAINMENT"}))
                restored = record("restore_category ENTERTAINMENT",
                                  write("restore_category", {"category": "ENTERTAINMENT"}))
                _, context_after_restore = context({"include_hidden": True})

                # Simulate a custom-category row that reached the ledger via
                # device sync (the manual HTTP/MCP write paths only accept
                # built-in categories, as before this chain).
                with core.db_connection() as db:
                    db.execute("BEGIN IMMEDIATE")
                    tx_id = db.execute(
                        """INSERT INTO transactions
                           (event_id,timestamp_ms,amount_cents,currency,direction,
                            source,category,merchant,review_status)
                           VALUES(?,?,?,?,?,?,?,?,?)""",
                        ("chain3:synced-custom-row", TS + 1000, 2600, "CNY",
                         "EXPENSE", "WECHAT", "咖啡", "Synthetic Roastery",
                         "confirmed")).lastrowid
                    category_before_delete = dict(db.execute(
                        "SELECT * FROM categories WHERE id='咖啡'").fetchone())
                unconfirmed = record(
                    "delete_category 咖啡 without confirm (rejected)",
                    write("delete_category", {"category": "咖啡"}))
                deleted = record(
                    "delete_category 咖啡 reassign_to=OTHER confirm=true",
                    write("delete_category", {"category": "咖啡",
                                              "reassign_to": "OTHER",
                                              "confirm": True}))
                with core.db_connection() as db:
                    category_after_delete = dict(db.execute(
                        "SELECT * FROM categories WHERE id='咖啡'").fetchone())
                    transaction_after_delete = dict(db.execute(
                        "SELECT id,category,amount_cents FROM transactions WHERE id=?",
                        (tx_id,)).fetchone())
                _, context_after_delete = context({})

                # --- AC-7: merchant rule add -> list -> update -> delete ----
                added_rule = record(
                    "register_merchant_rule Synthetic Roastery -> FOOD",
                    write("register_merchant_rule", {"needle": "Synthetic Roastery",
                                                     "category": "FOOD"}))
                listed_before = record("list_merchant_rules after add",
                                       read("list_merchant_rules", {}))
                rule_id = listed_before["items"][0]["id"]
                updated_rule = record(
                    "update_merchant_rule -> SHOPPING",
                    write("update_merchant_rule", {"rule_id": rule_id,
                                                   "needle": "Synthetic Roastery Two",
                                                   "category": "SHOPPING"}))
                deleted_rule = record("delete_merchant_rule",
                                      write("delete_merchant_rule", {"rule_id": rule_id}))
                listed_after = record("list_merchant_rules after delete",
                                      read("list_merchant_rules", {}))
                with core.db_connection() as db:
                    audited_tools = sorted(
                        row[0] for row in db.execute(
                            "SELECT DISTINCT tool FROM mcp_audit ORDER BY tool"))

    def ids(snapshot: dict) -> set[str]:
        return {item["id"] for item in snapshot["categories"]}

    new_tools = {"create_category", "rename_category", "delete_category",
                 "hide_category", "restore_category", "list_merchant_rules",
                 "update_merchant_rule", "delete_merchant_rule"}

    hidden_entry = [item for item in context_after_hide_include["categories"]
                    if item["id"] == "ENTERTAINMENT"]
    child_entry = [item for item in context_after_create["categories"]
                   if item["id"] == "咖啡"]
    checks = {
        "tool_count_is_30": len(mcp_access.TOOL_SCOPES) == 30,
        "read_tools_is_11": len(mcp_access.READ_TOOLS) == 11,
        "write_tools_is_19": len(mcp_access.WRITE_TOOLS) == 19,
        "create_ok": parent.get("created") is True and child.get("created") is True,
        "child_parent_id_matches": child.get("category", {}).get("parent_id") == "饮品",
        "grandchild_rejected": "two levels" in grandchild.get("error", ""),
        "context_lists_child_parent": bool(child_entry)
        and child_entry[0]["parent_id"] == "饮品",
        "rename_keeps_key_changes_name": renamed.get("renamed") is True
        and renamed.get("category", {}).get("id") == "咖啡"
        and renamed.get("category", {}).get("name") == "咖啡饮品",
        "hidden_category_absent_by_default": "ENTERTAINMENT" not in ids(context_after_hide),
        "hidden_category_marked_when_requested": bool(hidden_entry)
        and hidden_entry[0]["hidden"] is True,
        "history_survives_hide": [item["category"] for item in
                                  history_after_hide.get("items", [])] == ["ENTERTAINMENT"],
        "restore_returns_category": restored.get("restored") is True
        and "ENTERTAINMENT" in ids(context_after_restore),
        "delete_requires_confirm": "confirm=true" in unconfirmed.get("error", ""),
        "delete_migrates_transaction": deleted.get("reassigned_transactions") == 1
        and transaction_after_delete.get("category") == "OTHER",
        "delete_tombstones_category": category_after_delete.get("deleted_at_ms") is not None
        and category_before_delete.get("deleted_at_ms") is None,
        "deleted_category_absent_from_context": "咖啡" not in ids(context_after_delete),
        "merchant_rule_added": added_rule.get("ok") is True
        and [item["needle"] for item in listed_before.get("items", [])]
        == ["Synthetic Roastery"],
        "merchant_rule_updated": updated_rule.get("updated") is True
        and updated_rule.get("rule", {}).get("needle") == "Synthetic Roastery Two"
        and updated_rule.get("rule", {}).get("category") == "SHOPPING",
        "merchant_rule_deleted": deleted_rule.get("deleted") is True
        and deleted_rule.get("rule", {}).get("id") == rule_id,
        "merchant_rule_list_empty_after_delete": listed_after.get("items") == [],
        "new_tools_audited": new_tools.issubset(set(audited_tools)),
    }
    evidence = {
        "generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
        "note": ("Synthetic temporary SQLite; real ASGI app, OAuth middleware and FastMCP. "
                 "Amounts are integer cents. The custom-category transaction is a synthetic "
                 "historical row representing data synced from a device, because the manual "
                 "write endpoints accept built-in categories only."),
        "tool_policy": {"read": sorted(mcp_access.READ_TOOLS),
                        "write": sorted(mcp_access.WRITE_TOOLS)},
        "operations": operations,
        "snapshots": {
            "context_after_create": context_after_create,
            "context_after_hide": context_after_hide,
            "context_after_hide_include_hidden": context_after_hide_include,
            "context_after_restore": context_after_restore,
            "context_after_delete": context_after_delete,
            "category_before_delete": category_before_delete,
            "category_after_delete": category_after_delete,
            "transaction_after_delete": transaction_after_delete,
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
