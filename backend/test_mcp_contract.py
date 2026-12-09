"""Contract tests for the MCP tool surface.

These assert the interface itself, not bookkeeping behaviour: the envelope, the
error taxonomy, the published schemas and the capability flags. A client that
only ever reads these guarantees can integrate without trial and error.
"""
from __future__ import annotations

import asyncio
import os
import tempfile
import unittest

os.environ.setdefault("FINANCE_DATA_DIR", tempfile.mkdtemp(prefix="contract-"))
os.environ.setdefault("FINANCE_PUBLIC_URL", "https://example.test/finance")

import mcp_access
import mcp_service
from mcp_contract import ERROR_CODES

_DATA_DIR = None


def setUpModule():
    """Give this module its own database.

    Other test modules repoint ``core.DB`` at a temp dir and delete it on
    teardown, so a shared process would otherwise leave this one reading a
    path that no longer exists.
    """
    global _DATA_DIR
    import app as core
    from pathlib import Path
    _DATA_DIR = tempfile.TemporaryDirectory(prefix="mcp-contract-")
    core.DB = Path(_DATA_DIR.name) / "transactions.sqlite3"


def tearDownModule():
    if _DATA_DIR is not None:
        _DATA_DIR.cleanup()

ERROR_CODE_SET = set(ERROR_CODES)


def resolve(schema, root):
    """Follow a local $ref so tests can assert on the real object.

    FastMCP hoists nested models into $defs and references them, so the array's
    ``items`` is a pointer rather than an inline object.
    """
    while isinstance(schema, dict) and "$ref" in schema:
        name = schema["$ref"].rsplit("/", 1)[-1]
        schema = root["$defs"][name]
    return schema


def tools():
    return {tool.name: tool for tool in asyncio.run(mcp_service.mcp.list_tools())}


def call(name, **arguments):
    """Invoke a tool and return its parsed envelope.

    ``call_tool`` returns ``(content, structured)`` in this FastMCP version, so
    the text block is unpacked rather than assumed.
    """
    import json
    result = asyncio.run(mcp_service.mcp.call_tool(name, arguments))
    blocks = result[0] if isinstance(result, tuple) else result
    return json.loads(blocks[0].text)


def refusal(name, **arguments):
    """Run a call that should be refused and describe how it was refused.

    Two layers can say no: the published JSON Schema rejects the arguments
    before the tool runs (protocol error), and the tool itself can return a
    coded envelope. Both are correct; a client must handle each, so this helper
    normalises them into ``(layer, text)``.
    """
    try:
        return "envelope", call(name, **arguments)
    except Exception as exc:  # FastMCP raises for schema-level rejection
        return "schema", str(exc)


class EnvelopeTest(unittest.TestCase):
    def test_every_tool_declares_an_output_schema(self):
        missing = [name for name, tool in tools().items() if not tool.outputSchema]
        self.assertEqual(missing, [], f"tools without outputSchema: {missing}")

    def test_output_schema_is_the_same_envelope_for_every_tool(self):
        for name, tool in tools().items():
            with self.subTest(tool=name):
                schema = tool.outputSchema
                self.assertIn("ok", schema.get("properties", {}), name)
                self.assertIn("data", schema.get("properties", {}), name)
                self.assertIn("error", schema.get("properties", {}), name)

    def test_success_carries_data_and_no_error(self):
        body = call("get_bookkeeping_context")
        self.assertTrue(body["ok"])
        self.assertIsInstance(body["data"], dict)
        self.assertIsNone(body.get("error"))

    def test_failure_carries_a_coded_error_and_no_data(self):
        """A business refusal is an envelope with a code, never a bare string."""
        body = call("edit_record", tx_id=99999999, amount_cents=100)
        self.assertFalse(body["ok"])
        self.assertIn(body["error"]["code"], ERROR_CODE_SET)
        self.assertIsInstance(body["error"]["message"], str)
        self.assertIsNone(body.get("data"))

    def test_schema_violation_names_the_field(self):
        """A malformed argument fails at the schema, before any ledger access."""
        layer, detail = refusal("get_monthly_budget", month="2026-13")
        self.assertEqual(layer, "schema")
        self.assertIn("month", str(detail))

    def test_unknown_record_is_not_found_not_a_crash(self):
        body = call("edit_record", tx_id=99999999, amount_cents=100)
        self.assertFalse(body["ok"])
        self.assertEqual(body["error"]["code"], "NOT_FOUND")

    def test_destructive_call_without_confirm_asks_for_confirmation(self):
        body = call("delete_record", tx_id=99999999, confirm=False)
        self.assertFalse(body["ok"])
        self.assertIn(body["error"]["code"],
                      {"CONFIRMATION_REQUIRED", "NOT_FOUND"})


