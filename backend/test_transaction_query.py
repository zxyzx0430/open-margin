"""Transaction query contract: shared parsing, HTTP, and MCP semantics."""
import base64
import tempfile
import unittest
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

from fastapi.testclient import TestClient

import app as core
import mcp_service

def _unwrap(body):
    """Return the business payload of one tool call.

    Tools answer with the uniform envelope; these tests assert on the payload,
    so unwrap here instead of repeating it at every call site.
    """
    from test_support import unwrap
    return unwrap(body)


class _Svc:
    """Proxy that calls the real tools and hands back the payload."""

    def __getattr__(self, name):
        import mcp_service
        target = getattr(mcp_service, name)
        if not callable(target):
            return target
        def call(*args, **kwargs):
            return _unwrap(target(*args, **kwargs))
        return call


svc = _Svc()

from transaction_query import (
    QueryValidationError,
    TransactionQuery,
    execute_transaction_query,
    parse_transaction_query,
)

TZ = ZoneInfo("Asia/Shanghai")


def ms(value: str) -> int:
    return int(datetime.strptime(value, "%Y-%m-%d %H:%M").replace(tzinfo=TZ).timestamp() * 1000)


class TransactionQueryTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        core.DB = Path(self.tmp.name) / "transactions.sqlite"
        core.DEVICE_TOKEN = "test-device-key-1234567890"
        core.ADMIN_TOKEN = "test-admin-key-1234567890"
        self.client = TestClient(core.app)
        self.admin = {"X-Admin-Token": core.ADMIN_TOKEN}
        # Insertion order is also id order. The two 2026-12-02 12:00 rows share
        # a timestamp on purpose: paging must fall back to the id tie-breaker.
        rows = [
            ("test:q:1", ms("2026-12-01 09:00"), 2500, "FOOD", "Starbucks Coffee", "EXPENSE"),
            ("test:q:2", ms("2026-12-02 12:00"), 1800, "FOOD", "McDonald's", "EXPENSE"),
            ("test:q:3", ms("2026-12-02 12:00"), 3200, "FOOD", "Coffee Bean", "EXPENSE"),
            ("test:q:4", ms("2026-12-02 18:00"), 500, "TRANSPORT", "Metro", "EXPENSE"),
            ("test:q:5", ms("2026-12-03 15:00"), 29900, "SHOPPING", "Uniqlo", "EXPENSE"),
            ("test:q:6", ms("2026-12-05 10:00"), 1500000, "SALARY", "Acme Payroll", "INCOME"),
            ("test:q:7", ms("2026-11-30 23:59"), 900, "FOOD", "Night Cafe", "EXPENSE"),
        ]
        with core.db_connection() as db:
            for event_id, stamp, amount, category, merchant, direction in rows:
                db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, stamp, amount, "CNY", direction, "MANUAL",
                     category, merchant, "confirmed"))
        self.ids = {event_id: index + 1 for index, (event_id, *_rest) in enumerate(rows)}

    def tearDown(self):
        self.client.close()
        self.tmp.cleanup()

    # --- parser ---------------------------------------------------------

    def test_dates_are_inclusive_local_calendar_days(self):
        query = parse_transaction_query(date_from="2026-12-02", date_to="2026-12-02")
        self.assertEqual(query.date_from_ms, ms("2026-12-02 00:00"))
        self.assertEqual(query.date_to_ms, ms("2026-12-03 00:00"))

    def test_parser_normalizes_values(self):
        query = parse_transaction_query(category=" food ", direction="expense",
                                        amount_min="100", amount_max=200,
                                        limit="5", merchant="  ")
        self.assertEqual(query.category, "food")
        self.assertEqual(query.direction, "EXPENSE")
        self.assertEqual((query.amount_min, query.amount_max), (100, 200))
        self.assertEqual(query.limit, 5)
        self.assertIsNone(query.merchant)

    def test_parser_rejects_invalid_values(self):
        cases = [
            ({"date_from": "2026-13-01"}, "date_from"),
            ({"date_from": "2026-2-01"}, "date_from"),
            ({"date_from": 20261201}, "date_from"),
            ({"date_from": "2026-12-03", "date_to": "2026-12-02"}, "date_from"),
            ({"direction": "TRANSFER"}, "direction"),
            ({"amount_min": -1}, "amount_min"),
            ({"amount_min": 2**63}, "amount_min"),
            ({"before_ms": 2**63}, "before_ms"),
            ({"amount_min": 200, "amount_max": 100}, "amount_min"),
            ({"amount_min": "1.5"}, "amount_min"),
            ({"limit": 0}, "limit"),
            ({"limit": 501}, "limit"),
            ({"limit": "many"}, "limit"),
            ({"cursor": "not-a-cursor"}, "cursor"),
            ({"category": ["FOOD"]}, "category"),
            ({"tags": 123}, "tags"),
            ({"tags": [""]}, "tags"),
            ({"tags": [f"tag-{i}" for i in range(21)]}, "tags"),
        ]
        for arguments, field in cases:
            with self.subTest(arguments=arguments):
                with self.assertRaises(QueryValidationError) as caught:
                    parse_transaction_query(**arguments)
                self.assertIn(field, str(caught.exception))

    # --- HTTP and MCP behavior -----------------------------------------

    def http(self, **params):
        response = self.client.get("/api/v1/transactions", params=params, headers=self.admin)
        self.assertEqual(response.status_code, 200, response.text)
        return response.json()

    def mcp(self, **arguments):
        body = svc.list_transactions(**arguments)
        self.assertNotIn("error", body, body)
        # These tests compare the MCP payload to the HTTP payload field by
        # field, so drop the envelope's ok flag.
        return {k: v for k, v in body.items() if k != "ok"}

    def test_single_condition_returns_only_matches(self):
        body = self.http(category="food")
        self.assertEqual([item["id"] for item in body["items"]],
                         [self.ids["test:q:3"], self.ids["test:q:2"],
                          self.ids["test:q:1"], self.ids["test:q:7"]])
        self.assertFalse(body["has_more"])
        self.assertIsNone(body["next_cursor"])
        merchant = self.http(merchant="COFFEE")
        self.assertEqual({item["id"] for item in merchant["items"]},
                         {self.ids["test:q:1"], self.ids["test:q:3"]})

    def test_merchant_filter_is_literal_not_like_wildcard(self):
        with core.db_connection() as db:
            wild_id = db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                ("test:q:wild", ms("2026-12-04 09:00"), 100, "CNY", "EXPENSE",
                 "MANUAL", "OTHER", "100% Real_Shop", "confirmed")).lastrowid
        self.assertEqual([item["id"] for item in self.http(merchant="%")["items"]],
                         [wild_id])
        self.assertEqual([item["id"] for item in self.http(merchant="_")["items"]],
                         [wild_id])
        self.assertEqual(self.http(merchant="%X")["items"], [])
        self.assertEqual([item["id"] for item in self.http(merchant="100% real")["items"]],
                         [wild_id])

    def test_three_conditions_intersect(self):
        params = {"date_from": "2026-12-02", "date_to": "2026-12-02",
                  "category": "FOOD", "direction": "EXPENSE", "amount_min": "2000"}
        body = self.http(**params)
        self.assertEqual([item["id"] for item in body["items"]], [self.ids["test:q:3"]])
        self.assertEqual(body, self.mcp(**params))

    def test_empty_result_is_items_empty_not_error(self):
        body = self.http(category="HEALTH")
        self.assertEqual(body["items"], [])
        self.assertFalse(body["has_more"])
        self.assertIsNone(body["next_cursor"])
        self.assertEqual(self.mcp(category="HEALTH"), body)

    def test_tag_filter_is_and_case_insensitive_and_matches_http(self):
        """AC-20261206-14: multiple tags intersect; either surface agrees."""
        import ledger_catalog
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.set_transaction_tags(
                db, self.ids["test:q:1"], ["Travel", "出差"])
            ledger_catalog.set_transaction_tags(
                db, self.ids["test:q:2"], ["travel"])
            ledger_catalog.set_transaction_tags(
                db, self.ids["test:q:3"], ["出差"])
        single = self.http(tags=["TRAVEL"])
        self.assertEqual([item["id"] for item in single["items"]],
                         [self.ids["test:q:2"], self.ids["test:q:1"]])
        self.assertEqual(single["items"][0]["tags"], ["Travel"])
        both = self.http(tags=["travel", "出差"])
        self.assertEqual([item["id"] for item in both["items"]],
                         [self.ids["test:q:1"]])
        self.assertEqual(both, self.mcp(tags=["travel", "出差"]))
        # AND semantics: adding a tag can only narrow the result.
        self.assertLessEqual({item["id"] for item in both["items"]},
                             {item["id"] for item in single["items"]})
        self.assertEqual(self.http(tags=["travel", "不存在"])["items"], [])
        # Combining with the other filters still intersects.
        combined = self.http(tags=["travel"], category="FOOD",
                             amount_min="2000")
        self.assertEqual([item["id"] for item in combined["items"]],
                         [self.ids["test:q:1"]])
        # A deleted tag is not a live filter value and matches nothing.
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.delete_tag(db, "Travel")
        self.assertEqual(self.http(tags=["Travel"])["items"], [])
        self.assertEqual(self.http(tags=["出差"])["items"][0]["id"],
                         self.ids["test:q:3"])
        untagged = self.http(tags=["travel"])
        self.assertEqual(untagged["items"], [])

    def test_tag_filter_uses_sqlite_nocase_identity(self):
        """AC-20261206-14: Straße and STRASSE are two tags, not one predicate."""
        import ledger_catalog
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.set_transaction_tags(
                db, self.ids["test:q:1"], ["Straße", "STRASSE"])
            ledger_catalog.set_transaction_tags(
                db, self.ids["test:q:2"], ["Straße"])
        both = self.http(tags=["Straße", "STRASSE"])
        self.assertEqual([item["id"] for item in both["items"]],
                         [self.ids["test:q:1"]])
        self.assertEqual(both["items"][0]["tags"], ["STRASSE", "Straße"])
        # ASCII case variants still collapse to one tag, matching NOCASE.
        single = self.http(tags=["straße", "Straße"])
        self.assertEqual({item["id"] for item in single["items"]},
                         {self.ids["test:q:1"], self.ids["test:q:2"]})

    def test_invalid_http_parameters_return_422_with_reason(self):
        cases = [
            {"date_from": "2026-13-01"},
            {"direction": "SIDEWAYS"},
            {"amount_min": "-5"},
            {"amount_min": "2", "amount_max": "1"},
            {"limit": "0"},
            {"limit": "501"},
            {"cursor": "garbage"},
        ]
        for params in cases:
            with self.subTest(params=params):
                response = self.client.get("/api/v1/transactions", params=params,
                                           headers=self.admin)
                self.assertEqual(response.status_code, 422, response.text)
                self.assertTrue(response.json()["detail"])

    def test_invalid_mcp_parameters_return_explicit_error(self):
        for arguments in ({"date_to": "2026-02-30"}, {"direction": "SIDEWAYS"},
                          {"amount_min": -1}, {"amount_max": 1, "amount_min": 2},
                          {"limit": 0}, {"cursor": "garbage"}):
            with self.subTest(arguments=arguments):
                body = svc.list_transactions(**arguments)
                self.assertIn("error", body)
                self.assertTrue(body["error"])

    def test_integer_bounds_are_validated_before_sqlite(self):
        # SQLite binds signed 64-bit integers; larger values would otherwise
        # raise OverflowError and turn into a 500 instead of a validation error.
        too_big = str(2**63)
        response = self.client.get("/api/v1/transactions",
                                   params={"amount_min": too_big}, headers=self.admin)
        self.assertEqual(response.status_code, 422, response.text)
        self.assertIn("amount_min", response.json()["detail"])
        body = svc.list_transactions(amount_min=2**63)
        self.assertIn("error", body)
        self.assertIn("amount_min", body["error"])
        cursor = base64.urlsafe_b64encode(f"{2**63}:1".encode()).decode().rstrip("=")
        response = self.client.get("/api/v1/transactions",
                                   params={"cursor": cursor}, headers=self.admin)
        self.assertEqual(response.status_code, 422, response.text)
        self.assertIn("cursor", response.json()["detail"])
        body = svc.list_transactions(cursor=cursor)
        self.assertIn("error", body)
        self.assertIn("cursor", body["error"])

    def test_category_filter_expands_a_parent_branch(self):
        """AC-20261206-C4-03: a parent selection covers its whole branch."""
        import ledger_catalog
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.create_category(db, "饮品")
            ledger_catalog.create_category(db, "咖啡", parent_id="饮品")
            ledger_catalog.create_category(db, "奶茶", parent_id="饮品")
            ledger_catalog.create_category(db, "拿铁")
            ledger_catalog.create_category(db, "Drinks")
            ledger_catalog.create_category(db, "Latte", parent_id="Drinks")
        rows = [
            ("test:q:branch-parent", "饮品", 500),
            ("test:q:branch-child", "咖啡", 300),
            ("test:q:branch-child2", "奶茶", 200),
            ("test:q:branch-other", "拿铁", 100),
            ("test:q:branch-ascii-parent", "Drinks", 700),
            ("test:q:branch-ascii-child", "Latte", 600),
        ]
        ids = {}
        with core.db_connection() as db:
            for index, (event_id, category, amount) in enumerate(rows):
                ids[event_id] = db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, ms("2026-12-04 10:00") + index, amount, "CNY",
                     "EXPENSE", "MANUAL", category, "branch", "confirmed")).lastrowid

        def selected(body):
            return [item["id"] for item in body["items"]]

        expected_branch = [ids["test:q:branch-child2"], ids["test:q:branch-child"],
                           ids["test:q:branch-parent"]]
        body = self.http(category="饮品")
        self.assertEqual(selected(body), expected_branch)
        self.assertEqual(body, self.mcp(category="饮品"))
        # A child selection is only that child.
        child = self.http(category="咖啡")
        self.assertEqual(selected(child), [ids["test:q:branch-child"]])
        self.assertEqual(child, self.mcp(category="咖啡"))
        # The display name resolves to the same branch as the stable key.
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.rename_category(db, "饮品", "饮品酒水")
        renamed = self.http(category="饮品酒水")
        self.assertEqual(selected(renamed), expected_branch)
        self.assertEqual(renamed, self.mcp(category="饮品酒水"))
        # Custom keys stay ASCII case-insensitive after the lookup.
        ascii_branch = self.http(category="drinks")
        self.assertEqual(set(selected(ascii_branch)),
                         {ids["test:q:branch-ascii-parent"],
                          ids["test:q:branch-ascii-child"]})
        # A key the catalog does not know is not expanded and matches nothing.
        self.assertEqual(self.http(category="NO_SUCH_CATEGORY")["items"], [])
        self.assertEqual(self.mcp(category="NO_SUCH_CATEGORY")["items"], [])

    def test_summaries_append_parent_id_without_folding_totals(self):
        """AC-20261206-C4-02: category groups keep their numbers, gain parent_id."""
        import ledger_catalog
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.create_category(db, "饮品")
            ledger_catalog.create_category(db, "咖啡", parent_id="饮品")
            for event_id, category, amount in (
                ("test:q:sum-parent", "饮品", 500),
                ("test:q:sum-child", "咖啡", 300),
                ("test:q:sum-top", "拿铁", 100),
            ):
                db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, ms("2026-12-05 12:00"), amount, "CNY", "EXPENSE",
                     "MANUAL", category, "summary", "confirmed"))
        interval = {"start_ms": ms("2026-12-04 00:00"),
                    "end_ms": ms("2026-12-06 00:00")}
        response = self.client.get("/api/v1/summary", params=interval,
                                   headers=self.admin)
        self.assertEqual(response.status_code, 200, response.text)
        groups = {group["category"]: group for group in response.json()["groups"]}
        self.assertEqual(groups["饮品"]["total_cents"], 500)
        self.assertEqual(groups["咖啡"]["total_cents"], 300)
        self.assertEqual(groups["拿铁"]["total_cents"], 100)
        self.assertIsNone(groups["饮品"]["parent_id"])
        self.assertEqual(groups["咖啡"]["parent_id"], "饮品")
        self.assertIsNone(groups["拿铁"]["parent_id"])
        mcp_summary = svc.spending_summary(**interval)
        self.assertNotIn("error", mcp_summary)
        mcp_groups = {group["category"]: group for group in mcp_summary["groups"]}
        for category in ("饮品", "咖啡", "拿铁"):
            self.assertEqual(mcp_groups[category]["amount_cents"],
                             groups[category]["total_cents"])
            self.assertEqual(mcp_groups[category]["parent_id"],
                             groups[category]["parent_id"])
        # No folding: parent and child stay separate rows (500 + 300, never 800 in one).
        self.assertEqual(sum(group["total_cents"]
                             for group in response.json()["groups"]
                             if group["category"] in {"饮品", "咖啡"}), 800)
        self.assertNotIn(800, [group["total_cents"] for group in
                               response.json()["groups"]])

    def test_cursor_paging_covers_every_row_once(self):
        complete = self.http(limit="500")
        expected = [item["id"] for item in complete["items"]]
        self.assertEqual(len(expected), 7)
        collected, pages = self.pages({}, limit=2)
        self.assertEqual(collected, expected)
        self.assertEqual(len(collected), len(set(collected)))
        self.assertEqual(len(pages), 4)
        self.assertTrue(pages[-1]["has_more"] is False)
        self.assertIsNone(pages[-1]["next_cursor"])

    def test_cursor_paging_intersects_with_filters(self):
        expected = [item["id"] for item in self.http(category="FOOD", limit="500")["items"]]
        collected, _pages = self.pages({"category": "FOOD"}, limit=2)
        self.assertEqual(collected, expected)
        self.assertEqual(len(collected), len(set(collected)))

    def test_cursor_is_stable_at_identical_timestamps(self):
        # Rows 2 and 3 share a timestamp; a page boundary between them must not
        # repeat or skip either one.
        collected, pages = self.pages({"category": "FOOD"}, limit=2)
        self.assertEqual(collected, [3, 2, 1, 7])
        self.assertEqual([item["id"] for item in pages[0]["items"]], [3, 2])
        self.assertEqual([item["id"] for item in pages[1]["items"]], [1, 7])

    def test_mcp_and_http_agree_for_every_parameter(self):
        scenarios = [
            {},
            {"category": "food"},
            {"merchant": "coffee"},
            {"direction": "expense"},
            {"amount_min": 1000, "amount_max": 5000},
            {"date_from": "2026-12-01", "date_to": "2026-12-02"},
            {"date_from": "2026-12-01", "date_to": "2026-12-02",
             "category": "FOOD", "merchant": "a"},
            {"limit": 2},
            {"category": "FOOD", "limit": 2},
        ]
        for arguments in scenarios:
            with self.subTest(arguments=arguments):
                http_params = {key: str(value) for key, value in arguments.items()}
                self.assertEqual(self.http(**http_params), self.mcp(**arguments))

    def test_legacy_before_ms_still_bounds_http_results(self):
        cutoff = ms("2026-12-02 00:00")
        body = self.http(before_ms=str(cutoff))
        self.assertEqual([item["id"] for item in body["items"]],
                         [self.ids["test:q:1"], self.ids["test:q:7"]])

    def test_legacy_list_recent_transactions_is_unchanged(self):
        body = svc.list_recent_transactions(limit=2)
        # The envelope adds ok uniformly; the legacy payload itself must still
        # expose only items and nothing else.
        self.assertEqual(set(body) - {"ok"}, {"items"})
        self.assertEqual([item["id"] for item in body["items"]],
                         [self.ids["test:q:6"], self.ids["test:q:5"]])

    def test_shared_builder_is_the_only_sql_path(self):
        # Guard against a caller bypassing the shared contract: both surfaces
        # must return the same rows for the same TransactionQuery.
        query = parse_transaction_query(direction="INCOME")
        with core.db_connection() as db:
            direct = execute_transaction_query(db, query)
        self.assertEqual(direct, self.mcp(direction="INCOME"))
        self.assertEqual(direct, self.http(direction="INCOME"))

    def pages(self, arguments, limit):
        collected, pages, cursor = [], [], None
        for _ in range(20):
            call = {**arguments, "limit": limit}
            if cursor is not None:
                call["cursor"] = cursor
            body = self.mcp(**call)
            self.assertEqual(body, self.http(**{key: str(value) for key, value in call.items()}))
            pages.append(body)
            collected.extend(item["id"] for item in body["items"])
            cursor = body["next_cursor"]
            if not cursor:
                return collected, pages
        self.fail("pagination did not terminate")


if __name__ == "__main__":
    unittest.main()
