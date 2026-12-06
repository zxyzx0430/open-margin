"""Evidence for AC-20261206-4: one real ``get_bookkeeping_context`` call.

Runs the real ASGI app (host check, OAuth token check, scope gate, FastMCP)
against a temporary synthetic SQLite database, then records the full JSON-RPC
response body. The database contains a category table with one custom hidden
category, so the response demonstrates both the default available list (hidden
excluded) and the include_hidden=true management view (hidden flagged).

Usage (from the repository root):

    python scripts/verify_mcp_bookkeeping_context.py \
      --output docs/evidence/2026-12-06-chain2b-context-batch-audit/bookkeeping-context.json
"""
from __future__ import annotations

import argparse
import json
import sys
import tempfile
from datetime import datetime, timedelta
from pathlib import Path
from unittest.mock import patch

REPO_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO_ROOT / "backend"))

from fastapi.testclient import TestClient  # noqa: E402

import app as core  # noqa: E402
import mcp_access  # noqa: E402
import oauth_support as oauth  # noqa: E402
import wallos_ledger  # noqa: E402


def seed(db, now):
    # The v1.49.4 migration now owns this table; keep the fixture compatible
    # with a database where ledger_catalog already created and seeded it.
    db.execute("""CREATE TABLE IF NOT EXISTS categories(id TEXT PRIMARY KEY,name TEXT,parent_id TEXT,
        is_builtin INTEGER,is_hidden INTEGER,icon_key TEXT,color_argb TEXT,
        updated_at_ms INTEGER,deleted_at_ms INTEGER)""")
    db.execute("INSERT OR REPLACE INTO categories VALUES('FOOD','Food',NULL,1,0,NULL,NULL,0,NULL)")
    db.execute("INSERT OR REPLACE INTO categories VALUES('CUSTOM_PET','Pets',NULL,0,1,NULL,NULL,0,NULL)")
    in_month = int(datetime(now.year, now.month, 3, 12, tzinfo=wallos_ledger.LOCAL).timestamp() * 1000)
    previous = int((datetime(now.year, now.month, 1, tzinfo=wallos_ledger.LOCAL)
                    - timedelta(days=2)).timestamp() * 1000)
    rows = [
        ("ac4:expense", in_month, 1200, "CNY", "EXPENSE", "FOOD", "Synthetic Cafe", "confirmed"),
        ("ac4:income", in_month, 5000, "CNY", "INCOME", "SALARY", "Synthetic Payroll", "confirmed"),
        ("ac4:usd", in_month, 900, "USD", "EXPENSE", "SHOPPING", "Synthetic Shop", "confirmed"),
        ("ac4:excluded", in_month, 9999, "CNY", "EXPENSE", "FOOD", "Synthetic Refund", "excluded"),
        ("ac4:previous", previous, 7777, "CNY", "EXPENSE", "FOOD", "Synthetic Old", "confirmed"),
    ]
    for event_id, stamp, amount, currency, direction, category, merchant, status in rows:
        db.execute("""INSERT INTO transactions
            (event_id,timestamp_ms,amount_cents,currency,direction,source,
             category,merchant,review_status)
            VALUES(?,?,?,?,?,?,?,?,?)""",
            (event_id, stamp, amount, currency, direction, "MANUAL",
             category, merchant, status))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    with tempfile.TemporaryDirectory(prefix="openmargin-ac4-") as tmp:
        core.DB = Path(tmp) / "transactions.sqlite3"
        oauth.OAUTH_DB = Path(tmp) / "oauth.sqlite3"
        core.ADMIN_TOKEN = "ac4-evidence-admin-token"
        core.DEVICE_TOKEN = "ac4-evidence-device-token"
        with patch.object(oauth, "owner_credential_version", return_value="evidence-owner-version"):
            with oauth.store() as db:
                READ_TOKEN = oauth.new_tokens(
                    db, "evidence-client", "finance:read", oauth.RESOURCE,
                    "evidence-owner-version")["access_token"]
            with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
                now = datetime.now(wallos_ledger.LOCAL)
                with core.db_connection() as db:
                    seed(db, now)
                payload = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                           "params": {"name": "get_bookkeeping_context",
                                      "arguments": {"include_hidden": True}}}
                response = client.post("/mcp/", headers={
                    "Authorization": "Bearer " + READ_TOKEN,
                    "Accept": "application/json, text/event-stream",
                    "Content-Type": "application/json",
                    "MCP-Protocol-Version": "2025-06-18",
                }, json=payload)
                body = response.json()
                result = body["result"]
                context = json.loads(result["content"][0]["text"])

                # Since chain 3 the default available list excludes hidden
                # categories; request the same context without the opt-in so
                # both semantics stay evidenced.
                default_payload = {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
                                   "params": {"name": "get_bookkeeping_context",
                                              "arguments": {}}}
                default_response = client.post("/mcp/", headers={
                    "Authorization": "Bearer " + READ_TOKEN,
                    "Accept": "application/json, text/event-stream",
                    "Content-Type": "application/json",
                    "MCP-Protocol-Version": "2025-06-18",
                }, json=default_payload)
                default_body = default_response.json()
                default_context = json.loads(
                    default_body["result"]["content"][0]["text"])

        hidden = [item["id"] for item in context["categories"] if item["hidden"]]
        default_ids = {item["id"] for item in default_context["categories"]}
        totals = {(item["currency"], item["direction"]): item["total_cents"]
                  for item in context["month_summary"]["by_currency"]}
        checks = {
            "http_status_200": response.status_code == 200,
            "tool_call_not_error": result.get("isError") in (False, None),
            "scope_is_finance_read": context["scope"] == "finance:read",
            "hidden_category_marked_when_requested": hidden == ["CUSTOM_PET"],
            "hidden_category_excluded_by_default": "CUSTOM_PET" not in default_ids,
            "all_tools_are_read_tools": set(context["tools"]) == set(mcp_access.READ_TOOLS),
            "cny_expense_total_is_1200": totals.get(("CNY", "EXPENSE")) == 1200,
            "usd_expense_total_is_900": totals.get(("USD", "EXPENSE")) == 900,
            "cny_income_total_is_5000": totals.get(("CNY", "INCOME")) == 5000,
        }
        evidence = {
            "generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
            "note": ("Synthetic temporary SQLite; real ASGI app, OAuth middleware and "
                     "FastMCP. Amounts are integer cents, one row per currency."),
            "request": {
                "method": "POST",
                "path": "/mcp/",
                "headers": {"Authorization": "Bearer <finance:read token>",
                            "Content-Type": "application/json"},
                "body": payload,
            },
            "response": {"status": response.status_code, "body": body},
            "default_request": {
                "method": "POST",
                "path": "/mcp/",
                "headers": {"Authorization": "Bearer <finance:read token>",
                            "Content-Type": "application/json"},
                "body": default_payload,
            },
            "default_response": {
                "status": default_response.status_code,
                "body": default_body,
            },
            "checks": checks,
        }
        output = Path(args.output)
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                          encoding="utf-8")
        for name, ok in checks.items():
            print(f"{name}: {ok}")
        print(f"scope={context['scope']} tools={len(context['tools'])} "
              f"categories={len(context['categories'])} hidden={hidden}")
        print(f"month_summary={json.dumps(context['month_summary']['by_currency'])}")
        print(f"ok: {all(checks.values())}")
        return 0 if all(checks.values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
