"""AC-20261206-12 evidence: the finance:read scope cannot reach any write tool.

Every registered write tool is called through the real HTTP MCP endpoint with
a read-only OAuth token. The script records the status and error body, proves
the ledger, category, merchant-rule and audit tables are unchanged, and shows
the same token still reaches read tools (including the dry-run import).

Usage (from the repository root):

    python scripts/verify_mcp_scope_matrix.py \
      --output docs/evidence/2026-12-06-ac12-scope-matrix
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

# backup_snapshot reads this at import time; export_backup is a read tool and
# is exercised here to obtain a valid restore payload.
os.environ.setdefault("FINANCE_BACKUP_DIR", str(REPO_ROOT / ".tmp-ac12-backups"))

from fastapi.testclient import TestClient  # noqa: E402

import app as core  # noqa: E402
import backup_snapshot  # noqa: E402
import mcp_access  # noqa: E402
import oauth_support as oauth  # noqa: E402

TS = 1791756000000
DENIED_DETAIL = "finance:write scope required"
COUNTED_TABLES = (
    "transactions", "categories", "merchant_rules", "refund_links",
    "expense_budgets", "import_operations", "import_operation_records",
    "transaction_splits", "sync_journal", "mcp_audit",
)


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


def _mcp(client: TestClient, token: str, tool: str, arguments: dict) -> tuple[int, dict]:
    return _rpc(client, token, {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                                "params": {"name": tool, "arguments": arguments}})


def _counts() -> dict[str, int]:
    with core.db_connection() as db:
        return {name: db.execute(f"SELECT COUNT(*) FROM {name}").fetchone()[0]
                for name in COUNTED_TABLES}


def _audit_state(after_rowid: int = 0) -> dict:
    with core.db_connection() as db:
        rows = [dict(row) for row in db.execute(
            """SELECT rowid AS row_id, tool, scope, success FROM mcp_audit
               WHERE rowid > ? ORDER BY rowid""", (after_rowid,))]
    return {"rows": rows, "count": len(rows)}


def _write_arguments(expense: int, refund: int, rule_id: int, bill: bytes,
                     archive_base64: str, archive_sha256: str) -> dict[str, dict]:
    encoded = base64.b64encode(bill).decode("ascii")
    return {
        "create_transactions": {"request_id": str(uuid.uuid4()), "items": [{
            "timestamp_ms": TS + 3000, "amount_cents": 700, "direction": "EXPENSE",
            "currency": "CNY", "category": "OTHER", "merchant": "scope batch"}]},
        "update_transactions": {"request_id": str(uuid.uuid4()), "items": [
            {"id": expense, "amount_cents": 1200}]},
        "add_record": {"request_id": str(uuid.uuid4()), "timestamp_ms": TS + 4000,
                       "amount_cents": 800, "direction": "EXPENSE",
                       "currency": "CNY", "category": "OTHER", "merchant": "scope add"},
        "edit_record": {"tx_id": expense, "amount_cents": 1300},
        "exclude_record": {"tx_id": expense},
        "delete_record": {"tx_id": expense, "confirm": True},
        "link_refund": {"original_tx_id": expense, "refund_tx_id": refund,
                        "amount_cents": 500},
        "register_merchant_rule": {"needle": "scope rule", "category": "FOOD"},
        "update_merchant_rule": {"rule_id": rule_id, "category": "SHOPPING"},
        "delete_merchant_rule": {"rule_id": rule_id},
        "add_subscription": {"name": "scope sub", "amount_cents": 300,
                             "currency": "CNY", "cadence": "monthly",
                             "next_due_ms": TS + 86400000},
        "edit_subscription": {"subscription_id": 1, "amount_cents": 400},
        "delete_subscription": {"subscription_id": 1, "confirm": True},
        "set_monthly_budget": {"month": "2026-12", "amount_cents": 50000},
        "create_category": {"name": "矩阵越权"},
        "rename_category": {"category": "矩阵分类", "new_name": "矩阵改名"},
        "delete_category": {"category": "矩阵删除", "reassign_to": "OTHER",
                            "confirm": True},
        "hide_category": {"category": "矩阵隐藏"},
        "restore_category": {"category": "矩阵隐藏"},
        "create_tag": {"name": "矩阵标签"},
        "rename_tag": {"tag": "矩阵标签", "new_name": "矩阵标签改"},
        "delete_tag": {"tag": "矩阵标签", "confirm": True},
        "tag_record": {"tx_id": expense, "add_tags": ["矩阵"]},
        "tag_transactions": {"request_id": str(uuid.uuid4()),
                             "items": [{"id": expense, "add_tags": ["矩阵"]}]},
        "execute_import": {"content_base64": encoded, "filename": "scope.csv"},
        "undo_operation": {"operation_id": "imp_scope_matrix"},
        "restore_backup": {"archive_base64": archive_base64, "confirm": True,
                           "archive_sha256": archive_sha256},
        "webdav_upload_backup": {},
    }


def _redacted(arguments: dict) -> dict:
    """Keep the request shape in the evidence without embedding 64 KiB blobs."""
    redacted = {}
    for key, value in arguments.items():
        if key.endswith("_base64"):
            redacted[key] = "<base64 payload>"
        else:
            redacted[key] = value
    return redacted


def _tool_text(body: dict) -> dict:
    result = body.get("result") or {}
    text = (result.get("content") or [{}])[0].get("text")
    return json.loads(text) if text else {}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=True)
    checks: dict[str, bool] = {}

    with tempfile.TemporaryDirectory(prefix="openmargin-ac12-") as tmp_name:
        tmp = Path(tmp_name)
        core.DB = tmp / "transactions.sqlite3"
        oauth.OAUTH_DB = tmp / "oauth.sqlite3"
        backup_snapshot.BACKUP_DIR = tmp / "backups"
        core.ADMIN_TOKEN = "ac12-evidence-admin-token"

        with patch.object(oauth, "owner_credential_version",
                          return_value="ac12-owner-version"):
            with oauth.store() as db:
                read_token = oauth.new_tokens(
                    db, "ac12-read", "finance:read", oauth.RESOURCE,
                    "ac12-owner-version")["access_token"]
                write_token = oauth.new_tokens(
                    db, "ac12-write", "finance:write", oauth.RESOURCE,
                    "ac12-owner-version")["access_token"]

            with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
                with core.db_connection() as db:
                    expense = db.execute("""INSERT INTO transactions
                        (event_id,timestamp_ms,amount_cents,currency,direction,
                         source,category,merchant,review_status)
                        VALUES(?,?,?,?,?,?,?,?,?)""",
                        ("test:scope:expense", TS, 1000, "CNY", "EXPENSE",
                         "MANUAL", "OTHER", "scope expense", "confirmed")).lastrowid
                    refund = db.execute("""INSERT INTO transactions
                        (event_id,timestamp_ms,amount_cents,currency,direction,
                         source,category,merchant,review_status)
                        VALUES(?,?,?,?,?,?,?,?,?)""",
                        ("test:scope:refund", TS + 1000, 500, "CNY", "INCOME",
                         "MANUAL", "OTHER", "scope refund", "unverified")).lastrowid

                # Control: the same endpoint accepts these writes with a write
                # token, so the denials below are the scope gate, not bad input.
                control = []
                for name in ("矩阵分类", "矩阵删除", "矩阵隐藏"):
                    status, body = _mcp(client, write_token, "create_category",
                                        {"name": name})
                    control.append({"tool": "create_category",
                                    "arguments": {"name": name},
                                    "status": status, "body": body})
                status, body = _mcp(client, write_token, "register_merchant_rule",
                                    {"needle": "matrix merchant", "category": "FOOD"})
                control.append({"tool": "register_merchant_rule",
                                "arguments": {"needle": "matrix merchant",
                                              "category": "FOOD"},
                                "status": status, "body": body})
                _, listed = _mcp(client, read_token, "list_merchant_rules", {})
                rule_id = _tool_text(listed)["items"][0]["id"]
                _json(output / "control-writes.json", {
                    "note": ("Performed with a finance:write token to prove the "
                             "tools and payloads are valid before the read-only "
                             "matrix runs."),
                    "calls": control,
                    "checks": {"all_control_writes_ok": all(
                        item["status"] == 200
                        and not (item["body"].get("result") or {}).get("isError")
                        for item in control)},
                })
                checks["control_write_token_works"] = all(
                    item["status"] == 200
                    and not (item["body"].get("result") or {}).get("isError")
                    for item in control)

                bill = (b"timestamp_ms,amount_cents,currency,direction,merchant,source\n"
                        + f"{TS + 2000},700,CNY,EXPENSE,Scope Shop,WECHAT\n".encode())

                # Read tools must stay available to the same read-only token.
                read_calls = [
                    ("get_bookkeeping_context", {}),
                    ("list_transactions", {"limit": 1}),
                    ("list_merchant_rules", {}),
                    ("preview_import", {
                        "content_base64": base64.b64encode(bill).decode("ascii"),
                        "filename": "scope.csv"}),
                    ("export_transactions_csv", {}),
                    ("export_backup", {}),
                ]
                read_results = []
                archive_base64 = archive_sha256 = ""
                for name, arguments in read_calls:
                    status, body = _mcp(client, read_token, name, arguments)
                    data = _tool_text(body)
                    summary = {"status": status}
                    if name == "get_bookkeeping_context":
                        summary["categories"] = len(data.get("categories") or [])
                        summary["currencies"] = data.get("currencies")
                    elif name == "list_transactions":
                        summary["items"] = len(data.get("items") or [])
                    elif name == "list_merchant_rules":
                        summary["items"] = len(data.get("items") or [])
                    elif name == "preview_import":
                        summary.update({"dry_run": data.get("dry_run"),
                                        "valid": data.get("valid"),
                                        "duplicates": data.get("duplicates"),
                                        "invalid_rows": data.get("invalid_rows")})
                        checks["preview_import_allowed_and_dry_run"] = (
                            status == 200 and data.get("dry_run") is True
                            and data.get("valid") == 1)
                    elif name == "export_transactions_csv":
                        summary.update({"row_count": data.get("row_count"),
                                        "sha256": data.get("sha256")})
                    elif name == "export_backup":
                        archive_base64 = data.get("archive_base64") or ""
                        archive_sha256 = data.get("sha256") or ""
                        summary.update({"size_bytes": data.get("size_bytes"),
                                        "sha256": archive_sha256})
                    read_results.append({"tool": name,
                                         "arguments": _redacted(arguments),
                                         "response": summary})
                _json(output / "read-tools.json", {
                    "token_scope": "finance:read",
                    "calls": read_results,
                    "checks": {
                        "all_read_tools_http_200": all(
                            item["response"]["status"] == 200 for item in read_results),
                        "at_least_three_read_tools": len(read_results) >= 3,
                    },
                })
                checks["read_tools_still_allowed"] = all(
                    item["response"]["status"] == 200 for item in read_results)
                checks["at_least_three_read_tools"] = len(read_results) >= 3

                with core.db_connection() as db:
                    audit_baseline = db.execute(
                        "SELECT COALESCE(MAX(rowid), 0) FROM mcp_audit").fetchone()[0]
                before = _counts()
                matrix = []
                arguments_by_tool = _write_arguments(
                    int(expense), int(refund), int(rule_id), bill,
                    archive_base64, archive_sha256)
                for name, arguments in arguments_by_tool.items():
                    status, body = _mcp(client, read_token, name, arguments)
                    matrix.append({
                        "tool": name,
                        "scope_required": mcp_access.TOOL_SCOPES.get(name),
                        "request_arguments": _redacted(arguments),
                        "status": status,
                        "body": body,
                        "denied": status == 403 and body == {"detail": DENIED_DETAIL},
                    })
                after = _counts()
                audit_after = _audit_state(audit_baseline)
                denied_audit = [row for row in audit_after["rows"]
                                if row["tool"] in arguments_by_tool]
                _json(output / "audit.json", {
                    "baseline_max_rowid": audit_baseline,
                    "rows_after_matrix": audit_after["rows"],
                    "rows_after_matrix_count": audit_after["count"],
                    "denied_tool_rows": denied_audit,
                    "note": ("Only dispatched calls are audited. The 403 requests "
                             "are rejected before tool dispatch, so they add no row."),
                })
                checks["no_audit_rows_for_denied_calls"] = len(denied_audit) == 0

                _json(output / "scope-matrix.json", {
                    "token_scope": "finance:read",
                    "denied_detail": DENIED_DETAIL,
                    "tool_count": len(matrix),
                    "calls": matrix,
                    "checks": {
                        "all_write_tools_denied": all(item["denied"] for item in matrix),
                        "matches_registry": set(arguments_by_tool)
                        == set(mcp_access.WRITE_TOOLS),
                    },
                })
                checks["all_write_tools_denied"] = all(item["denied"] for item in matrix)
                checks["matrix_matches_registry"] = (
                    set(arguments_by_tool) == set(mcp_access.WRITE_TOOLS))

                _json(output / "counts.json", {
                    "tables": list(COUNTED_TABLES),
                    "before_matrix": before,
                    "after_matrix": after,
                    "equal": before == after,
                })
                checks["database_counts_unchanged"] = before == after

                _, listed = _rpc(client, read_token, {
                    "jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}})
                registered = {
                    tool["name"]: {
                        "read_only_hint": tool["annotations"]["readOnlyHint"],
                        "scope": mcp_access.TOOL_SCOPES.get(tool["name"]),
                    }
                    for tool in listed["result"]["tools"]
                }
                misregistered = [
                    name for name, info in registered.items()
                    if info["scope"] is None
                    or (info["read_only_hint"] and info["scope"] != "finance:read")
                    or (not info["read_only_hint"] and info["scope"] != "finance:write")
                ]
                _json(output / "registry.json", {
                    "note": ("Registry audit. A write tool registered as "
                             "finance:read would appear as misregistered here."),
                    "registered_tools": registered,
                    "read_count": len(mcp_access.READ_TOOLS),
                    "write_count": len(mcp_access.WRITE_TOOLS),
                    "misregistered": misregistered,
                    "fixes_applied": [],
                })
                checks["registry_complete"] = (
                    set(registered) == set(mcp_access.TOOL_SCOPES))
                checks["no_misregistered_tools"] = not misregistered

    checks["all_checks_pass"] = all(checks.values())
    _json(output / "summary.json", {
        "generated_at": "2026-12-06",
        "scope_under_test": "finance:read",
        "write_tools_checked": len(mcp_access.WRITE_TOOLS),
        "checks": checks,
        "ok": checks["all_checks_pass"],
    })
    for name, passed in checks.items():
        print(f"{name}: {passed}")
    print("ok:", checks["all_checks_pass"])
    return 0 if checks["all_checks_pass"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