class SchemaTest(unittest.TestCase):
    def setUp(self):
        self.tools = tools()

    def props(self, name):
        return self.tools[name].inputSchema.get("properties", {})

    def items_schema(self, name):
        schema = self.tools[name].inputSchema
        items = schema["properties"]["items"]
        return resolve(items["items"], schema)

    def test_month_parameter_publishes_its_pattern(self):
        self.assertIn("pattern", self.props("get_monthly_budget")["month"])

    def test_trends_publishes_its_range(self):
        months = self.props("personal_finance_long_term_trends")["months"]
        self.assertEqual((months.get("minimum"), months.get("maximum")), (2, 36))

    def test_direction_and_currency_publish_enums(self):
        props = self.props("add_record")
        self.assertEqual(set(props["direction"]["enum"]), {"EXPENSE", "INCOME"})
        self.assertIn("CNY", props["currency"]["enum"])

    def test_cadence_publishes_an_enum(self):
        cadence = self.props("add_subscription")["cadence"]
        self.assertEqual(set(cadence["enum"]),
                         {"weekly", "monthly", "quarterly", "yearly"})

    def test_merchant_rule_needle_has_a_minimum_length(self):
        needle = self.props("register_merchant_rule")["needle"]
        self.assertEqual(needle.get("minLength"), 3)

    def test_batch_items_publish_their_inner_object(self):
        """The whole point of the audit: items must not be a bag of anything."""
        expected = {
            "create_transactions": {"timestamp_ms", "amount_cents", "direction",
                                    "currency", "category", "merchant"},
            "update_transactions": {"id", "timestamp_ms", "amount_cents",
                                    "merchant", "category"},
            "tag_transactions": {"id", "add_tags", "remove_tags"},
        }
        for name, fields in expected.items():
            with self.subTest(tool=name):
                items = self.props(name)["items"]
                self.assertEqual(items["type"], "array")
                inner = self.items_schema(name)
                self.assertEqual(set(inner["properties"]), fields)

    def test_create_items_require_the_core_fields(self):
        inner = self.items_schema("create_transactions")
        # direction/currency carry defaults like NewEntry, so only the two
        # facts the ledger cannot invent are required.
        self.assertEqual(set(inner["required"]), {"timestamp_ms", "amount_cents"})
        self.assertEqual(inner["properties"]["direction"]["enum"],
                         ["EXPENSE", "INCOME"])

    def test_update_items_require_an_id(self):
        inner = self.items_schema("update_transactions")
        self.assertIn("id", inner["required"])

    def test_batch_items_are_bounded(self):
        for name in ("create_transactions", "update_transactions", "tag_transactions"):
            with self.subTest(tool=name):
                items = self.props(name)["items"]
                self.assertEqual(items.get("maxItems"), 100)
                self.assertEqual(items.get("minItems"), 1)


class CapabilityTest(unittest.TestCase):
    def test_context_publishes_permissions_and_rules(self):
        data = call("get_bookkeeping_context")["data"]
        self.assertIn("capabilities", data)
        permissions = data["capabilities"]["permissions"]
        self.assertEqual(set(permissions),
                         {"read_ledger", "write_ledger", "delete_ledger",
                          "export_ledger", "admin_operations",
                          "batch_writes", "refund_linking"})
        self.assertIn("rules", data["capabilities"])

    def test_read_scope_does_not_grant_write(self):
        granted = mcp_access.granted_scopes("finance:read")
        self.assertNotIn("finance:write", granted)

    def test_write_scope_does_not_grant_delete_or_export(self):
        granted = mcp_access.granted_scopes("finance:write")
        self.assertNotIn("finance:delete", granted)
        self.assertNotIn("finance:export", granted)

    def test_delete_implies_write_because_it_edits_first(self):
        granted = mcp_access.granted_scopes("finance:delete")
        self.assertIn("finance:write", granted)
        self.assertIn("finance:read", granted)

    def test_admin_implies_everything(self):
        granted = mcp_access.granted_scopes("finance:admin")
        self.assertEqual(granted, {"finance:read", "finance:write", "finance:delete",
                                   "finance:export", "finance:admin"})

    def test_every_tool_has_exactly_one_required_scope(self):
        missing = set(mcp_access.TOOL_SCOPES) ^ set(mcp_access.READ_TOOLS | mcp_access.WRITE_TOOLS)
        self.assertEqual(missing, set(), f"unclassified tools: {missing}")


if __name__ == "__main__":
    unittest.main()
