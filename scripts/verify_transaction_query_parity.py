"""Prove MCP list_transactions and GET /api/v1/transactions share one contract.

The script drives the real ASGI app in-process (no external server, no real
ledger): a temporary synthetic SQLite database is seeded, then the same
arguments are sent to the MCP JSON-RPC endpoint and to the HTTP route. It
fails non-zero if the responses differ.

Run from the repository root:

    python scripts/verify_transaction_query_parity.py \
        --output docs/evidence/2026-12-06-chain2a-transaction-query/parity.json

The JSON written there contains the raw request and response for every call,
the cursor-paging union/intersection proof, the empty-result case and the
invalid-argument cases.
"""
from __future__ import annotations

import argparse
import json
import sys
import tempfile
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

# The script lives outside backend/ so the Windows installer manifest (which
# hashes every non-test backend module) does not treat it as a runtime file.
BACKEND = Path(__file__).resolve().parent.parent / "backend"
sys.path.insert(0, str(BACKEND))

from fastapi.testclient import TestClient

import app as core
import oauth_support
from config import LOCAL_TIMEZONE

TZ = ZoneInfo(LOCAL_TIMEZONE)


def ms(value: str) -> int:
    return int(datetime.strptime(value, "%Y-%m-%d %H:%M").replace(tzinfo=TZ).timestamp() * 1000)


ROWS = [
    ("verify:q:1", ms("2026-12-01 09:00"), 2500, "FOOD", "Starbucks Coffee", "EXPENSE"),
    ("verify:q:2", ms("2026-12-02 12:00"), 1800, "FOOD", "McDonald's", "EXPENSE"),
    ("verify:q:3", ms("2026-12-02 12:00"), 3200, "FOOD", "Coffee Bean", "EXPENSE"),
    ("verify:q:4", ms("2026-12-02 18:00"), 500, "TRANSPORT", "Metro", "EXPENSE"),
    ("verify:q:5", ms("2026-12-03 15:00"), 29900, "SHOPPING", "Uniqlo", "EXPENSE"),
    ("verify:q:6", ms("2026-12-05 10:00"), 1500000, "SALARY", "Acme Payroll", "INCOME"),
    ("verify:q:7", ms("2026-11-30 23:59"), 900, "FOOD", "Night Cafe", "EXPENSE"),
]

ADMIN_TOKEN = "parity-admin-token-1234567890"


class Surfaces:
    def __init__(self, client: TestClient):
        self.client = client
        self.mcp_headers = {
            "Authorization": "Bearer " + ADMIN_TOKEN,
            "Accept": "application/json, text/event-stream",
            "Content-Type": "application/json",
            "MCP-Protocol-Version": "2025-06-18",
        }
        self.admin_headers = {"X-Admin-Token": ADMIN_TOKEN}
        self.next_id = 1

    def mcp(self, arguments: dict) -> dict:
        request = {
            "jsonrpc": "2.0", "id": self.next_id, "method": "tools/call",
            "params": {"name": "list_transactions", "arguments": arguments},
        }
        self.next_id += 1
        response = self.client.post("/mcp/", headers=self.mcp_headers, json=request)
        raw = response.json()
        result = raw.get("result", {})
        tool_result = None
        if result.get("content"):
            tool_result = json.loads(result["content"][0]["text"])
        return {
            "request": request,
            "http_status": response.status_code,
            "response": raw,
            "tool_result": tool_result,
            "is_error": bool(result.get("isError")),
        }

    def http(self, params: dict) -> dict:
        clean = {key: str(value) for key, value in params.items() if value is not None}
        response = self.client.get("/api/v1/transactions", params=clean,
                                   headers=self.admin_headers)
        try:
            body = response.json()
        except ValueError:
            body = response.text
        return {
            "request": {"method": "GET", "path": "/api/v1/transactions", "params": clean},
            "http_status": response.status_code,
            "response": body,
        }


