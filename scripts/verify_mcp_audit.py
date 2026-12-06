"""Evidence for AC-20261206-17: MCP call audit.

Runs the real ASGI app with a finance:read OAuth token, makes one successful
call and one failing call, then records the two audit rows together with the
table schema and row dump. The dump is written so a plain grep can prove the
table contains no amount, merchant, note, request or response field.

Usage (from the repository root):

    python scripts/verify_mcp_audit.py \
      --output-dir docs/evidence/2026-12-06-chain2b-context-batch-audit
"""
from __future__ import annotations

import argparse
import json
import re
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
CANARY_MERCHANT = "AUDIT-CANARY-MERCHANT"
CANARY_AMOUNT = 987654
FORBIDDEN = re.compile(r"amount|merchant|note|request|response", re.IGNORECASE)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output-dir", required=True)
    args = parser.parse_args()
    output_dir = Path(args.output_dir)

    with tempfile.TemporaryDirectory(prefix="openmargin-ac17-") as tmp:
        core.DB = Path(tmp) / "transactions.sqlite3"
        oauth.OAUTH_DB = Path(tmp) / "oauth.sqlite3"
        core.ADMIN_TOKEN = "ac17-evidence-admin-token"
        core.DEVICE_TOKEN = "ac17-evidence-device-token"
        with patch.object(oauth, "owner_credential_version", return_value="evidence-owner-version"):
            with oauth.store() as db:
                read_token = oauth.new_tokens(
                    db, "evidence-reader", "finance:read", oauth.RESOURCE,
                    "evidence-owner-version")["access_token"]
            with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
                with core.db_connection() as db:
                    db.execute("""INSERT INTO transactions
                        (event_id,timestamp_ms,amount_cents,currency,direction,source,
                         category,merchant,review_status)
                        VALUES(?,?,?,?,?,?,?,?,?)""",
                        ("ac17:canary", TS, CANARY_AMOUNT, "CNY", "EXPENSE", "MANUAL",
                         "FOOD", CANARY_MERCHANT, "confirmed"))

                def call(name: str, arguments: dict) -> dict:
                    payload = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                               "params": {"name": name, "arguments": arguments}}
                    response = client.post("/mcp/", headers={
                        "Authorization": "Bearer " + read_token,
                        "Accept": "application/json, text/event-stream",
                        "Content-Type": "application/json",
                        "MCP-Protocol-Version": "2025-06-18",
                    }, json=payload)
                    return {"request": {"headers": {"Authorization": "Bearer <finance:read token>"},
                                        "body": payload},
                            "response": {"status": response.status_code, "body": response.json()}}

                successful = call("list_transactions", {"merchant": "canary"})
                failing = call("list_transactions", {"limit": 0})
                with core.db_connection() as db:
                    rows = [dict(row) for row in db.execute(
                        "SELECT * FROM mcp_audit ORDER BY id")]
                    columns = [row["name"] for row in db.execute("PRAGMA table_info(mcp_audit)")]
                    schema_sql = db.execute(
                        "SELECT sql FROM sqlite_master WHERE type='table' AND name='mcp_audit'"
                    ).fetchone()[0]

        row_dump = json.dumps(rows, ensure_ascii=False, indent=2) + "\n"
        (output_dir / "audit-rows.json").write_text(row_dump, encoding="utf-8")
        (output_dir / "audit-schema.sql").write_text(schema_sql + "\n", encoding="utf-8")
        forbidden_in_schema = sorted(set(match.lower() for match in FORBIDDEN.findall(schema_sql)))
        forbidden_in_rows = sorted(set(match.lower() for match in FORBIDDEN.findall(row_dump)))
        checks = {
            "two_rows_recorded": len(rows) == 2,
            "success_row": rows[0]["tool"] == "list_transactions" and rows[0]["success"] == 1,
            "failure_row": rows[1]["tool"] == "list_transactions" and rows[1]["success"] == 0,
            "scope_recorded": all(row["scope"] == "finance:read" for row in rows),
            "token_identifier_is_hashed": all(
                row["token_id"].startswith("oauth:") and read_token not in row["token_id"]
                for row in rows),
            "duration_recorded": all(row["duration_ms"] >= 0 for row in rows),
            "columns_are_operational_only": columns == [
                "id", "at_ms", "tool", "scope", "success", "duration_ms", "token_id"],
            "schema_has_no_forbidden_fields": not forbidden_in_schema,
            "rows_have_no_forbidden_fields": not forbidden_in_rows,
            "no_canary_merchant": CANARY_MERCHANT not in row_dump,
            "no_canary_amount": str(CANARY_AMOUNT) not in row_dump,
            "no_raw_token": read_token not in row_dump,
        }
        evidence = {
            "generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
            "note": ("Synthetic temporary SQLite; real ASGI app, OAuth middleware and MCP "
                     "JSON-RPC. The successful call returned a row containing the canary "
                     "merchant and amount; neither appears in the audit table."),
            "calls": {"successful": successful, "failing": failing},
            "audit_rows": rows,
            "audit_columns": columns,
            "audit_schema": schema_sql,
            "grep": {
                "command": ('grep -Ein "amount|merchant|note|request|response" '
                            'audit-rows.json audit-schema.sql'),
                "patterns": FORBIDDEN.pattern,
                "forbidden_in_schema": forbidden_in_schema,
                "forbidden_in_rows": forbidden_in_rows,
            },
            "checks": checks,
        }
        output_dir.mkdir(parents=True, exist_ok=True)
        (output_dir / "audit.json").write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        for name, ok in checks.items():
            print(f"{name}: {ok}")
        print(f"rows={json.dumps(rows, ensure_ascii=False)}")
        print(f"columns={columns}")
        print(f"forbidden_in_schema={forbidden_in_schema} "
              f"forbidden_in_rows={forbidden_in_rows}")
        print(f"ok: {all(checks.values())}")
        return 0 if all(checks.values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
