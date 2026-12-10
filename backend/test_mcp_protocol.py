"""MCP protocol and OAuth scope tests using temporary synthetic databases only."""
import json
import sqlite3
import tempfile
import unittest
import uuid
from datetime import datetime, timedelta
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

import app as core
import mcp_access
import oauth_support as oauth
from test_support import unwrap


class MCPProtocolTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # StreamableHTTP MCP session manager only supports one lifespan per process.
        cls.client_context = TestClient(core.app, base_url="http://127.0.0.1:8767",
                                        follow_redirects=False)
        cls.client = cls.client_context.__enter__()

    @classmethod
    def tearDownClass(cls):
        cls.client_context.__exit__(None, None, None)

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="openmargin-mcp-test-")
        self.original_oauth = oauth.OAUTH_DB
        self.original_db = core.DB
        oauth.OAUTH_DB = Path(self.temp.name) / "oauth.sqlite3"
        core.DB = Path(self.temp.name) / "transactions.sqlite3"
        owner = patch.object(oauth, "owner_credential_version", return_value="test-owner-version")
        owner.start()
        self.addCleanup(owner.stop)
        with oauth.store() as db:
            self.read = oauth.new_tokens(db, "readonly-client", "finance:read", oauth.RESOURCE, "test-owner-version")["access_token"]
            # Deleting and exporting are separate grants; this token is what a
            # trusted assistant gets, while write_only below proves the split.
            # Deleting and exporting are separate grants; this token is what a
            # trusted assistant gets. It deliberately carries no read scope:
            # a write grant must not imply read access.
            self.write = oauth.new_tokens(db, "write-client",
                                          "finance:write finance:delete finance:export",
                                          oauth.RESOURCE, "test-owner-version")["access_token"]
            self.write_only = oauth.new_tokens(db, "writeonly-client", "finance:write",
                                               oauth.RESOURCE, "test-owner-version")["access_token"]
            self.both = oauth.new_tokens(db, "full-client",
                                         "finance:read finance:write finance:delete finance:export",
                                         oauth.RESOURCE, "test-owner-version")["access_token"]
        self.admin_patch = patch.object(core, "ADMIN_TOKEN", "isolated-test-admin-key")
        self.admin_patch.start()

    def tearDown(self):
        self.admin_patch.stop()
        oauth.OAUTH_DB, core.DB = self.original_oauth, self.original_db
        self.temp.cleanup()

    def headers(self, token):
        return {
            "Authorization": "Bearer " + token,
            "Accept": "application/json, text/event-stream",
            "Content-Type": "application/json",
            "MCP-Protocol-Version": "2025-06-18",
        }

    @staticmethod
    def call(tool_name, **arguments):
        return {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
                "params": {"name": tool_name, "arguments": arguments}}

    def post(self, token, payload):
        return self.client.post("/mcp/", headers=self.headers(token), json=payload)

    def test_list_is_stable_and_every_tool_is_scoped(self):
        r = self.post(core.ADMIN_TOKEN, {"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}})
        self.assertEqual(r.status_code, 200, r.text)
        tool_names = {tool["name"] for tool in r.json()["result"]["tools"]}
        self.assertEqual(tool_names, set(mcp_access.TOOL_SCOPES))
        self.assertEqual(len(tool_names), 47)
        self.assertEqual(len(mcp_access.READ_TOOLS), 18)
        self.assertEqual(len(mcp_access.WRITE_TOOLS), 29)

    def test_oauth_catalog_and_bookkeeping_context_match_exact_grants(self):
        from itertools import combinations

        scopes = sorted(set(mcp_access.TOOL_SCOPES.values()))
        catalog_request = {"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}}
        with oauth.store() as db:
            tokens_by_grant = {
                grant: oauth.new_tokens(db, "catalog-client", " ".join(grant), oauth.RESOURCE,
                                         "test-owner-version")["access_token"]
                for size in range(1, len(scopes) + 1)
                for grant in combinations(scopes, size)
            }

        for grant, token in tokens_by_grant.items():
            with self.subTest(grant=grant):
                expected = {name for name, scope in mcp_access.TOOL_SCOPES.items() if scope in grant}
                if "finance:read" in grant:
                    response = self.post(token, self.call("get_bookkeeping_context"))
                    self.assertEqual(response.status_code, 200)
                    context = response.json()["result"]["structuredContent"]["data"]
                    self.assertEqual(context["granted_scopes"], list(grant))
                    self.assertEqual(set(context["tools"]), expected)
                    self.assertEqual(context["capabilities"]["permissions"], {
                        "read_ledger": True,
                        "write_ledger": "finance:write" in grant,
                        "delete_ledger": "finance:delete" in grant,
                        "export_ledger": "finance:export" in grant,
                        "admin_operations": "finance:admin" in grant,
                        "batch_writes": "finance:write" in grant,
                        "refund_linking": "finance:write" in grant,
                    })
                else:
                    self.assertEqual(self.post(token, self.call("get_bookkeeping_context")).status_code, 403)
                listed = self.post(token, catalog_request)
                self.assertEqual(listed.status_code, 200)
                self.assertEqual({entry["name"] for entry in listed.json()["result"]["tools"]}, expected)

    def test_tool_annotations_match_read_write_scopes(self):
        """ChatGPT must not classify pure queries as write actions."""
        from mcp_access import READ_TOOLS, WRITE_TOOLS
        response = self.post(core.ADMIN_TOKEN, {
            "jsonrpc": "2.0", "id": 81, "method": "tools/list", "params": {}
        })
        self.assertEqual(response.status_code, 200, response.text)
        tools = {tool["name"]: tool for tool in response.json()["result"]["tools"]}
        self.assertEqual(set(tools), set(READ_TOOLS) | set(WRITE_TOOLS))
        for name in READ_TOOLS:
            with self.subTest(name=name, mode="read"):
                annotations = tools[name]["annotations"]
                self.assertIs(annotations["readOnlyHint"], True)
                self.assertIs(annotations["destructiveHint"], False)
                self.assertIs(annotations["idempotentHint"], True)
                self.assertIs(annotations["openWorldHint"], False)
        for name in WRITE_TOOLS:
            with self.subTest(name=name, mode="write"):
                annotations = tools[name]["annotations"]
                self.assertIs(annotations["readOnlyHint"], False)
                self.assertIs(annotations["destructiveHint"], True)
                # add_record/exclude_record/set_monthly_budget, the batch
                # tools and the set-based tag writes are explicitly
                # idempotent; permanent deletes are not advertised as
                # retry-safe.
                self.assertIs(annotations["idempotentHint"],
                              name in {"add_record", "exclude_record", "set_monthly_budget",
                                       "create_transactions", "update_transactions",
                                       "tag_record", "tag_transactions",
                                       "set_category_parent", "undo_operation"})
                self.assertIs(annotations["openWorldHint"], False)

    def test_each_tool_documents_its_retry_behavior(self):
        listed = self.post(core.ADMIN_TOKEN, {
            "jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}})
        self.assertEqual(listed.status_code, 200)
        descriptions = {tool["name"]: tool["description"] for tool in listed.json()["result"]["tools"]}
        retries = {name: description.partition("Retry guidance: ")[2]
                   for name, description in descriptions.items()}
        self.assertEqual(set(retries), set(mcp_access.TOOL_SCOPES))
        self.assertTrue(all(retries.values()), "Each tool must publish retry guidance")
        self.assertEqual({name for name, guidance in retries.items() if "request_id" in guidance},
                         {"add_record", "create_transactions", "update_transactions", "tag_transactions"})
        self.assertIn("operation_id", retries["undo_operation"])
        self.assertIn("same file", retries["execute_import"])
        self.assertIn("check the subscription list", retries["add_subscription"].lower())
        self.assertIn("check WebDAV", retries["webdav_upload_backup"])
        self.assertIn("current ledger", retries["restore_backup"])

    def test_edit_subscription_is_write_scoped(self):
        from datetime import datetime
        from zoneinfo import ZoneInfo
        tz=ZoneInfo("Asia/Shanghai")
        def ms(day):
            return int(datetime.strptime(day,"%Y-%m-%d").replace(tzinfo=tz).timestamp()*1000)
        before={"id":8,"name":"sample","amount_cents":1000,"currency":"CNY",
                "cadence":"monthly","start_ms":ms("2026-10-22"),"next_due_ms":ms("2026-11-20")}
        after={**before,"start_ms":ms("2026-10-20")}
        payload=self.call("edit_subscription",subscription_id=8,start_date="2026-10-20")
        self.assertEqual(self.post(self.read,payload).status_code,403)
        with patch("wallos_api.get_all",side_effect=[[before],[after]]), \
             patch("wallos_api.edit",return_value=8) as updater:
            response=self.post(self.write,payload)
        self.assertEqual(response.status_code,200,response.text)
        self.assertTrue(unwrap(json.loads(response.json()["result"]["content"][0]["text"]))["verified"])
        updater.assert_called_once_with(8,start_date="2026-10-20")

    def test_no_anonymous_or_expired_access(self):
        payload = self.call("list_recent_transactions", limit=1)
        r = self.client.post("/mcp/", json=payload, headers={
            "Accept": "application/json, text/event-stream",
        })
        self.assertEqual(r.status_code, 401)
        self.assertIn("WWW-Authenticate", r.headers)
        self.assertEqual(self.post("wrong-token", payload).status_code, 401)
        self.assertEqual(self.client.get("/mcp/").status_code, 401)

    def test_large_mcp_request_body_reaches_the_tool(self):
        """A 64 MiB archive is ~85 MiB as base64 inside the JSON-RPC body."""
        self.assertGreaterEqual(core.MCP_MAX_BODY_BYTES,
                                (64 * 1024 * 1024 * 4) // 3 + 1024)
        payload = self.call("preview_import", filename="bill.csv",
                            content_base64="A" * (5 * 1024 * 1024))
        response = self.post(self.read, payload)
        self.assertEqual(response.status_code, 200, response.text)
        body = unwrap(json.loads(response.json()["result"]["content"][0]["text"]))
        self.assertIn("larger than the allowed size", body["error"])

    def test_only_explicit_read_scope_can_query_and_only_write_scope_can_mutate(self):
        read = self.call("list_recent_transactions", limit=2)
        write = self.call("register_merchant_rule", needle="safe", category="FOOD")
        # Check access gate before any database read or write.
        self.assertEqual(self.post(self.read, write).status_code, 403)
        self.assertEqual(self.post(self.write, read).status_code, 403)
        self.assertEqual(self.post(self.read, read).status_code, 200)
        self.assertEqual(self.post(self.both, read).status_code, 200)

    def test_unregistered_and_malformed_tool_calls_fail_closed(self):
        cases = [
            [self.call("register_merchant_rule", needle="evil", category="FOOD")],
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
             "params": {"name": "write_future_tool", "arguments": {}}},
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": []},
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": None},
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {}},
            {"jsonrpc": "2.0", "id": 1, "params": {}},
        ]
        for case in cases:
            with self.subTest(case=case):
                r = self.post(self.read, case)
                self.assertEqual(r.status_code, 400, r.text)
        r = self.client.post("/mcp/", content="bad json", headers=self.headers(self.read))
        self.assertEqual(r.status_code, 400)

    def test_synthetic_real_tool_call_and_no_real_finance_data(self):
        # This creates only a temporary SQLite file under the test directory.
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""", (
                    "test:mcp:expense1", 1791756000000, 2345,
                    "CNY", "EXPENSE", "MANUAL", "FOOD", "synthetic shop", "confirmed"))
        response = self.post(self.read, self.call("list_recent_transactions", limit=1))
        self.assertEqual(response.status_code, 200, response.text)
        text = json.dumps(response.json(), ensure_ascii=False)
        self.assertIn("synthetic shop", text)
        summary = self.post(self.read, self.call("spending_summary",
            start_ms=1791750000000, end_ms=1791760000000))
        self.assertEqual(summary.status_code, 200, summary.text)
        self.assertIn("2345", json.dumps(summary.json()))

    def test_list_transactions_filters_match_http(self):
        """AC-20261206-2: the MCP tool and the HTTP route are one query."""
        with core.db_connection() as db:
            rows = [
                ("test:parity:1", 1791756000000, 2500, "FOOD", "Synthetic Cafe", "EXPENSE"),
                ("test:parity:2", 1791757000000, 900, "FOOD", "Synthetic Cafe", "EXPENSE"),
                ("test:parity:3", 1791758000000, 2500, "TRANSPORT", "Synthetic Metro", "EXPENSE"),
                ("test:parity:4", 1791759000000, 2500, "FOOD", "Synthetic Cafe", "INCOME"),
                ("test:parity:5", 1791760000000, 3000, "FOOD", "Synthetic Bakery", "EXPENSE"),
            ]
            for event_id, stamp, amount, category, merchant, direction in rows:
                db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, stamp, amount, "CNY", direction, "MANUAL",
                     category, merchant, "confirmed"))
        arguments = {"category": "FOOD", "direction": "EXPENSE",
                     "amount_min": 2000, "merchant": "synthetic"}
        response = self.post(self.read, self.call("list_transactions", **arguments))
        self.assertEqual(response.status_code, 200, response.text)
        result = response.json()["result"]
        self.assertFalse(result.get("isError"), response.text)
        mcp_body = unwrap(json.loads(result["content"][0]["text"]))
        http_response = self.client.get("/api/v1/transactions", params=arguments,
                                        headers={"X-Admin-Token": core.ADMIN_TOKEN})
        self.assertEqual(http_response.status_code, 200, http_response.text)
        # The envelope adds ok; the business payload must match HTTP exactly.
        self.assertEqual({k: v for k, v in mcp_body.items() if k != "ok"},
                         http_response.json())
        self.assertEqual([item["id"] for item in mcp_body["items"]],
                         [5, 1])

    def test_every_read_tool_executes_with_a_read_grant(self):
        # Wallos data stays mocked; SQL readers operate on the temp ledger.
        calls = [
            self.call("get_bookkeeping_context"),
            self.call("list_transactions", limit=1),
            self.call("list_recent_transactions", limit=1),
            self.call("spending_summary", start_ms=1791750000000, end_ms=1791760000000),
            self.call("tag_summary", start_ms=1791750000000, end_ms=1791760000000),
            self.call("get_subscription_list"),
            self.call("get_recurring_expense_candidates"),
            self.call("personal_finance_long_term_trends", months=2),
            self.call("finance_reconciliation_queue"),
            self.call("finance_duplicate_review", limit=1),
            self.call("get_monthly_budget", month="2026-11"),
            self.call("list_merchant_rules"),
            self.call("list_tags"),
        ]
        with patch("wallos_api.get_all", return_value=[]):
            for call in calls:
                with self.subTest(tool=call["params"]["name"]):
                    response = self.post(self.read, call)
                    self.assertEqual(response.status_code, 200, response.text)
                    self.assertFalse(response.json().get("result", {}).get("isError"),
                                     response.text)

    def test_bookkeeping_context_reports_categories_scope_and_month(self):
        """AC-20261206-4: one read returns categories, currencies, scope and totals."""
        import wallos_ledger
        now = datetime.now(wallos_ledger.LOCAL)
        in_month = int(datetime(now.year, now.month, 3, 12, tzinfo=wallos_ledger.LOCAL).timestamp() * 1000)
        previous_month = int((datetime(now.year, now.month, 1, tzinfo=wallos_ledger.LOCAL)
                              - timedelta(days=2)).timestamp() * 1000)
        with core.db_connection() as db:
            # The v1.49.4 migration now owns this table; keep the fixture
            # compatible with a database where ledger_catalog already seeded it.
            db.execute("""CREATE TABLE IF NOT EXISTS categories(id TEXT PRIMARY KEY,name TEXT,parent_id TEXT,
                is_builtin INTEGER,is_hidden INTEGER,icon_key TEXT,color_argb TEXT,
                updated_at_ms INTEGER,deleted_at_ms INTEGER)""")
            db.execute("""INSERT OR REPLACE INTO categories
                (id,name,parent_id,is_builtin,is_hidden,icon_key,color_argb,
                 updated_at_ms,deleted_at_ms)
                VALUES('FOOD','餐饮',NULL,1,0,NULL,NULL,0,NULL)""")
            db.execute("""INSERT OR REPLACE INTO categories
                (id,name,parent_id,is_builtin,is_hidden,icon_key,color_argb,
                 updated_at_ms,deleted_at_ms)
                VALUES('CUSTOM_PET','宠物',NULL,0,1,NULL,NULL,0,NULL)""")
            rows = [
                ("test:ctx:expense", in_month, 1200, "EXPENSE", "FOOD", "confirmed"),
                ("test:ctx:income", in_month, 5000, "INCOME", "SALARY", "confirmed"),
                ("test:ctx:excluded", in_month, 9999, "EXPENSE", "FOOD", "excluded"),
                ("test:ctx:previous", previous_month, 7777, "EXPENSE", "FOOD", "confirmed"),
            ]
            for event_id, stamp, amount, direction, category, status in rows:
                db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, stamp, amount, "CNY", direction, "MANUAL",
                     category, "synthetic context", status))

        def context(token, **arguments):
            response = self.post(token, self.call("get_bookkeeping_context", **arguments))
            self.assertEqual(response.status_code, 200, response.text)
            result = response.json()["result"]
            self.assertFalse(result.get("isError"), response.text)
            return unwrap(json.loads(result["content"][0]["text"]))

        body = context(self.read)
        self.assertEqual(body["scope"], "finance:read")
        self.assertEqual(body["granted_scopes"], ["finance:read"])
        self.assertEqual(body["tools"],
                         sorted(name for name in mcp_access.READ_TOOLS
                                if name not in mcp_access.EXPORT_TOOLS))
        self.assertEqual(body["month"], now.strftime("%Y-%m"))
        categories = {item["id"]: item for item in body["categories"]}
        self.assertTrue(categories["FOOD"]["builtin"])
        self.assertFalse(categories["FOOD"]["hidden"])
        # AC-20261206-6: a hidden category is not offered for new bookkeeping.
        self.assertNotIn("CUSTOM_PET", categories)
        hidden_categories = {item["id"]: item for item in
                             context(self.read, include_hidden=True)["categories"]}
        self.assertTrue(hidden_categories["CUSTOM_PET"]["hidden"])
        self.assertIn("CNY", body["currencies"])
        totals = {(item["currency"], item["direction"]): item
                  for item in body["month_summary"]["by_currency"]}
        self.assertEqual(totals[("CNY", "EXPENSE")]["total_cents"], 1200)
        self.assertEqual(totals[("CNY", "EXPENSE")]["count"], 1)
        self.assertEqual(totals[("CNY", "INCOME")]["total_cents"], 5000)

        admin = context("isolated-test-admin-key")
        self.assertEqual(admin["scope"], "admin")
        self.assertEqual(set(admin["tools"]), set(mcp_access.TOOL_SCOPES))

    def category_context(self, **arguments):
        response = self.post(self.read, self.call("get_bookkeeping_context", **arguments))
        self.assertEqual(response.status_code, 200, response.text)
        result = response.json()["result"]
        self.assertFalse(result.get("isError"), response.text)
        return unwrap(json.loads(result["content"][0]["text"]))

    def test_category_crud_hierarchy_hide_restore_and_delete(self):
        """AC-20261206-6: create/rename/delete/hide/restore through MCP."""
        denied = self.post(self.read, self.call("create_category", name="饮品"))
        self.assertEqual(denied.status_code, 403)
        parent = self.result(self.post(self.write, self.call("create_category", name="饮品")))
        self.assertTrue(parent["created"])
        self.assertFalse(parent["category"]["builtin"])
        child = self.result(self.post(self.write, self.call(
            "create_category", name="咖啡", parent_id="饮品")))
        self.assertEqual(child["category"]["parent_id"], "饮品")
        grandchild = self.result(self.post(self.write, self.call(
            "create_category", name="拿铁", parent_id="咖啡")))
        self.assertIn("two levels", grandchild["error"])
        duplicate = self.result(self.post(self.write, self.call(
            "create_category", name="咖啡")))
        self.assertIn("already exists", duplicate["error"])
        reserved = self.result(self.post(self.write, self.call(
            "create_category", name="FOOD")))
        self.assertIn("reserved", reserved["error"])

        available = {item["id"]: item for item in self.category_context()["categories"]}
        self.assertEqual(available["咖啡"]["parent_id"], "饮品")
        self.assertFalse(available["饮品"]["builtin"])

        renamed = self.result(self.post(self.write, self.call(
            "rename_category", category="咖啡", new_name="咖啡饮品")))
        self.assertTrue(renamed["renamed"])
        self.assertEqual(renamed["category"]["id"], "咖啡")
        self.assertEqual(renamed["category"]["name"], "咖啡饮品")
        available = {item["id"]: item for item in self.category_context()["categories"]}
        self.assertEqual(available["咖啡"]["name"], "咖啡饮品")
        builtin_rename = self.result(self.post(self.write, self.call(
            "rename_category", category="FOOD", new_name="Food")))
        self.assertIn("built-in", builtin_rename["error"])

        hidden = self.result(self.post(self.write, self.call(
            "hide_category", category="ENTERTAINMENT")))
        self.assertTrue(hidden["hidden"])
        available = {item["id"] for item in self.category_context()["categories"]}
        self.assertNotIn("ENTERTAINMENT", available)
        hidden_ids = {item["id"] for item in
                      self.category_context(include_hidden=True)["categories"]}
        self.assertIn("ENTERTAINMENT", hidden_ids)
        locked = self.result(self.post(self.write, self.call(
            "hide_category", category="OTHER")))
        self.assertIn("reserved", locked["error"])
        restored = self.result(self.post(self.write, self.call(
            "restore_category", category="ENTERTAINMENT")))
        self.assertTrue(restored["restored"])
        available = {item["id"] for item in self.category_context()["categories"]}
        self.assertIn("ENTERTAINMENT", available)

        blocked = self.result(self.post(self.write, self.call(
            "delete_category", category="饮品", reassign_to="OTHER", confirm=True)))
        self.assertIn("child", blocked["error"])
        with core.db_connection() as db:
            tx_id = db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                ("test:mcp:category-delete", 1791756000000, 1000, "CNY",
                 "EXPENSE", "MANUAL", "咖啡", "synthetic coffee", "confirmed")
            ).lastrowid
            db.execute("""INSERT INTO transaction_splits
                (transaction_id,category,amount_cents) VALUES(?,?,?)""",
                (tx_id, "咖啡", 400))
            db.execute("INSERT INTO merchant_rules(needle,category) VALUES(?,?)",
                       ("synthetic coffee", "咖啡"))
        unconfirmed = self.result(self.post(self.write, self.call(
            "delete_category", category="咖啡")))
        self.assertIn("confirm=true", unconfirmed["error"])
        deleted = self.result(self.post(self.write, self.call(
            "delete_category", category="咖啡", reassign_to="OTHER", confirm=True)))
        self.assertTrue(deleted["deleted"])
        self.assertEqual(deleted["reassigned_to"], "OTHER")
        self.assertEqual(deleted["reassigned_transactions"], 1)
        self.assertEqual(deleted["reassigned_splits"], 1)
        self.assertEqual(deleted["reassigned_merchant_rules"], 1)
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                "SELECT category FROM transactions WHERE id=?", (tx_id,)).fetchone()[0],
                "OTHER")
            self.assertIsNotNone(db.execute(
                "SELECT deleted_at_ms FROM categories WHERE id='咖啡'").fetchone()[0])
        self.assertNotIn("咖啡", {item["id"] for item in
                                  self.category_context()["categories"]})
        builtin_delete = self.result(self.post(self.write, self.call(
            "delete_category", category="FOOD", confirm=True)))
        self.assertIn("built-in", builtin_delete["error"])

    def test_set_category_parent_moves_promotes_and_rejects_invalid_hierarchy(self):
        """AC-20261206-C4-04: re-parent/promote under the two-level rules."""
        denied = self.post(self.read, self.call(
            "set_category_parent", category="饮品", parent_id="FOOD"))
        self.assertEqual(denied.status_code, 403)
        self.result(self.post(self.write, self.call("create_category", name="饮品")))
        self.result(self.post(self.write, self.call("create_category", name="咖啡")))
        self.result(self.post(self.write, self.call("create_category", name="奶茶")))

        moved = self.result(self.post(self.write, self.call(
            "set_category_parent", category="咖啡", parent_id="饮品")))
        self.assertEqual({k: v for k, v in moved.items() if k != "ok"},
                         {"category": "咖啡", "parent_id": "饮品", "updated": True})
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                "SELECT parent_id FROM categories WHERE id='咖啡'").fetchone()[0],
                "饮品")
        # Repeating the same parent is a no-op, not an error.
        same = self.result(self.post(self.write, self.call(
            "set_category_parent", category="咖啡", parent_id="饮品")))
        self.assertEqual({k: v for k, v in same.items() if k != "ok"},
                         {"category": "咖啡", "parent_id": "饮品", "updated": False})
        # None promotes a child back to level one; repeating that is also a no-op.
        promoted = self.result(self.post(self.write, self.call(
            "set_category_parent", category="咖啡", parent_id=None)))
        self.assertEqual({k: v for k, v in promoted.items() if k != "ok"},
                         {"category": "咖啡", "parent_id": None, "updated": True})
        repeated = self.result(self.post(self.write, self.call(
            "set_category_parent", category="咖啡", parent_id=None)))
        self.assertEqual({k: v for k, v in repeated.items() if k != "ok"},
                         {"category": "咖啡", "parent_id": None, "updated": False})
        self.result(self.post(self.write, self.call(
            "set_category_parent", category="咖啡", parent_id="饮品")))

        # Three levels: the parent itself must be top-level.
        third = self.result(self.post(self.write, self.call(
            "set_category_parent", category="饮品", parent_id="咖啡")))
        self.assertIn("two levels", third["error"])
        # A parent with active children cannot become a child.
        has_children = self.result(self.post(self.write, self.call(
            "set_category_parent", category="饮品", parent_id="FOOD")))
        self.assertIn("children", has_children["error"])
        # No self-parenting through either a key or a display name.
        self.assertIn("own parent", self.result(self.post(self.write, self.call(
            "set_category_parent", category="饮品", parent_id="饮品")))["error"])
        # Built-ins must stay top-level.
        builtin = self.result(self.post(self.write, self.call(
            "set_category_parent", category="FOOD", parent_id="饮品")))
        self.assertIn("built-in", builtin["error"])
        # Unknown targets are rejected instead of being auto-created.
        unknown_parent = self.result(self.post(self.write, self.call(
            "set_category_parent", category="奶茶", parent_id="不存在")))
        self.assertIn("parent category not found", unknown_parent["error"])
        unknown_category = self.result(self.post(self.write, self.call(
            "set_category_parent", category="不存在", parent_id="饮品")))
        self.assertIn("category not found", unknown_category["error"])
        # Hidden categories cannot act as parents.
        self.result(self.post(self.write, self.call(
            "create_category", name="临时父")))
        self.result(self.post(self.write, self.call(
            "hide_category", category="临时父")))
        hidden = self.result(self.post(self.write, self.call(
            "set_category_parent", category="奶茶", parent_id="临时父")))
        self.assertIn("hidden", hidden["error"])
        self.result(self.post(self.write, self.call(
            "restore_category", category="临时父")))
        # Display names resolve to stable keys on both sides.
        self.result(self.post(self.write, self.call(
            "rename_category", category="饮品", new_name="饮品酒水")))
        by_name = self.result(self.post(self.write, self.call(
            "set_category_parent", category="奶茶", parent_id="饮品酒水")))
        self.assertEqual({k: v for k, v in by_name.items() if k != "ok"},
                         {"category": "奶茶", "parent_id": "饮品",
                                   "updated": True})

    def test_merchant_rules_list_update_delete(self):
        """AC-20261206-7: add -> list -> update -> delete -> list."""
        self.assertEqual(self.post(self.read, self.call(
            "register_merchant_rule", needle="Synthetic Roastery",
            category="FOOD")).status_code, 403)
        self.result(self.post(self.write, self.call(
            "register_merchant_rule", needle="Synthetic Roastery", category="FOOD")))
        self.assertEqual(self.post(self.write, self.call(
            "list_merchant_rules")).status_code, 403)
        listed = self.result(self.post(self.read, self.call("list_merchant_rules")))
        self.assertEqual(len(listed["items"]), 1)
        rule = listed["items"][0]
        self.assertEqual((rule["needle"], rule["category"]),
                         ("Synthetic Roastery", "FOOD"))
        rule_id = rule["id"]
        updated = self.result(self.post(self.write, self.call(
            "update_merchant_rule", rule_id=rule_id,
            needle="Synthetic Roastery Two", category="SHOPPING")))
        self.assertTrue(updated["updated"])
        self.assertEqual(updated["rule"]["needle"], "Synthetic Roastery Two")
        self.assertEqual(updated["rule"]["category"], "SHOPPING")
        invalid = self.result(self.post(self.write, self.call(
            "update_merchant_rule", rule_id=rule_id, category="CUSTOM_NOPE")))
        self.assertIn("Unknown category", invalid["error"])
        deleted = self.result(self.post(self.write, self.call(
            "delete_merchant_rule", rule_id=rule_id)))
        self.assertTrue(deleted["deleted"])
        self.assertEqual(deleted["rule"]["id"], rule_id)
        self.assertEqual(self.result(self.post(self.read, self.call(
            "list_merchant_rules")))["items"], [])
        missing = self.result(self.post(self.write, self.call(
            "delete_merchant_rule", rule_id=rule_id)))
        self.assertIn("not found", missing["error"].lower())

    def test_custom_categories_are_writable_through_manual_and_batch_tools(self):
        """Manual and batch writes accept categories already in the ledger."""
        self.result(self.post(self.write, self.call("create_category", name="饮品")))
        self.result(self.post(self.write, self.call(
            "create_category", name="咖啡", parent_id="饮品")))
        self.result(self.post(self.write, self.call(
            "rename_category", category="咖啡", new_name="咖啡饮品")))

        # The display name and a parent category are both accepted, and the
        # stored value is always the stable key.
        custom = self.result(self.post(self.write, self.call(
            "add_record", request_id=str(uuid.uuid4()),
            timestamp_ms=1791756000000, amount_cents=1800,
            category="咖啡饮品", merchant="synthetic custom cafe")))
        self.assertTrue(custom["created"])
        parent = self.result(self.post(self.write, self.call(
            "add_record", request_id=str(uuid.uuid4()),
            timestamp_ms=1791756000000, amount_cents=500,
            category="饮品", merchant="synthetic parent")))
        self.assertTrue(parent["created"])
        with core.db_connection() as db:
            stored = {row["merchant"]: row["category"] for row in db.execute(
                "SELECT merchant,category FROM transactions")}
        self.assertEqual(stored["synthetic custom cafe"], "咖啡")
        self.assertEqual(stored["synthetic parent"], "饮品")

        edited = self.result(self.post(self.write, self.call(
            "edit_record", tx_id=parent["id"], category="咖啡饮品")))
        self.assertTrue(edited["ok"])
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                "SELECT category FROM transactions WHERE id=?",
                (parent["id"],)).fetchone()[0], "咖啡")

        created = self.result(self.post(self.write, self.call(
            "create_transactions", request_id="custom-category-batch",
            items=[{"timestamp_ms": 1791756000000, "amount_cents": 900,
                    "category": "咖啡", "merchant": "batch custom"},
                   {"timestamp_ms": 1791756000000, "amount_cents": 700,
                    "category": "饮品", "merchant": "batch parent"}])))
        self.assertTrue(created["applied"])
        self.assertEqual(created["written"], 2)
        updated = self.result(self.post(self.write, self.call(
            "update_transactions", request_id="custom-category-update",
            items=[{"id": created["items"][1]["id"], "category": "咖啡饮品"}])))
        self.assertTrue(updated["applied"])
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                "SELECT category FROM transactions WHERE id=?",
                (created["items"][1]["id"],)).fetchone()[0], "咖啡")
            before_rejects = db.execute(
                "SELECT COUNT(*) FROM transactions").fetchone()[0]

        # An unknown name is still rejected: category writes never invent a
        # definition, and a batch with one bad item writes nothing.
        rejected = self.result(self.post(self.write, self.call(
            "add_record", request_id=str(uuid.uuid4()),
            timestamp_ms=1791756000000, amount_cents=100,
            category="NO_SUCH_CATEGORY")))
        self.assertIn("unknown category", rejected["error"])
        rejected_batch = self.result(self.post(self.write, self.call(
            "create_transactions", request_id="custom-category-bad-batch",
            items=[{"timestamp_ms": 1791756000000, "amount_cents": 100,
                    "category": "咖啡"},
                   {"timestamp_ms": 1791756000000, "amount_cents": 100,
                    "category": "NO_SUCH_CATEGORY"}])))
        self.assertFalse(rejected_batch["applied"])
        bad_item = {item["index"]: item for item in rejected_batch["items"]}[1]
        self.assertIn("unknown category", bad_item["error"])
        # A rejected edit is a business failure, not a transport failure: it
        # must arrive as a normal envelope so the agent can read the code and
        # retry, instead of looking like the tool itself crashed.
        rejected_edit = self.result(self.post(self.write, self.call(
            "edit_record", tx_id=parent["id"], category="NO_SUCH_CATEGORY")))
        self.assertFalse(rejected_edit["ok"])
        self.assertIn("unknown category", rejected_edit["error"])
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM transactions").fetchone()[0],
                before_rejects)
        listed = self.result(self.post(self.read, self.call(
            "list_transactions", category="咖啡")))
        self.assertEqual(len(listed["items"]), 4)

    def test_add_record_replay_survives_category_rename_and_delete(self):
        """A same-request replay outranks category resolution."""
        self.result(self.post(self.write, self.call("create_category", name="咖啡")))
        self.result(self.post(self.write, self.call(
            "rename_category", category="咖啡", new_name="咖啡饮品")))
        request_id = str(uuid.uuid4())
        payload = dict(request_id=request_id, timestamp_ms=1791756000000,
                       amount_cents=1200, category="咖啡饮品",
                       merchant="replay cafe")
        first = self.result(self.post(self.write, self.call("add_record", **payload)))
        self.assertTrue(first["created"])
        self.assertEqual(first["category"], "咖啡")

        # The display name used by the first call no longer exists; the retry
        # must return the stored row instead of failing category validation.
        self.result(self.post(self.write, self.call(
            "rename_category", category="咖啡", new_name="咖啡特饮")))
        replay = self.result(self.post(self.write, self.call("add_record", **payload)))
        self.assertFalse(replay["created"])
        self.assertTrue(replay["idempotent_replay"])
        self.assertEqual((replay["id"], replay["category"]), (first["id"], "咖啡"))

        # Deleting the category migrates the row to OTHER; the replay still
        # wins and reports the category the row now stores.
        self.result(self.post(self.write, self.call(
            "delete_category", category="咖啡", reassign_to="OTHER", confirm=True)))
        after_delete = self.result(self.post(
            self.write, self.call("add_record", **payload)))
        self.assertFalse(after_delete["created"])
        self.assertTrue(after_delete["idempotent_replay"])
        self.assertEqual((after_delete["id"], after_delete["category"]),
                         (first["id"], "OTHER"))

    def test_all_write_tools_require_scope_and_work_on_synthetic_data(self):
        with core.db_connection() as db:
            expense = db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""", (
                    "test:mcp:expense", 1791756000000, 2345, "CNY", "EXPENSE",
                    "MANUAL", "OTHER", "synthetic expense", "confirmed")).lastrowid
            refund = db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""", (
                    "test:mcp:refund", 1791757000000, 345, "CNY", "INCOME",
                    "MANUAL", "OTHER", "synthetic refund", "unverified")).lastrowid
        operations = [
            self.call("edit_record", tx_id=expense, merchant="edited synthetic expense"),
            self.call("create_transactions", request_id="protocol-batch-create",
                      items=[{"timestamp_ms": 1791759000000, "amount_cents": 700,
                              "category": "OTHER", "merchant": "synthetic batch"}]),
            self.call("update_transactions", request_id="protocol-batch-update",
                      items=[{"id": refund, "merchant": "batch edited refund"}]),
            self.call("register_merchant_rule", needle="synthetic merchant", category="FOOD"),
            self.call("link_refund", original_tx_id=expense, refund_tx_id=refund, amount_cents=345),
            self.call("add_subscription", name="test only", amount_cents=300,
                      currency="CNY", cadence="monthly", next_due_ms=1795000000000),

        ]
        with patch("wallos_api.get_all", return_value=[]), patch("wallos_api.add", return_value=7):
            for operation in operations:
                with self.subTest(tool=operation["params"]["name"]):
                    self.assertEqual(self.post(self.read, operation).status_code, 403)
                    response = self.post(self.both, operation)
                    self.assertEqual(response.status_code, 200, response.text)
                    self.assertFalse(response.json().get("result", {}).get("isError"),
                                     response.text)
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT merchant FROM transactions WHERE id=?", (expense,)).fetchone()[0],
                "edited synthetic expense",
            )
            self.assertEqual(db.execute("SELECT count(*) FROM merchant_rules").fetchone()[0], 1)
            self.assertEqual(db.execute("SELECT count(*) FROM refund_links").fetchone()[0], 1)

    def test_read_only_scope_is_denied_for_every_write_tool_with_zero_side_effects(self):
        """AC-20261206-12: finance:read cannot reach any write tool."""
        ts = 1791756000000
        # Prepare real targets with the write token first: this proves the same
        # endpoint accepts these operations when finance:write is present, so a
        # 403 below is the scope gate and not an invalid payload.
        self.result(self.post(self.write, self.call("create_category", name="矩阵分类")))
        self.result(self.post(self.write, self.call("create_category", name="矩阵删除")))
        self.result(self.post(self.write, self.call("create_category", name="矩阵隐藏")))
        self.result(self.post(self.write, self.call(
            "register_merchant_rule", needle="matrix merchant", category="FOOD")))
        rule_id = self.result(self.post(
            self.read, self.call("list_merchant_rules")))["items"][0]["id"]
        with core.db_connection() as db:
            expense = db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                ("test:scope:expense", ts, 1000, "CNY", "EXPENSE", "MANUAL",
                 "OTHER", "scope expense", "confirmed")).lastrowid
            refund = db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                ("test:scope:refund", ts + 1000, 500, "CNY", "INCOME", "MANUAL",
                 "OTHER", "scope refund", "unverified")).lastrowid

        bill = (b"timestamp_ms,amount_cents,currency,direction,merchant,source\n"
                + f"{ts + 2000},700,CNY,EXPENSE,Scope Shop,WECHAT\n".encode())
        # A valid archive makes restore_backup a real restore attempt, not a
        # malformed payload that would be rejected later anyway.
        exported = self.result(self.post(self.both, self.call("export_backup")))

        calls = {
            "create_transactions": {"request_id": str(uuid.uuid4()), "items": [{
                "timestamp_ms": ts + 3000, "amount_cents": 700, "direction": "EXPENSE",
                "currency": "CNY", "category": "OTHER", "merchant": "scope batch"}]},
            "update_transactions": {"request_id": str(uuid.uuid4()), "items": [
                {"id": expense, "amount_cents": 1200}]},
            "add_record": {"request_id": str(uuid.uuid4()), "timestamp_ms": ts + 4000,
                           "amount_cents": 800, "direction": "EXPENSE",
                           "currency": "CNY", "category": "OTHER",
                           "merchant": "scope add"},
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
                                 "next_due_ms": ts + 86400000},
            "edit_subscription": {"subscription_id": 1, "amount_cents": 400},
            "delete_subscription": {"subscription_id": 1, "confirm": True},
            "set_monthly_budget": {"month": "2026-12", "amount_cents": 50000},
            "create_category": {"name": "矩阵越权"},
            "rename_category": {"category": "矩阵分类", "new_name": "矩阵改名"},
            "delete_category": {"category": "矩阵删除", "reassign_to": "OTHER",
                                "confirm": True},
            "hide_category": {"category": "矩阵隐藏"},
            "restore_category": {"category": "矩阵隐藏"},
            "set_category_parent": {"category": "矩阵分类", "parent_id": None},
            "create_tag": {"name": "矩阵标签"},
            "rename_tag": {"tag": "矩阵标签", "new_name": "矩阵标签改"},
            "delete_tag": {"tag": "矩阵标签", "confirm": True},
            "tag_record": {"tx_id": expense, "add_tags": ["矩阵"]},
            "tag_transactions": {"request_id": str(uuid.uuid4()),
                                 "items": [{"id": expense, "add_tags": ["矩阵"]}]},
            "execute_import": {"content_base64": __import__("base64").b64encode(bill).decode(),
                               "filename": "scope.csv"},
            "undo_operation": {"operation_id": "imp_scope_matrix"},
            "restore_backup": {"archive_base64": exported["archive_base64"],
                               "confirm": True, "archive_sha256": exported["sha256"]},
            "webdav_upload_backup": {},
        }
        self.assertEqual(set(calls), set(mcp_access.WRITE_TOOLS))

        tables = ("transactions", "categories", "merchant_rules", "refund_links",
                  "expense_budgets", "import_operations", "import_operation_records",
                  "transaction_splits", "sync_journal", "mcp_audit",
                  "tags", "transaction_tags", "mcp_batch_operations")

        def table_counts():
            with core.db_connection() as db:
                return {name: db.execute(f"SELECT COUNT(*) FROM {name}").fetchone()[0]
                        for name in tables}

        before = table_counts()
        with core.db_connection() as db:
            audit_baseline = db.execute(
                "SELECT COALESCE(MAX(rowid), 0) FROM mcp_audit").fetchone()[0]
        for name, arguments in calls.items():
            with self.subTest(tool=name):
                response = self.post(self.read, self.call(name, **arguments))
                self.assertEqual(response.status_code, 403, name)
                # Each tool names the exact grant it needs, so an agent can tell
                # "ask for delete" apart from "ask for write".
                self.assertEqual(response.json(),
                                 {"detail": f"{mcp_access.TOOL_SCOPES[name]} scope required"})
        self.assertEqual(table_counts(), before)

        with core.db_connection() as db:
            placeholders = ",".join("?" * len(calls))
            audited = db.execute(
                f"SELECT COUNT(*) FROM mcp_audit WHERE rowid > ? AND tool IN ({placeholders})",
                (audit_baseline, *calls)).fetchone()[0]
        self.assertEqual(audited, 0, "denied calls must not write audit rows")

        # The same read token still reaches read tools, including the dry-run
        # import that must stay available to finance:read.
        allowed = [
            self.call("get_bookkeeping_context"),
            self.call("list_transactions", limit=1),
            self.call("list_merchant_rules"),
            self.call("preview_import",
                      content_base64=__import__("base64").b64encode(bill).decode(),
                      filename="scope.csv"),
            self.call("export_transactions_csv"),
        ]
        for call in allowed:
            with self.subTest(allowed=call["params"]["name"]):
                response = self.post(self.read, call)
                self.assertEqual(response.status_code, 200, response.text)
                self.assertFalse(response.json()["result"].get("isError"), response.text)
        preview = self.result(self.post(self.read, allowed[-2]))
        self.assertTrue(preview["dry_run"])
        self.assertEqual(preview["valid"], 1)

        listed = self.post(self.read, {
            "jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}})
        tools = {tool["name"]: tool for tool in listed.json()["result"]["tools"]}
        self.assertEqual(set(tools), mcp_access.READ_TOOLS - mcp_access.EXPORT_TOOLS)
        for name in mcp_access.WRITE_TOOLS:
            self.assertNotIn(name, mcp_access.READ_TOOLS)
            self.assertNotIn(name, tools)
            self.assertIn(name, calls)
        for tool in tools.values():
            self.assertIs(tool["annotations"]["readOnlyHint"], True)

    def _business_rows(self):
        """Ledger columns a tag operation must never change."""
        columns = ("id,event_id,timestamp_ms,amount_cents,currency,direction,"
                   "source,category,merchant,review_status,"
                   "event_time_needs_confirmation")
        with core.db_connection() as db:
            return [dict(row) for row in db.execute(
                f"SELECT {columns} FROM transactions ORDER BY id")]

    def _category_totals(self):
        with core.db_connection() as db:
            return [dict(row) for row in db.execute(
                """SELECT currency,direction,category,COUNT(*) AS tx_count,
                          SUM(amount_cents) AS total_cents
                   FROM transactions GROUP BY currency,direction,category
                   ORDER BY currency,direction,category""")]

    def _seed_tag_transactions(self):
        rows = [
            ("test:tag:1", 1791756000000, 1200, "CNY", "EXPENSE", "FOOD"),
            ("test:tag:2", 1791757000000, 800, "CNY", "EXPENSE", "FOOD"),
            ("test:tag:3", 1791758000000, 5000, "CNY", "INCOME", "SALARY"),
            ("test:tag:excluded", 1791759000000, 9999, "CNY", "EXPENSE", "FOOD"),
        ]
        ids = {}
        with core.db_connection() as db:
            for event_id, stamp, amount, currency, direction, category in rows:
                status = "excluded" if event_id.endswith("excluded") else "confirmed"
                ids[event_id] = db.execute(
                    """INSERT INTO transactions
                       (event_id,timestamp_ms,amount_cents,currency,direction,source,
                        category,merchant,review_status)
                       VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, stamp, amount, currency, direction, "MANUAL",
                     category, "synthetic tag merchant", status)).lastrowid
        return ids

    def test_tag_crud_tagging_filtering_and_category_totals(self):
        """AC-14: tag CRUD, attach/detach, filtering and stable category sums."""
        ids = self._seed_tag_transactions()
        before_rows = self._business_rows()
        before_totals = self._category_totals()

        # Scope gate: tag writes need finance:write, reads need finance:read.
        self.assertEqual(self.post(self.read, self.call(
            "create_tag", name="旅行")).status_code, 403)
        self.assertEqual(self.post(self.write, self.call("list_tags")).status_code, 403)
        self.assertEqual(self.post(self.write, self.call(
            "list_transactions", tags=["旅行"])).status_code, 403)

        travel = self.result(self.post(self.write, self.call("create_tag", name="旅行")))
        self.assertTrue(travel["created"])
        self.assertFalse(travel["revived"])
        trip = self.result(self.post(self.write, self.call(
            "create_tag", name="出差", color_argb=0xFF3366CC)))
        self.assertEqual(trip["tag"]["color_argb"], 0xFF3366CC)
        duplicate = self.result(self.post(self.write, self.call(
            "create_tag", name="旅行")))
        self.assertIn("already exists", duplicate["error"])

        # Single-record tagging: both tags, then detach one.
        tagged = self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:1"], add_tags=["旅行", "出差"])))
        self.assertTrue(tagged["ok"])
        self.assertEqual(tagged["tags"], ["出差", "旅行"])
        self.assertEqual(sorted(tagged["added"]), ["出差", "旅行"])
        self.assertEqual(tagged["removed"], [])
        self.assertTrue(tagged["changed"])
        repeat = self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:1"], add_tags=["旅行"])))
        self.assertFalse(repeat["changed"])
        self.assertEqual(repeat["added"], [])
        missing = self.result(self.post(self.write, self.call(
            "tag_record", tx_id=999999, add_tags=["旅行"])))
        self.assertIn("not found", missing["error"])
        same_tag = self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:1"],
            add_tags=["旅行"], remove_tags=["旅行"])))
        self.assertIn("same request", same_tag["error"])
        too_many = self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:1"],
            add_tags=[f"tag-{index}" for index in range(21)])))
        self.assertIn("20", too_many["error"])

        self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:2"], add_tags=["旅行"])))
        self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:3"], add_tags=["出差"])))
        self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:excluded"], add_tags=["出差"])))
        # Detaching is the mirror operation and reports the real delta.
        detached = self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:3"], remove_tags=["出差"])))
        self.assertEqual(detached["tags"], [])
        self.assertEqual(detached["removed"], ["出差"])
        self.assertTrue(detached["changed"])
        self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:3"], add_tags=["出差"])))

        # Multi-tag filter is AND, not OR: only tag:1 carries both.
        both = self.result(self.post(self.read, self.call(
            "list_transactions", tags=["旅行", "出差"])))
        self.assertEqual([item["id"] for item in both["items"]],
                         [ids["test:tag:1"]])
        travel_only = self.result(self.post(self.read, self.call(
            "list_transactions", tags=["旅行"])))
        self.assertEqual([item["id"] for item in travel_only["items"]],
                         [ids["test:tag:2"], ids["test:tag:1"]])
        self.assertEqual(travel_only["items"][0]["tags"], ["旅行"])
        unknown = self.result(self.post(self.read, self.call(
            "list_transactions", tags=["不存在"])))
        self.assertEqual(unknown["items"], [])

        catalog = self.result(self.post(self.read, self.call("list_tags")))
        counts = {item["name"]: item["transaction_count"]
                  for item in catalog["items"]}
        self.assertEqual(counts, {"出差": 3, "旅行": 2})
        self.assertEqual(catalog["count"], 2)

        # Summary is tag-dimension, per currency, with the same exclusions as
        # the ledger totals: the excluded row is absent, and a row is counted
        # once per tag it carries.
        summary = self.result(self.post(self.read, self.call(
            "tag_summary", start_ms=1791750000000, end_ms=1791765000000)))
        groups = {(item["tag"], item["currency"], item["direction"]):
                  (item["count"], item["total_cents"])
                  for item in summary["groups"]}
        self.assertEqual(groups[("旅行", "CNY", "EXPENSE")], (2, 2000))
        self.assertEqual(groups[("出差", "CNY", "EXPENSE")], (1, 1200))
        self.assertEqual(groups[("出差", "CNY", "INCOME")], (1, 5000))
        self.assertEqual(summary["untagged"], [])

        # A rename keeps every link and is visible through the filter.
        renamed = self.result(self.post(self.write, self.call(
            "rename_tag", tag="旅行", new_name="旅行出差")))
        self.assertTrue(renamed["renamed"])
        self.assertEqual(renamed["tag"]["name"], "旅行出差")
        self.assertEqual(renamed["transactions_updated"], 2)
        self.assertEqual(len(self.result(self.post(self.read, self.call(
            "list_transactions", tags=["旅行出差"])))["items"]), 2)
        self.assertEqual(self.result(self.post(self.read, self.call(
            "list_transactions", tags=["旅行"])))["items"], [])
        collision = self.result(self.post(self.write, self.call(
            "rename_tag", tag="旅行出差", new_name="出差")))
        self.assertIn("already exists", collision["error"])

        # Deleting requires confirmation and reports the real impact.
        unconfirmed = self.result(self.post(self.write, self.call(
            "delete_tag", tag="旅行出差")))
        self.assertIn("confirm=true", unconfirmed["error"])
        deleted = self.result(self.post(self.write, self.call(
            "delete_tag", tag="旅行出差", confirm=True)))
        self.assertTrue(deleted["deleted"])
        self.assertEqual(deleted["detached_transactions"], 2)
        self.assertEqual(deleted["links_removed"], 2)
        for tx_id in (ids["test:tag:1"], ids["test:tag:2"]):
            row = self.result(self.post(self.read, self.call(
                "list_transactions", tags=["旅行出差"])))
            self.assertNotIn(tx_id, {item["id"] for item in row["items"]})
        catalog = self.result(self.post(self.read, self.call("list_tags")))
        self.assertEqual([item["name"] for item in catalog["items"]], ["出差"])
        listed = self.result(self.post(self.read, self.call(
            "list_transactions", limit=10)))
        by_id = {item["id"]: item["tags"] for item in listed["items"]}
        self.assertEqual(by_id[ids["test:tag:1"]], ["出差"])
        self.assertEqual(by_id[ids["test:tag:2"]], [])
        revived = self.result(self.post(self.write, self.call(
            "create_tag", name="旅行出差")))
        self.assertTrue(revived["revived"])
        # Revival is a fresh definition: old links are not resurrected.
        self.assertEqual(self.result(self.post(self.read, self.call(
            "list_transactions", tags=["旅行出差"])))["items"], [])

        # The core AC-14 proof: no tag write touched money/category/time.
        self.assertEqual(self._business_rows(), before_rows)
        self.assertEqual(self._category_totals(), before_totals)

    def test_tag_summary_keeps_currencies_separate_and_excludes_review_rows(self):
        rows = [
            ("test:tag:sum-cny", 1791756000000, 1200, "CNY", "EXPENSE", "confirmed"),
            ("test:tag:sum-usd", 1791757000000, 500, "USD", "EXPENSE", "confirmed"),
            ("test:tag:sum-excluded", 1791758000000, 9999, "CNY", "EXPENSE", "excluded"),
            ("test:tag:sum-untagged", 1791759000000, 7000, "CNY", "INCOME", "confirmed"),
        ]
        with core.db_connection() as db:
            for event_id, stamp, amount, currency, direction, status in rows:
                db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, stamp, amount, currency, direction, "MANUAL",
                     "FOOD", "synthetic summary", status))
        self.result(self.post(self.write, self.call("create_tag", name="汇总")))
        tagged_ids = self.result(self.post(self.read, self.call(
            "list_transactions", limit=10)))["items"]
        for item in tagged_ids:
            if item["event_id"] != "test:tag:sum-untagged":
                self.result(self.post(self.write, self.call(
                    "tag_record", tx_id=item["id"], add_tags=["汇总"])))
        summary = self.result(self.post(self.read, self.call(
            "tag_summary", start_ms=1791750000000, end_ms=1791765000000)))
        groups = {(item["currency"], item["direction"]):
                  (item["count"], item["total_cents"])
                  for item in summary["groups"] if item["tag"] == "汇总"}
        # Currencies are never combined; the excluded row is not counted.
        self.assertEqual(groups[("CNY", "EXPENSE")], (1, 1200))
        self.assertEqual(groups[("USD", "EXPENSE")], (1, 500))
        untagged = {(item["currency"], item["direction"]):
                    (item["count"], item["total_cents"])
                    for item in summary["untagged"]}
        self.assertEqual(untagged, {("CNY", "INCOME"): (1, 7000)})

    def test_tag_batch_is_atomic_idempotent_and_replay_safe(self):
        ids = self._seed_tag_transactions()
        before_rows = self._business_rows()
        request_id = "tag-batch-0001"
        payload = self.call(
            "tag_transactions", request_id=request_id,
            items=[{"id": ids["test:tag:1"], "add_tags": ["旅行", "出差"]},
                   {"id": ids["test:tag:2"], "add_tags": ["旅行"]}])
        self.assertEqual(self.post(self.read, payload).status_code, 403)
        applied = self.result(self.post(self.write, payload))
        self.assertTrue(applied["applied"])
        self.assertEqual(applied["written"], 2)
        self.assertEqual(applied["items"][0]["tags"], ["出差", "旅行"])
        replay = self.result(self.post(self.write, payload))
        self.assertTrue(replay["idempotent_replay"])
        self.assertEqual(replay["written"], 2)
        with core.db_connection() as db:
            links = db.execute("SELECT COUNT(*) FROM transaction_tags").fetchone()[0]
        self.assertEqual(links, 3)
        reused = self.result(self.post(self.write, self.call(
            "tag_transactions", request_id=request_id,
            items=[{"id": ids["test:tag:3"], "add_tags": ["出差"]}])))
        self.assertIn("different items", reused["error"])
        self.assertEqual(reused["error_code"], "CONFLICT")

        # One bad item rejects the whole batch: the valid item's tag is not
        # written either.
        failed = self.result(self.post(self.write, self.call(
            "tag_transactions", request_id="tag-batch-bad-01",
            items=[{"id": ids["test:tag:3"], "add_tags": ["出差"]},
                   {"id": 999999, "add_tags": ["出差"]}])))
        self.assertFalse(failed["applied"])
        self.assertFalse(failed["ok"])
        self.assertEqual(failed["error_code"], "INVALID_ARGUMENT")
        self.assertEqual(failed["written"], 0)
        self.assertIn("not found", {item["index"]: item for item in failed["items"]}[1]["error"])
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM transaction_tags WHERE tx_id=?",
                (ids["test:tag:3"],)).fetchone()[0], 0)
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM transaction_tags").fetchone()[0], 3)

        invalid_shape = self.result(self.post(self.write, self.call(
            "tag_transactions", request_id="tag-batch-bad-02",
            items=[{"id": ids["test:tag:3"], "tags": ["出差"]}])))
        self.assertEqual(invalid_shape["error_code"], "INVALID_ARGUMENT")
        self.assertIn("tags", invalid_shape["items"][0]["error"])
        conflicting = self.result(self.post(self.write, self.call(
            "tag_transactions", request_id="tag-batch-bad-03",
            items=[{"id": ids["test:tag:3"], "add_tags": ["出差"],
                    "remove_tags": ["出差"]}])))
        self.assertFalse(conflicting["applied"])

        # Batch detach is also all-or-nothing and reports real deltas.
        removed = self.result(self.post(self.write, self.call(
            "tag_transactions", request_id="tag-batch-0002",
            items=[{"id": ids["test:tag:1"], "remove_tags": ["出差"]}])))
        self.assertTrue(removed["applied"])
        self.assertEqual(removed["items"][0]["removed"], ["出差"])
        self.assertEqual(removed["items"][0]["tags"], ["旅行"])

        # A failure during the write pass (not only validation) must roll back
        # items that already succeeded. Fill tx3 to the 20-tag cap, then send a
        # batch whose first item writes and whose second exceeds the cap.
        self.result(self.post(self.write, self.call(
            "tag_record", tx_id=ids["test:tag:3"],
            add_tags=[f"cap-{index}" for index in range(20)])))
        overflow = self.result(self.post(self.write, self.call(
            "tag_transactions", request_id="tag-batch-overflow-01",
            items=[{"id": ids["test:tag:2"], "add_tags": ["overflow-ok"]},
                   {"id": ids["test:tag:3"], "add_tags": ["cap-extra"]}])))
        self.assertFalse(overflow["applied"])
        self.assertEqual(overflow["error_code"], "INVALID_ARGUMENT")
        self.assertEqual(overflow["written"], 0)
        self.assertIn("20", overflow["items"][1]["error"])
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM transaction_tags WHERE tx_id=?",
                (ids["test:tag:2"],)).fetchone()[0], 1)
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM transaction_tags WHERE tx_id=?",
                (ids["test:tag:3"],)).fetchone()[0], 20)

        # The batch path never touches business columns either.
        self.assertEqual(self._business_rows(), before_rows)

    def test_batch_schema_failures_have_indexed_structured_receipts(self):
        ids = self._seed_tag_transactions()
        tx_id = ids["test:tag:1"]
        before = self._business_rows()
        cases = {
            "create_transactions": (
                {"timestamp_ms": 1791756000000, "amount_cents": 1300},
                {"timestamp_ms": 1791756000000, "amount_cents": 0},
                {"amount_cents": 1300, "currency": "synthetic-invalid-currency"},
                ("amount_cents", "timestamp_ms"),
            ),
            "update_transactions": (
                {"id": tx_id, "merchant": "Would update"},
                {"id": True, "merchant": "Invalid row ID"},
                {"id": tx_id, "amount_cents": -1},
                ("id", "amount_cents"),
            ),
            "tag_transactions": (
                {"id": tx_id, "add_tags": ["Would add"]},
                {"id": str(tx_id), "add_tags": ["Invalid row ID"]},
                {"id": tx_id, "tags": ["Unknown field"]},
                ("id", "tags"),
            ),
        }
        for tool, (valid, first_bad, second_bad, fields) in cases.items():
            with self.subTest(tool=tool):
                request_id = f"schema-error:{tool}"
                response = self.post(self.write, self.call(
                    tool, request_id=request_id, items=[valid, first_bad, second_bad, None]
                ))
                self.assertEqual(response.status_code, 200, response.text)
                result = response.json()["result"]
                self.assertFalse(result.get("isError"), response.text)
                body = json.loads(result["content"][0]["text"])
                self.assertEqual(result["structuredContent"], body)
                self.assertFalse(body["ok"])
                error = body["error"]
                self.assertEqual(error["code"], "INVALID_ARGUMENT")
                self.assertFalse(error["retryable"])
                details = error["details"]
                self.assertEqual(details["request_id"], request_id)
                self.assertEqual(details["tool"], tool)
                self.assertFalse(details["applied"])
                self.assertEqual(details["written"], 0)
                self.assertEqual([item["index"] for item in details["items"]], [0, 1, 2, 3])
                self.assertEqual([item["ok"] for item in details["items"]], [True, False, False, False])
                self.assertFalse(any(item["written"] for item in details["items"]))
                for index, field in enumerate(fields, 1):
                    self.assertIn(field, details["items"][index]["error"])
                self.assertNotIn("synthetic-invalid-currency", response.text)

        self.assertEqual(self._business_rows(), before)
        with core.db_connection() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM transaction_tags").fetchone()[0], 0)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM mcp_batch_operations").fetchone()[0], 0)

    def result(self, response):
        self.assertEqual(response.status_code, 200, response.text)
        result = response.json()["result"]
        self.assertFalse(result.get("isError"), response.text)
        return unwrap(json.loads(result["content"][0]["text"]))

    def rejected(self, response, field):
        """Assert a call was refused and the offending field is named.

        Two layers can refuse: the published JSON Schema (protocol error) and
        the tool's own validation (envelope error). Both are correct answers —
        what matters is that the agent is told which field to fix.
        """
        self.assertEqual(response.status_code, 200, response.text)
        result = response.json()["result"]
        text = result["content"][0]["text"]
        if result.get("isError"):
            self.assertIn(field, text)
            return None
        body = unwrap(json.loads(text))
        self.assertFalse(body.get("ok", False), text)
        self.assertIn(field, str(body.get("error")))
        return body

    def audit_rows(self):
        with core.db_connection() as db:
            return [dict(row) for row in db.execute("SELECT * FROM mcp_audit ORDER BY id")]

    def test_audit_records_one_row_per_call_without_financial_content(self):
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                ("test:audit:canary", 1791756000000, 987654, "CNY", "EXPENSE",
                 "MANUAL", "FOOD", "AUDIT-CANARY-MERCHANT", "confirmed"))
        self.result(self.post(self.read, self.call("list_transactions", merchant="canary")))
        failed = self.post(self.read, self.call("list_transactions", limit=0))
        self.assertEqual(failed.status_code, 200, failed.text)
        self.assertIn("error", self.result(failed))
        denied = self.post(self.read, self.call(
            "add_record", request_id=str(uuid.uuid4()), timestamp_ms=1791756000000,
            amount_cents=100))
        self.assertEqual(denied.status_code, 403, denied.text)
        self.result(self.post("isolated-test-admin-key", self.call("get_bookkeeping_context")))

        # A denied request never reaches tool dispatch, so it writes no audit
        # row; the eval suite relies on denied calls having zero side effects.
        rows = self.audit_rows()
        self.assertEqual([row["tool"] for row in rows],
                         ["list_transactions", "list_transactions",
                          "get_bookkeeping_context"])
        self.assertEqual([bool(row["success"]) for row in rows], [True, False, True])
        self.assertEqual([row["scope"] for row in rows],
                         ["finance:read", "finance:read", "admin"])
        self.assertTrue(rows[0]["token_id"].startswith("oauth:"))
        self.assertTrue(rows[2]["token_id"].startswith("admin:"))
        for row in rows:
            self.assertGreaterEqual(row["duration_ms"], 0)
            self.assertGreater(row["at_ms"], 0)
            self.assertNotIn(self.read, row["token_id"])
        serialized = json.dumps(rows)
        self.assertNotIn(self.read, serialized)
        self.assertNotIn("AUDIT-CANARY-MERCHANT", serialized)
        self.assertNotIn("987654", serialized)
        with core.db_connection() as db:
            columns = [row["name"] for row in db.execute("PRAGMA table_info(mcp_audit)")]
        self.assertEqual(columns, ["id", "at_ms", "tool", "scope", "success",
                                   "duration_ms", "token_id"])

    def test_audit_write_failure_does_not_affect_the_tool_call(self):
        with patch("mcp_audit.record", side_effect=sqlite3.OperationalError("audit is down")):
            body = self.result(self.post(self.read, self.call("get_bookkeeping_context")))
        self.assertEqual(body["scope"], "finance:read")
        self.assertEqual(self.audit_rows(), [])


    def insert_tx(self, event_id, amount_cents=1000, direction="EXPENSE"):
        with core.db_connection() as db:
            return db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                (event_id, 1791756000000, amount_cents, "CNY", direction,
                 "MANUAL", "OTHER", event_id, "unverified")).lastrowid

    def test_record_crud_flow_and_duplicate_retry(self):
        request_id = str(uuid.uuid4())
        payload = self.call("add_record", request_id=request_id,
                            timestamp_ms=1791756000000, amount_cents=2345,
                            direction="EXPENSE", currency="CNY",
                            category="FOOD", merchant="crud shop")
        self.assertEqual(self.post(self.read, payload).status_code, 403)
        created = self.result(self.post(self.write, payload))
        self.assertTrue(created["created"])
        tx_id = created["id"]
        listed = self.result(self.post(self.read, self.call("list_recent_transactions", limit=5)))
        self.assertIn(tx_id, {item["id"] for item in listed["items"]})
        replay = self.result(self.post(self.write, payload))
        self.assertFalse(replay["created"])
        self.assertEqual(replay["id"], tx_id)
        self.assertTrue(replay["idempotent_replay"])
        self.assertNotIn("current_record_differs", replay)
        reused = self.result(self.post(self.both, self.call(
            "add_record", request_id=request_id, timestamp_ms=1791756000000,
            amount_cents=3001, category="FOOD", merchant="crud shop")))
        self.assertFalse(reused["created"])
        self.assertEqual(reused["id"], tx_id)
        self.assertTrue(reused["current_record_differs"])
        edited = self.result(self.post(self.write, self.call(
            "edit_record", tx_id=tx_id, amount_cents=3000, merchant="crud shop edited")))
        self.assertTrue(edited["ok"])
        summary = self.result(self.post(self.read, self.call(
            "spending_summary", start_ms=1791750000000, end_ms=1791760000000)))
        self.assertEqual(summary["groups"][0]["amount_cents"], 3000)
        deleted = self.result(self.post(self.write, self.call(
            "delete_record", tx_id=tx_id, confirm=True)))
        self.assertTrue(deleted["deleted"])
        self.assertTrue(deleted["verified"])
        resurrect = self.result(self.post(self.write, payload))
        self.assertIn("deleted record", resurrect["error"])
        after = self.result(self.post(self.read, self.call("list_recent_transactions", limit=10)))
        self.assertNotIn(tx_id, {item["id"] for item in after["items"]})

    def test_add_record_validation_and_failed_retry(self):
        request_id = str(uuid.uuid4())
        bad = self.result(self.post(self.write, self.call(
            "add_record", request_id=request_id, timestamp_ms=1791756000000,
            amount_cents=100, category="INJECT_SQL")))
        self.assertIn("unknown category", bad["error"])
        with core.db_connection() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0], 0)
        self.rejected(self.post(self.write, self.call(
            "add_record", request_id=str(uuid.uuid4()),
            timestamp_ms=1791756000000, amount_cents=0)), "amount_cents")
        invalid_key = self.result(self.post(self.write, self.call(
            "add_record", request_id="not-a-uuid",
            timestamp_ms=1791756000000, amount_cents=100)))
        self.assertIn("idempotency_key", invalid_key["error"])
        retried = self.result(self.post(self.write, self.call(
            "add_record", request_id=request_id, timestamp_ms=1791756000000,
            amount_cents=100, category="FOOD")))
        self.assertTrue(retried["created"])
        income = self.result(self.post(self.write, self.call(
            "add_record", request_id=str(uuid.uuid4()), timestamp_ms=1791756000000,
            amount_cents=500, direction="INCOME", category="SALARY")))
        self.assertTrue(income["created"])
        summary = self.result(self.post(self.read, self.call(
            "spending_summary", start_ms=1791750000000, end_ms=1791760000000)))
        groups = {(g["direction"], g["category"], g["amount_cents"])
                  for g in summary["groups"]}
        self.assertIn(("EXPENSE", "FOOD", 100), groups)
        self.assertIn(("INCOME", "SALARY", 500), groups)

    def test_exclude_record_keeps_row_but_removes_from_totals(self):
        created = self.result(self.post(self.write, self.call(
            "add_record", request_id=str(uuid.uuid4()), timestamp_ms=1791756000000,
            amount_cents=4321, category="FOOD", merchant="exclude shop")))
        tx_id = created["id"]
        self.assertEqual(self.post(self.read, self.call(
            "exclude_record", tx_id=tx_id)).status_code, 403)
        excluded = self.result(self.post(self.write, self.call(
            "exclude_record", tx_id=tx_id)))
        self.assertTrue(excluded["ok"])
        with core.db_connection() as db:
            row = db.execute("SELECT review_status FROM transactions WHERE id=?", (tx_id,)).fetchone()
        self.assertEqual(row["review_status"], "excluded")
        summary = self.result(self.post(self.read, self.call(
            "spending_summary", start_ms=1791750000000, end_ms=1791760000000)))
        self.assertEqual(summary["groups"], [])
        again = self.result(self.post(self.write, self.call("exclude_record", tx_id=tx_id)))
        self.assertTrue(again["ok"])
        missing = self.result(self.post(self.write, self.call("exclude_record", tx_id=999999)))
        self.assertIn("not found", missing["error"].lower())

    def test_delete_record_guards_links_and_publishes_tombstone(self):
        expense_id = self.insert_tx("test:mcp:guarded-expense")
        refund_id = self.insert_tx("test:mcp:guarded-refund", direction="INCOME")
        matched_id = self.insert_tx("test:mcp:matched-expense")
        normal_id = self.insert_tx("test:mcp:normal-delete")
        with core.db_connection() as db:
            db.execute("INSERT INTO refund_links VALUES(?,?,?)", (refund_id, expense_id, 345))
            db.execute("""INSERT INTO statement_rows(statement_id,external_id,timestamp_ms,
                amount_cents,currency,direction,merchant,matched_tx_id)
                VALUES(?,?,?,?,?,?,?,?)""",
                (1, "test-external", 1791756000000, 1000, "CNY", "EXPENSE", "bank", matched_id))
            db.execute("INSERT INTO transaction_splits(transaction_id,category,amount_cents) VALUES(?,?,?)",
                       (normal_id, "FOOD", 400))
            db.execute("INSERT INTO tx_subscription_links(tx_id,sub_id,cycle_key) VALUES(?,?,?)",
                       (normal_id, 77, "2026-10-01"))
        denied = self.result(self.post(self.write, self.call("delete_record", tx_id=normal_id)))
        self.assertIn("confirm=true", denied["error"])
        refund_guard = self.result(self.post(self.write, self.call(
            "delete_record", tx_id=expense_id, confirm=True)))
        self.assertIn("Unlink refunds", refund_guard["error"])
        exclude_guard = self.result(self.post(self.write, self.call(
            "exclude_record", tx_id=expense_id)))
        self.assertIn("Unlink related refunds", exclude_guard["error"])
        statement_guard = self.result(self.post(self.write, self.call(
            "delete_record", tx_id=matched_id, confirm=True)))
        self.assertIn("bank statement", statement_guard["error"])
        deleted = self.result(self.post(self.write, self.call(
            "delete_record", tx_id=normal_id, confirm=True)))
        self.assertTrue(deleted["deleted"])
        self.assertTrue(deleted["verified"])
        self.assertEqual(deleted["splits_removed"], 1)
        self.assertEqual(deleted["subscription_links_removed"], 1)
        with core.db_connection() as db:
            self.assertIsNone(db.execute(
                "SELECT 1 FROM transactions WHERE id=?", (normal_id,)).fetchone())
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM transaction_splits WHERE transaction_id=?",
                (normal_id,)).fetchone()[0], 0)
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM tx_subscription_links WHERE tx_id=?",
                (normal_id,)).fetchone()[0], 0)
            latest = db.execute("""SELECT action FROM sync_journal WHERE event_id=?
                ORDER BY revision DESC LIMIT 1""", ("test:mcp:normal-delete",)).fetchone()
        self.assertEqual(latest["action"], "delete")
        retry = self.result(self.post(self.write, self.call(
            "delete_record", tx_id=normal_id, confirm=True)))
        self.assertIn("not found", retry["error"].lower())

    def test_deleted_record_reaches_device_sync_as_tombstone(self):
        tx_id = self.insert_tx("test:mcp:device-delete")
        deleted = self.result(self.post(self.write, self.call(
            "delete_record", tx_id=tx_id, confirm=True)))
        self.assertTrue(deleted["deleted"])
        with patch.object(core, "DEVICE_TOKEN", "isolated-device-token"):
            response = self.client.get("/api/v2/sync/changes", params={"since": 0},
                                       headers={"X-Device-Token": "isolated-device-token"})
        self.assertEqual(response.status_code, 200, response.text)
        items = [item for item in response.json()["items"]
                 if item["event_id"] == "test:mcp:device-delete"]
        self.assertTrue(items)
        self.assertEqual(items[-1]["action"], "delete")
        self.assertIsNone(items[-1]["record"])

    def test_delete_subscription_requires_confirm_and_is_verified(self):
        from wallos_api import WallosError
        before = {"id": 8, "name": "sample", "amount_cents": 1000, "currency": "CNY",
                  "cadence": "monthly", "next_due_ms": 1795000000000}
        payload = self.call("delete_subscription", subscription_id=8, confirm=True)
        self.assertEqual(self.post(self.read, payload).status_code, 403)
        with patch("wallos_api.get_all", return_value=[before]), \
             patch("wallos_api.delete") as remover:
            denied = self.result(self.post(self.write, self.call(
                "delete_subscription", subscription_id=8)))
        self.assertIn("confirm=true", denied["error"])
        self.assertEqual(denied["error_code"], "CONFIRMATION_REQUIRED")
        remover.assert_not_called()
        tx_id = self.insert_tx("test:mcp:subscription-link")
        with core.db_connection() as db:
            db.execute("INSERT INTO tx_subscription_links(tx_id,sub_id,cycle_key) VALUES(?,?,?)",
                       (tx_id, 8, "2026-10-01"))
        with patch("wallos_api.get_all", side_effect=[[before], []]), \
             patch("wallos_api.delete", return_value=8) as remover:
            deleted = self.result(self.post(self.write, payload))
        self.assertTrue(deleted["deleted"])
        self.assertTrue(deleted["verified"])
        self.assertEqual(deleted["finance_links_removed"], 1)
        self.assertNotIn("deleted_subscription", deleted)
        remover.assert_called_once_with(8)
        with patch("wallos_api.get_all", return_value=[before]), \
             patch("wallos_api.delete", side_effect=WallosError("Wallos API request failed")):
            failed = self.result(self.post(self.write, payload))
        self.assertIn("failed", failed["error"])
        self.assertEqual(failed["error_code"], "UPSTREAM_UNAVAILABLE")
        self.assertTrue(failed["outcome_unknown"])
        self.assertFalse(failed["retryable"])
        with patch("wallos_api.get_all", side_effect=[[before], [before]]), \
             patch("wallos_api.delete", return_value=8):
            unverified = self.result(self.post(self.write, payload))
        self.assertFalse(unverified["deleted"])
        self.assertFalse(unverified["verified"])
        self.assertIn("readback", unverified["error"])

    def test_subscription_failure_distinguishes_unavailable_and_unknown_write(self):
        from wallos_api import SubscriptionChanged, WallosError

        payload = self.call("add_subscription", name="Synthetic schedule", amount_cents=1000,
                            currency="CNY", cadence="monthly", next_due_ms=1795000000000)
        failure = WallosError("Synthetic Wallos timeout")
        with patch("wallos_api.get_all", side_effect=failure), patch("wallos_api.add") as add:
            unavailable = self.result(self.post(self.write, payload))
        add.assert_not_called()
        self.assertEqual(unavailable["error_code"], "UPSTREAM_UNAVAILABLE")
        self.assertNotIn("outcome_unknown", unavailable)

        with patch("wallos_api.get_all", return_value=[]), patch("wallos_api.add", side_effect=failure):
            unknown = self.result(self.post(self.write, payload))
        self.assertEqual(unknown["error_code"], "UPSTREAM_UNAVAILABLE")
        self.assertTrue(unknown["outcome_unknown"])
        self.assertFalse(unknown["retryable"])
        self.assertIn("subscription list", unknown["warning"])

        with patch("wallos_api.get_all", return_value=[]), \
             patch("wallos_api.add", side_effect=SubscriptionChanged("Synthetic version conflict")):
            conflict = self.result(self.post(self.write, payload))
        self.assertEqual(conflict["error_code"], "CONFLICT")
        self.assertNotIn("outcome_unknown", conflict)

    def test_monthly_budget_scope_set_get_clear(self):
        month = "2026-11"
        self.assertEqual(self.post(self.read, self.call(
            "set_monthly_budget", month=month, amount_cents=150000)).status_code, 403)
        self.assertEqual(self.post(self.write, self.call(
            "get_monthly_budget", month=month)).status_code, 403)
        unset = self.result(self.post(self.read, self.call("get_monthly_budget", month=month)))
        self.assertIsNone(unset["budget_cny_cents"])
        set_result = self.result(self.post(self.write, self.call(
            "set_monthly_budget", month=month, amount_cents=150000)))
        self.assertEqual(set_result["budget_cny_cents"], 150000)
        self.assertEqual(self.result(self.post(self.read, self.call(
            "get_monthly_budget", month=month)))["budget_cny_cents"], 150000)
        cleared = self.result(self.post(self.write, self.call(
            "set_monthly_budget", month=month, amount_cents=0)))
        self.assertIsNone(cleared["budget_cny_cents"])
        self.assertIsNone(self.result(self.post(self.read, self.call(
            "get_monthly_budget", month=month)))["budget_cny_cents"])
        self.rejected(self.post(self.write, self.call(
            "set_monthly_budget", month="2026-13", amount_cents=1)), "month")
        self.rejected(self.post(self.write, self.call(
            "set_monthly_budget", month=month, amount_cents=-1)), "amount_cents")
        loose_month = self.result(self.post(self.read, self.call(
            "get_monthly_budget", month="2026-1")))
        self.assertIn("YYYY-MM", loose_month["error"])

    def test_admin_token_retains_compatibility(self):
        r = self.post("isolated-test-admin-key", {
            "jsonrpc": "2.0", "id": 7, "method": "tools/list", "params": {},
        })
        self.assertEqual(r.status_code, 200, r.text)


if __name__ == "__main__":
    unittest.main()