def ids(body: dict) -> list[int]:
    return [item["id"] for item in body["items"]]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path,
                        default=Path("query-parity-evidence.json"))
    args = parser.parse_args()

    temp = tempfile.TemporaryDirectory(prefix="openmargin-query-parity-")
    root = Path(temp.name)
    core.DB = root / "transactions.sqlite"
    core.DEVICE_TOKEN = "parity-device-token-1234567890"
    core.ADMIN_TOKEN = ADMIN_TOKEN
    oauth_support.OAUTH_DB = root / "oauth.sqlite"

    evidence: dict = {
        "generated_at": datetime.now(TZ).isoformat(),
        "ledger_timezone": LOCAL_TIMEZONE,
        "dataset": [
            {"event_id": event_id, "timestamp_ms": stamp, "amount_cents": amount,
             "category": category, "merchant": merchant, "direction": direction}
            for event_id, stamp, amount, category, merchant, direction in ROWS
        ],
        "scenarios": {},
        "checks": {},
    }
    failures: list[str] = []

    with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
        with core.db_connection() as db:
            for event_id, stamp, amount, category, merchant, direction in ROWS:
                db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, stamp, amount, "CNY", direction, "MANUAL",
                     category, merchant, "confirmed"))
        surfaces = Surfaces(client)

        def compare(name: str, arguments: dict) -> tuple[dict, dict, dict]:
            mcp = surfaces.mcp(arguments)
            http = surfaces.http(arguments)
            if mcp["http_status"] != 200 or mcp["is_error"]:
                failures.append(f"{name}: MCP call failed: {mcp}")
            if http["http_status"] != 200:
                failures.append(f"{name}: HTTP call failed: {http}")
            equal = mcp["tool_result"] == http["response"]
            if not equal:
                failures.append(f"{name}: MCP and HTTP bodies differ")
            scenario = {
                "arguments": arguments,
                "mcp": mcp,
                "http": http,
                "mcp_ids": ids(mcp["tool_result"] or {}),
                "http_ids": ids(http["response"] or {}),
                "id_sets_equal": set(ids(mcp["tool_result"] or {}))
                                 == set(ids(http["response"] or {})),
                "responses_identical": equal,
            }
            evidence["scenarios"][name] = scenario
            return scenario, mcp, http

        # AC-1 proof: one condition.
        single, _, _ = compare("single_condition_category_food", {"category": "FOOD"})

        # AC-1 proof: three conditions intersect.
        intersection, _, _ = compare("three_condition_intersection", {
            "date_from": "2026-12-02", "date_to": "2026-12-02",
            "category": "FOOD", "amount_min": 2000,
        })

        # AC-1 proof: two cursor pages, plus union/intersection against the
        # unpaginated result.
        unpaginated, _, _ = compare("unpaginated_baseline", {"limit": 500})
        page_one, _, _ = compare("cursor_page_one", {"limit": 4})
        cursor = page_one["mcp"]["tool_result"]["next_cursor"]
        page_two, _, _ = compare("cursor_page_two", {"limit": 4, "cursor": cursor})
        all_ids = ids(unpaginated["mcp"]["tool_result"])
        union = ids(page_one["mcp"]["tool_result"]) + ids(page_two["mcp"]["tool_result"])
        overlap = set(ids(page_one["mcp"]["tool_result"])) & set(ids(page_two["mcp"]["tool_result"]))
        paging_ok = sorted(union) == sorted(all_ids) and not overlap
        if not paging_ok:
            failures.append("cursor paging union/intersection proof failed")
        evidence["checks"]["cursor_paging"] = {
            "cursor_used": cursor,
            "page_one_ids": ids(page_one["mcp"]["tool_result"]),
            "page_two_ids": ids(page_two["mcp"]["tool_result"]),
            "unpaginated_ids": all_ids,
            "union_equals_unpaginated": sorted(union) == sorted(all_ids),
            "intersection_is_empty": not overlap,
            "next_cursor_after_page_two": page_two["mcp"]["tool_result"]["next_cursor"],
        }

        # Empty result must be items: [], not an error.
        empty, _, _ = compare("empty_result_health", {"category": "HEALTH"})
        empty_ok = (empty["http"]["http_status"] == 200
                    and empty["http"]["response"] == {"items": [], "has_more": False,
                                                      "next_cursor": None}
                    and not empty["mcp"]["is_error"])
        if not empty_ok:
            failures.append("empty result is not items: []")
        evidence["checks"]["empty_result"] = {"ok": empty_ok,
                                              "http_status": empty["http"]["http_status"],
                                              "body": empty["http"]["response"]}

        # Invalid arguments must be explicit on both surfaces.
        bad_http = surfaces.http({"date_from": "2026-13-01"})
        bad_mcp = surfaces.mcp({"direction": "SIDEWAYS"})
        invalid_ok = (bad_http["http_status"] == 422
                      and bool(bad_http["response"].get("detail"))
                      and "error" in (bad_mcp["tool_result"] or {})
                      and bool(bad_mcp["tool_result"]["error"]))
        if not invalid_ok:
            failures.append("invalid arguments did not report explicit errors")
        evidence["checks"]["invalid_arguments"] = {
            "ok": invalid_ok,
            "http": bad_http,
            "mcp": bad_mcp,
        }

        evidence["checks"]["parity_all_scenarios"] = all(
            scenario["responses_identical"]
            for scenario in evidence["scenarios"].values()
        )

    evidence["ok"] = not failures
    evidence["failures"] = failures
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                           encoding="utf-8")
    temp.cleanup()

    print(f"evidence written to {args.output.resolve()}")
    for name, scenario in evidence["scenarios"].items():
        print(f"{name}: mcp_ids={scenario['mcp_ids']} http_ids={scenario['http_ids']} "
              f"identical={scenario['responses_identical']}")
    print("cursor_paging:", json.dumps(evidence["checks"]["cursor_paging"], ensure_ascii=False))
    print("empty_result:", json.dumps(evidence["checks"]["empty_result"], ensure_ascii=False))
    print("invalid_arguments_ok:", evidence["checks"]["invalid_arguments"]["ok"])
    print("ok:", evidence["ok"])
    if failures:
        for failure in failures:
            print("FAILED:", failure, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
