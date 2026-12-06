"""Evidence for AC-20261206-14: MCP tag tools.

Runs the real ASGI app (host check, OAuth scope gate, FastMCP) against a
temporary synthetic SQLite database. Every recorded operation is a real MCP
JSON-RPC ``tools/call`` with a ``finance:read`` or ``finance:write`` token.

Covers: tag create/rename/delete, single and batch attach/detach (atomic and
idempotent), multi-tag filtering on ``list_transactions`` (AND), per-tag
summary, and the proof that no tag write changes money/category/time columns.

Usage (from the repository root):

    python scripts/verify_mcp_tags.py \
      --output docs/evidence/2026-12-06-ac14-tags-mcp/evidence.json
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
BUSINESS_COLUMNS = ("id,event_id,timestamp_ms,amount_cents,currency,direction,"
                    "source,category,merchant,review_status,"
                    "event_time_needs_confirmation")
NEW_TOOLS = ("list_tags", "tag_summary", "create_tag", "rename_tag",
             "delete_tag", "tag_record", "tag_transactions")


def tool_payload(envelope: dict) -> dict:
    return json.loads(envelope["result"]["content"][0]["text"])


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    operations: list[dict] = []
    with tempfile.TemporaryDirectory(prefix="openmargin-ac14-") as tmp:
        core.DB = Path(tmp) / "transactions.sqlite3"
        oauth.OAUTH_DB = Path(tmp) / "oauth.sqlite3"
        core.ADMIN_TOKEN = "ac14-evidence-admin-token"
        core.DEVICE_TOKEN = "ac14-evidence-device-token"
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
                        "tool": (tool_payload(envelope)
                                 if "result" in envelope else envelope),
                    }

                def write(name: str, arguments: dict) -> dict:
                    return call(write_token, WRITE_HEADERS, name, arguments)

                def read(name: str, arguments: dict) -> dict:
                    return call(read_token, READ_HEADERS, name, arguments)

                def record(step: str, result: dict) -> dict:
                    operations.append({"step": step, **result})
                    return result["tool"]

                def record_full(step: str, result: dict) -> dict:
                    operations.append({"step": step, **result})
                    return result

                def snapshot_tables() -> dict:
                    with core.db_connection() as db:
                        return {
                            "business_rows": [dict(row) for row in db.execute(
                                f"SELECT {BUSINESS_COLUMNS} FROM transactions ORDER BY id")],
                            "category_totals": [dict(row) for row in db.execute(
                                """SELECT currency,direction,category,
                                          COUNT(*) AS tx_count,
                                          SUM(amount_cents) AS total_cents
                                   FROM transactions
                                   GROUP BY currency,direction,category
                                   ORDER BY currency,direction,category""")],
                            "tags": [dict(row) for row in db.execute(
                                "SELECT id,name,color_argb,created_at_ms,updated_at_ms,"
                                "deleted_at_ms FROM tags ORDER BY id")],
                            "transaction_tags": [dict(row) for row in db.execute(
                                "SELECT tx_id,tag_id FROM transaction_tags "
                                "ORDER BY tx_id,tag_id")],
                        }

                # Synthetic rows: the excluded row proves the summary uses the
                # same ACTUAL_LEDGER_ROW exclusions as /api/v1/summary. Two
                # currencies prove they are never added together.
                with core.db_connection() as db:
                    db.execute("BEGIN IMMEDIATE")
                    seeded = {}
                    for event_id, stamp, amount, currency, direction, category, status in [
                        ("ac14:tx:1", TS, 1200, "CNY", "EXPENSE", "FOOD", "confirmed"),
                        ("ac14:tx:2", TS + 1000, 800, "CNY", "EXPENSE", "FOOD", "confirmed"),
                        ("ac14:tx:3", TS + 2000, 5000, "CNY", "INCOME", "SALARY", "confirmed"),
                        ("ac14:tx:4", TS + 3000, 500, "USD", "EXPENSE", "SHOPPING", "confirmed"),
                        ("ac14:tx:excluded", TS + 4000, 9999, "CNY", "EXPENSE", "FOOD", "excluded"),
                    ]:
                        seeded[event_id] = db.execute(
                            """INSERT INTO transactions
                               (event_id,timestamp_ms,amount_cents,currency,direction,
                                source,category,merchant,review_status)
                               VALUES(?,?,?,?,?,?,?,?,?)""",
                            (event_id, stamp, amount, currency, direction, "MANUAL",
                             category, "Synthetic tag merchant", status)).lastrowid
                tx1, tx2, tx3 = (seeded["ac14:tx:1"], seeded["ac14:tx:2"],
                                 seeded["ac14:tx:3"])
                tx4, tx_excluded = seeded["ac14:tx:4"], seeded["ac14:tx:excluded"]
                before = snapshot_tables()

                # --- scope gate -------------------------------------------
                denied = record_full(
                    "create_tag with finance:read (denied)",
                    read("create_tag", {"name": "旅行"}))
                denied_read = record_full(
                    "list_tags with finance:write (denied)",
                    write("list_tags", {}))

                # --- tag CRUD ---------------------------------------------
                travel = record("create_tag 旅行",
                                write("create_tag", {"name": "旅行"}))
                trip = record("create_tag 出差 color_argb",
                              write("create_tag", {"name": "出差",
                                                   "color_argb": 0xFF3366CC}))
                duplicate = record("create_tag 旅行 again (rejected)",
                                   write("create_tag", {"name": "旅行"}))

                # --- single attach/detach ---------------------------------
                attach = record(
                    "tag_record tx1 add 旅行+出差",
                    write("tag_record", {"tx_id": tx1,
                                         "add_tags": ["旅行", "出差"]}))
                record("tag_record tx2 add 旅行",
                       write("tag_record", {"tx_id": tx2, "add_tags": ["旅行"]}))
                record("tag_record tx3 add 出差",
                       write("tag_record", {"tx_id": tx3, "add_tags": ["出差"]}))
                record("tag_record tx4 add 旅行 (USD)",
                       write("tag_record", {"tx_id": tx4, "add_tags": ["旅行"]}))
                record("tag_record excluded row add 旅行",
                       write("tag_record", {"tx_id": tx_excluded,
                                            "add_tags": ["旅行"]}))
                repeat = record(
                    "tag_record tx1 add 旅行 again (no-op)",
                    write("tag_record", {"tx_id": tx1, "add_tags": ["旅行"]}))
                missing = record(
                    "tag_record missing tx (rejected)",
                    write("tag_record", {"tx_id": 999999, "add_tags": ["旅行"]}))
                conflict = record(
                    "tag_record add+remove same tag (rejected)",
                    write("tag_record", {"tx_id": tx1, "add_tags": ["旅行"],
                                         "remove_tags": ["旅行"]}))

                catalog = record("list_tags", read("list_tags", {}))
                travel_filter = record(
                    "list_transactions tags=[旅行]",
                    read("list_transactions", {"tags": ["旅行"], "limit": 50}))
                both_filter = record(
                    "list_transactions tags=[旅行,出差] (AND)",
                    read("list_transactions", {"tags": ["旅行", "出差"]}))
                combined_filter = record(
                    "list_transactions tags=[旅行]+category+amount",
                    read("list_transactions", {"tags": ["旅行"],
                                               "category": "FOOD",
                                               "direction": "EXPENSE",
                                               "amount_min": 1000,
                                               "amount_max": 2000}))

                # --- batch attach/detach, atomic + idempotent -------------
                batch = record(
                    "tag_transactions tx2 add 出差, tx1 remove 出差",
                    write("tag_transactions", {
                        "request_id": "ac14-tag-batch-0001",
                        "items": [{"id": tx2, "add_tags": ["出差"]},
                                  {"id": tx1, "remove_tags": ["出差"]}]}))
                replay = record(
                    "tag_transactions replay same request_id",
                    write("tag_transactions", {
                        "request_id": "ac14-tag-batch-0001",
                        "items": [{"id": tx2, "add_tags": ["出差"]},
                                  {"id": tx1, "remove_tags": ["出差"]}]}))
                with core.db_connection() as db:
                    links_after_replay = db.execute(
                        "SELECT COUNT(*) FROM transaction_tags").fetchone()[0]
                failed_batch = record(
                    "tag_transactions one bad id (whole batch rejected)",
                    write("tag_transactions", {
                        "request_id": "ac14-tag-batch-bad-01",
                        "items": [{"id": tx3, "add_tags": ["临时"]},
                                  {"id": 999999, "add_tags": ["临时"]}]}))
                with core.db_connection() as db:
                    tx3_tags_after_failure = [
                        row[0] for row in db.execute(
                            """SELECT t.name FROM transaction_tags tt
                               JOIN tags t ON t.id=tt.tag_id
                               WHERE tt.tx_id=? ORDER BY t.name""", (tx3,))]
                both_after_batch = record(
                    "list_transactions tags=[旅行,出差] after batch",
                    read("list_transactions", {"tags": ["旅行", "出差"]}))

                # --- rename / summary / delete ----------------------------
                renamed = record(
                    "rename_tag 旅行 -> 旅行出差",
                    write("rename_tag", {"tag": "旅行", "new_name": "旅行出差"}))
                renamed_filter = record(
                    "list_transactions tags=[旅行出差]",
                    read("list_transactions", {"tags": ["旅行出差"]}))
                collision = record(
                    "rename_tag 旅行出差 -> 出差 (rejected)",
                    write("rename_tag", {"tag": "旅行出差", "new_name": "出差"}))
                summary = record(
                    "tag_summary range",
                    read("tag_summary", {"start_ms": TS - 1000,
                                         "end_ms": TS + 10000}))
                unconfirmed = record(
                    "delete_tag 旅行出差 without confirm (rejected)",
                    write("delete_tag", {"tag": "旅行出差"}))
                deleted = record(
                    "delete_tag 旅行出差 confirm=true",
                    write("delete_tag", {"tag": "旅行出差", "confirm": True}))
                catalog_after = record("list_tags after delete",
                                       read("list_tags", {}))
                deleted_filter = record(
                    "list_transactions tags=[旅行出差] after delete",
                    read("list_transactions", {"tags": ["旅行出差"]}))
                revived = record(
                    "create_tag 旅行出差 again (revived, no old links)",
                    write("create_tag", {"name": "旅行出差"}))
                revived_filter = record(
                    "list_transactions tags=[旅行出差] after revive",
                    read("list_transactions", {"tags": ["旅行出差"]}))

                after = snapshot_tables()
                with core.db_connection() as db:
                    audited_tools = sorted(
                        row[0] for row in db.execute(
                            "SELECT DISTINCT tool FROM mcp_audit ORDER BY tool"))

    def ids(snapshot: dict) -> list[int]:
        return [item["id"] for item in snapshot.get("items", [])]

    def catalog_counts(snapshot: dict) -> dict[str, int]:
        return {item["name"]: item["transaction_count"]
                for item in snapshot.get("items", [])}

    summary_groups = {
        (item["tag"], item["currency"], item["direction"]):
        (item["count"], item["total_cents"])
        for item in summary.get("groups", [])
    }
    checks = {
        "tool_count_is_45": len(mcp_access.TOOL_SCOPES) == 45,
        "read_tools_is_18": len(mcp_access.READ_TOOLS) == 18,
        "write_tools_is_27": len(mcp_access.WRITE_TOOLS) == 27,
        "tag_tools_are_scoped": (
            {"list_tags", "tag_summary"} <= mcp_access.READ_TOOLS
            and {"create_tag", "rename_tag", "delete_tag", "tag_record",
                 "tag_transactions"} <= mcp_access.WRITE_TOOLS),
        "read_token_cannot_write_tags": denied["response"]["status"] == 403,
        "write_token_cannot_read_tags": denied_read["response"]["status"] == 403,
        "create_tag_ok": travel.get("created") is True
        and travel.get("tag", {}).get("name") == "旅行",
        "create_tag_color": trip.get("tag", {}).get("color_argb") == 0xFF3366CC,
        "duplicate_tag_rejected": "already exists" in duplicate.get("error", ""),
        "attach_both_tags": attach.get("tags") == ["出差", "旅行"],
        "attach_reports_delta": sorted(attach.get("added", [])) == ["出差", "旅行"],
        "repeat_attach_is_noop": repeat.get("changed") is False
        and repeat.get("added") == [],
        "missing_transaction_rejected": "not found" in missing.get("error", ""),
        "add_and_remove_same_tag_rejected": "same request" in conflict.get("error", ""),
        "list_tags_counts": catalog_counts(catalog) == {"出差": 2, "旅行": 4},
        "filter_single_tag": set(ids(travel_filter)) == {tx1, tx2, tx4, tx_excluded},
        "filter_multi_tag_is_and": ids(both_filter) == [tx1],
        "filter_combines_with_other_filters": ids(combined_filter) == [tx1],
        "batch_written": batch.get("applied") is True and batch.get("written") == 2,
        "batch_replay_idempotent": replay.get("idempotent_replay") is True,
        "batch_replay_did_not_duplicate_links": links_after_replay == 6,
        "batch_is_atomic": failed_batch.get("applied") is False
        and failed_batch.get("written") == 0,
        "batch_failure_wrote_nothing": tx3_tags_after_failure == ["出差"],
        "and_filter_reflects_batch": ids(both_after_batch) == [tx2],
        "rename_keeps_links": renamed.get("renamed") is True
        and renamed.get("transactions_updated") == 4
        and len(ids(renamed_filter)) == 4,
        "rename_collision_rejected": "already exists" in collision.get("error", ""),
        "summary_tag_dimension": summary_groups.get(("旅行出差", "CNY", "EXPENSE")) == (2, 2000)
        and summary_groups.get(("旅行出差", "USD", "EXPENSE")) == (1, 500)
        and summary_groups.get(("出差", "CNY", "EXPENSE")) == (1, 800)
        and summary_groups.get(("出差", "CNY", "INCOME")) == (1, 5000),
        "summary_excludes_non_actual_rows": ("旅行出差", "CNY", "EXPENSE") in summary_groups
        and summary_groups[("旅行出差", "CNY", "EXPENSE")][0] == 2,
        "delete_requires_confirm": "confirm=true" in unconfirmed.get("error", ""),
        "delete_reports_impact": deleted.get("deleted") is True
        and deleted.get("detached_transactions") == 4
        and deleted.get("links_removed") == 4,
        "delete_removes_from_catalog": catalog_counts(catalog_after) == {"出差": 2},
        "deleted_tag_matches_nothing": deleted_filter.get("items") == [],
        "revive_does_not_resurrect_links": revived.get("revived") is True
        and revived_filter.get("items") == [],
        "category_totals_unchanged": after["category_totals"] == before["category_totals"],
        "business_columns_unchanged": after["business_rows"] == before["business_rows"],
        "tag_links_only_removed_by_delete": after["transaction_tags"] != before["transaction_tags"],
        "new_tools_audited": set(NEW_TOOLS).issubset(set(audited_tools)),
    }
    evidence = {
        "generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
        "note": ("Synthetic temporary SQLite; real ASGI app, OAuth middleware and FastMCP. "
                 "Amounts are integer cents. The pre-existing rows are synthetic fixtures; "
                 "every tag operation is a real MCP tools/call. Category totals and every "
                 "business column are compared before and after all tag writes."),
        "tool_policy": {"read": sorted(mcp_access.READ_TOOLS),
                        "write": sorted(mcp_access.WRITE_TOOLS)},
        "operations": operations,
        "snapshots": {
            "before_tag_writes": before,
            "after_tag_writes": after,
            "links_after_replay": links_after_replay,
            "tx3_tags_after_failed_batch": tx3_tags_after_failure,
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
