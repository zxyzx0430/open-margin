"""Undo for batch writes, imports and deletions (AC-20261206-13)."""
import base64
import json
import tempfile
import unittest
from pathlib import Path

import app as core
import ledger_catalog
import mcp_access
import mcp_batch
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

import undo_operations

TS = 1791756000000


class MCPUndoTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="openmargin-undo-")
        self.old_db = core.DB
        self.old_admin = core.ADMIN_TOKEN
        core.DB = Path(self.tmp.name) / "transactions.sqlite3"
        core.ADMIN_TOKEN = "undo-test-admin"
        self.identity = mcp_access.token_identity.set("client:test-owner")
        self.read_details = mcp_access.include_read_details.set(True)
        with core.db_connection() as db:
            pass  # initialize the schema before tests touch tables directly

    def tearDown(self):
        mcp_access.include_read_details.reset(self.read_details)
        mcp_access.token_identity.reset(self.identity)
        core.DB = self.old_db
        core.ADMIN_TOKEN = self.old_admin
        self.tmp.cleanup()

    def insert(self, event_id, amount=1000, merchant="Synthetic Shop",
               category="OTHER", direction="EXPENSE"):
        with core.db_connection() as db:
            return db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                (event_id, TS, amount, "CNY", direction, "MANUAL",
                 category, merchant, "confirmed")).lastrowid

    def row(self, tx_id):
        with core.db_connection() as db:
            row = db.execute("SELECT * FROM transactions WHERE id=?", (tx_id,)).fetchone()
            return dict(row) if row else None

    def snapshot(self):
        with core.db_connection() as db:
            rows = [dict(item) for item in db.execute(
                "SELECT id,amount_cents,merchant,category FROM transactions ORDER BY id")]
        return rows, sum(item["amount_cents"] for item in rows)

    def journal(self, event_id):
        with core.db_connection() as db:
            return [dict(item) for item in db.execute(
                """SELECT revision,action FROM sync_journal WHERE event_id=?
                   ORDER BY revision""", (event_id,))]

    def item(self, **overrides):
        payload = {"timestamp_ms": TS, "amount_cents": 1500, "currency": "CNY",
                   "direction": "EXPENSE", "category": "FOOD",
                   "merchant": "Synthetic Batch"}
        payload.update(overrides)
        return payload

    def csv(self, rows):
        lines = ["timestamp_ms,amount_cents,currency,direction,merchant,source"]
        lines += [f"{TS + index * 1000},{amount},CNY,EXPENSE,{merchant},WECHAT"
                  for index, (amount, merchant) in enumerate(rows)]
        return base64.b64encode(("\n".join(lines) + "\n").encode()).decode()

    # --- batch create ---------------------------------------------------

    def test_create_batch_undo_restores_the_pre_operation_id_set(self):
        before_rows, before_total = self.snapshot()
        created = svc.create_transactions(
            "undo-create-batch",
            [self.item(merchant="Undo Cafe"), self.item(amount_cents=500,
                                                        merchant="Undo Shop")])
        self.assertTrue(created["ok"], created)
        self.assertTrue(created["operation_id"].startswith("bop_"))
        after_rows, after_total = self.snapshot()
        self.assertEqual(after_total, before_total + 2000)

        undone = svc.undo_operation(created["operation_id"])
        self.assertTrue(undone["ok"], undone)
        self.assertTrue(undone["undone"])
        self.assertEqual(undone["removed"], 2)
        self.assertEqual(self.snapshot(), (before_rows, before_total))

        replay = svc.undo_operation(created["operation_id"])
        self.assertTrue(replay["ok"], replay)
        self.assertFalse(replay["undone"])
        self.assertTrue(replay["already_undone"])
        self.assertEqual(self.snapshot(), (before_rows, before_total))

    def test_create_batch_undo_is_all_or_nothing_when_a_row_is_linked(self):
        created = svc.create_transactions(
            "undo-create-linked",
            [self.item(merchant="First"), self.item(merchant="Second")])
        first, second = [entry["id"] for entry in created["items"]]
        income = self.insert("test:undo:refund", amount=700, direction="INCOME")
        with core.db_connection() as db:
            db.execute("INSERT INTO refund_links VALUES(?,?,?)", (income, second, 500))
        result = svc.undo_operation(created["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertIn("refund", result["error"])
        # The first row was deleted before the linked row failed, but the whole
        # operation rolled back.
        self.assertIsNotNone(self.row(first))
        self.assertIsNotNone(self.row(second))

    # --- batch update ---------------------------------------------------

    def test_update_batch_undo_restores_old_field_values(self):
        first = self.insert("test:undo:update:1", amount=1000, merchant="Old One")
        second = self.insert("test:undo:update:2", amount=2000, merchant="Old Two")
        before = [self.row(first), self.row(second)]
        updated = svc.update_transactions(
            "undo-update-batch",
            [{"id": first, "amount_cents": 1200, "merchant": "New One"},
             {"id": second, "category": "SHOPPING"}])
        self.assertTrue(updated["ok"], updated)
        self.assertEqual(self.row(first)["merchant"], "New One")

        undone = svc.undo_operation(updated["operation_id"])
        self.assertTrue(undone["ok"], undone)
        self.assertEqual(undone["restored"], 2)
        for original in before:
            current = self.row(original["id"])
            for field in ("amount_cents", "merchant", "category"):
                self.assertEqual(current[field], original[field], field)

    def test_update_batch_undo_refuses_to_overwrite_a_later_edit(self):
        tx_id = self.insert("test:undo:update:conflict", merchant="Original")
        updated = svc.update_transactions(
            "undo-update-conflict", [{"id": tx_id, "merchant": "Batch Value"}])
        svc.edit_record(tx_id, merchant="Later Edit")
        result = svc.undo_operation(updated["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertIn("changed after", result["error"])
        self.assertEqual(result["conflicts"][0]["field"], "merchant")
        self.assertEqual(self.row(tx_id)["merchant"], "Later Edit")

    def test_update_batch_undo_refuses_to_break_a_later_refund_link(self):
        tx_id = self.insert("test:undo:update:refund", amount=1000, merchant="Refunded")
        updated = svc.update_transactions(
            "undo-update-refund", [{"id": tx_id, "amount_cents": 3000}])
        income = self.insert("test:undo:update:refund-income", amount=2500,
                             direction="INCOME")
        with core.db_connection() as db:
            db.execute("INSERT INTO refund_links VALUES(?,?,?)", (income, tx_id, 2500))
        result = svc.undo_operation(updated["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertIn("linked refunds", json.dumps(result["conflicts"]))
        self.assertEqual(self.row(tx_id)["amount_cents"], 3000)

    def test_update_batch_undo_refuses_to_restore_transfer_with_a_linked_refund(self):
        tx_id = self.insert("test:undo:update:transfer", amount=1000,
                            category="TRANSFER")
        updated = svc.update_transactions(
            "undo-update-transfer", [{"id": tx_id, "category": "FOOD"}])
        income = self.insert("test:undo:transfer-income", amount=400,
                             direction="INCOME")
        with core.db_connection() as db:
            db.execute("INSERT INTO refund_links VALUES(?,?,?)", (income, tx_id, 400))
        result = svc.undo_operation(updated["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertIn("TRANSFER", json.dumps(result["conflicts"]))
        self.assertEqual(self.row(tx_id)["category"], "FOOD")
        self.assertEqual(self.row(tx_id)["amount_cents"], 1000)

    def test_update_batch_undo_refuses_to_restore_a_deleted_category(self):
        with core.db_connection() as db:
            category = ledger_catalog.create_category(db, "撤销临时分类")["category"]
        tx_id = self.insert("test:undo:update:category", category=category["id"])
        updated = svc.update_transactions(
            "undo-update-category", [{"id": tx_id, "category": "FOOD"}])
        with core.db_connection() as db:
            ledger_catalog.delete_category(db, category["id"], "OTHER")
        result = svc.undo_operation(updated["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertIn("no longer exists",
                      json.dumps(result["conflicts"], ensure_ascii=False))
        self.assertEqual(self.row(tx_id)["category"], "FOOD")

    def test_update_batch_undo_handles_the_same_row_twice(self):
        tx_id = self.insert("test:undo:update:twice", amount=1000, merchant="Original")
        updated = svc.update_transactions(
            "undo-update-twice",
            [{"id": tx_id, "merchant": "First"}, {"id": tx_id, "merchant": "Second",
                                                  "amount_cents": 1500}])
        self.assertTrue(updated["ok"], updated)
        undone = svc.undo_operation(updated["operation_id"])
        self.assertTrue(undone["ok"], undone)
        row = self.row(tx_id)
        self.assertEqual((row["merchant"], row["amount_cents"]), ("Original", 1000))

    # --- import ---------------------------------------------------------

    def test_import_undo_removes_only_the_rows_that_import_wrote(self):
        seed = svc.execute_import(self.csv([(900, "Seed Shop")]),
                                          "seed.csv")
        self.assertEqual(seed["valid"], 1)
        before_rows, before_total = self.snapshot()
        imported = svc.execute_import(
            self.csv([(1100, "Import One"), (1300, "Import Two")]), "import.csv")
        self.assertEqual(imported["valid"], 2)
        after_rows, after_total = self.snapshot()
        self.assertEqual(after_total, before_total + 2400)
        self.assertEqual(len(after_rows), len(before_rows) + 2)

        undone = svc.undo_operation(imported["operation_id"])
        self.assertTrue(undone["ok"], undone)
        self.assertEqual(undone["removed"], 2)
        self.assertEqual(self.snapshot(), (before_rows, before_total))

        replay = svc.undo_operation(imported["operation_id"])
        self.assertTrue(replay["already_undone"])
        self.assertEqual(self.snapshot(), (before_rows, before_total))

    # --- delete ---------------------------------------------------------

    def test_delete_undo_restores_same_id_and_publishes_a_newer_revision(self):
        tx_id = self.insert("test:undo:delete", amount=4321, merchant="Come Back")
        with core.db_connection() as db:
            ledger_catalog.set_transaction_tags(db, tx_id, ["undo-tag"])
            db.execute("""INSERT INTO transaction_splits(transaction_id,category,amount_cents)
                          VALUES(?,?,?)""", (tx_id, "FOOD", 4321))
            db.execute("""INSERT INTO tx_subscription_links(tx_id,sub_id,cycle_key)
                          VALUES(?,?,?)""", (tx_id, 7, "2026-12"))
        before = self.row(tx_id)
        deleted = svc.delete_record(tx_id, confirm=True)
        self.assertTrue(deleted["deleted"], deleted)
        self.assertTrue(deleted["operation_id"].startswith("del_"))
        self.assertIsNone(self.row(tx_id))
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                """SELECT COUNT(*) FROM transaction_tags WHERE tx_id=?""",
                (tx_id,)).fetchone()[0], 0)
        tombstone = self.journal("test:undo:delete")[-1]
        self.assertEqual(tombstone["action"], "delete")

        undone = svc.undo_operation(deleted["operation_id"])
        self.assertTrue(undone["ok"], undone)
        self.assertTrue(undone["restored"])
        self.assertEqual(undone["tx_id"], tx_id)
        restored = self.row(tx_id)
        # Re-linking the tag bumps tag_revision again; the business fields and
        # the id must match the pre-delete row exactly.
        self.assertEqual({key: value for key, value in restored.items()
                          if key != "tag_revision"},
                         {key: value for key, value in before.items()
                          if key != "tag_revision"})
        revisions = self.journal("test:undo:delete")
        self.assertEqual(revisions[-1]["action"], "upsert")
        self.assertGreater(revisions[-1]["revision"], tombstone["revision"])
        with core.db_connection() as db:
            self.assertEqual(db.execute(
                """SELECT COUNT(*) FROM transaction_tags WHERE tx_id=?""",
                (tx_id,)).fetchone()[0], 1)
            self.assertEqual(db.execute(
                """SELECT COUNT(*) FROM transaction_splits WHERE transaction_id=?""",
                (tx_id,)).fetchone()[0], 1)
            self.assertEqual(db.execute(
                """SELECT COUNT(*) FROM tx_subscription_links WHERE tx_id=?""",
                (tx_id,)).fetchone()[0], 1)
        replay = svc.undo_operation(deleted["operation_id"])
        self.assertTrue(replay["already_undone"])
        self.assertEqual(self.row(tx_id)["merchant"], before["merchant"])
        self.assertEqual(self.row(tx_id)["amount_cents"], before["amount_cents"])

    def test_delete_undo_refuses_when_the_event_id_was_reused(self):
        tx_id = self.insert("test:undo:delete:reused")
        deleted = svc.delete_record(tx_id, confirm=True)
        newer = self.insert("test:undo:delete:reused", amount=999, merchant="Newer")
        result = svc.undo_operation(deleted["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertIn("event_id", result["error"])
        self.assertEqual(self.row(tx_id), None)
        self.assertEqual(self.row(newer)["amount_cents"], 999)

    # --- redaction for write-only clients -------------------------------

    def test_write_only_client_does_not_see_old_values_in_undo_response(self):
        tx_id = self.insert("test:undo:redact", merchant="Secret Merchant")
        updated = svc.update_transactions(
            "undo-redact", [{"id": tx_id, "merchant": "Public Value"}])
        mcp_access.include_read_details.set(False)
        undone = svc.undo_operation(updated["operation_id"])
        self.assertTrue(undone["ok"], undone)
        self.assertEqual(undone["items"],
                         [{"id": tx_id, "changed_fields": ["merchant"]}])
        body = json.dumps(undone)
        self.assertNotIn("Secret Merchant", body)
        self.assertNotIn("Public Value", body)
        self.assertEqual(self.row(tx_id)["merchant"], "Secret Merchant")

    def test_write_only_client_does_not_see_conflict_values(self):
        tx_id = self.insert("test:undo:redact:conflict", merchant="Original")
        updated = svc.update_transactions(
            "undo-redact-conflict", [{"id": tx_id, "merchant": "Batch Value"}])
        svc.edit_record(tx_id, merchant="Later Secret")
        mcp_access.include_read_details.set(False)
        result = svc.undo_operation(updated["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertEqual(result["conflicts"], [{"id": tx_id, "field": "merchant"}])
        body = json.dumps(result)
        self.assertNotIn("Later Secret", body)
        self.assertNotIn("Batch Value", body)

    def test_replayed_undo_response_is_redacted_for_write_only_clients(self):
        tx_id = self.insert("test:undo:redact:replay", merchant="Original Secret")
        updated = svc.update_transactions(
            "undo-redact-replay", [{"id": tx_id, "merchant": "Public Value"}])
        first = svc.undo_operation(updated["operation_id"])
        self.assertEqual(first["items"][0]["old"]["merchant"], "Original Secret")
        mcp_access.include_read_details.set(False)
        replay = svc.undo_operation(updated["operation_id"])
        self.assertTrue(replay["already_undone"], replay)
        self.assertEqual(replay["items"],
                         [{"id": tx_id, "changed_fields": ["merchant"]}])
        self.assertNotIn("Original Secret", json.dumps(replay))

    def test_write_only_delete_undo_hides_tag_names(self):
        tx_id = self.insert("test:undo:redact:delete")
        with core.db_connection() as db:
            ledger_catalog.set_transaction_tags(db, tx_id, ["secret-tag"])
        deleted = svc.delete_record(tx_id, confirm=True)
        mcp_access.include_read_details.set(False)
        undone = svc.undo_operation(deleted["operation_id"])
        self.assertTrue(undone["restored"], undone)
        self.assertNotIn("tags_restored", undone)
        self.assertNotIn("secret-tag", json.dumps(undone))

    # --- ownership and ledger ------------------------------------------

    def test_another_client_cannot_undo_the_operation(self):
        created = svc.create_transactions(
            "undo-ownership", [self.item(merchant="Owned By A")])
        other = mcp_access.token_identity.set("client:other-client")
        try:
            result = svc.undo_operation(created["operation_id"])
        finally:
            mcp_access.token_identity.reset(other)
        self.assertFalse(result["ok"], result)
        self.assertIn("different MCP client", result["error"])
        self.assertIsNotNone(self.row(created["items"][0]["id"]))
        self.assertTrue(svc.undo_operation(created["operation_id"])["ok"])

    def test_operation_from_another_ledger_is_rejected(self):
        created = svc.create_transactions(
            "undo-ledger", [self.item(merchant="Old Ledger")])
        with core.db_connection() as db:
            db.execute("UPDATE ledger_settings SET value='rotated-ledger-id' "
                       "WHERE key='sync_v2_server_id'")
        result = svc.undo_operation(created["operation_id"])
        self.assertFalse(result["ok"], result)
        self.assertIn("different ledger", result["error"])
        self.assertIsNotNone(self.row(created["items"][0]["id"]))

    # --- legacy operations ---------------------------------------------

    def test_legacy_create_batch_can_be_undone_from_its_stored_response(self):
        tx_id = self.insert("test:undo:legacy:create")
        request_id = "legacy-create-operation"
        operation_id = mcp_batch.operation_id_for("create_transactions", request_id)
        response = {"ok": True, "applied": True, "written": 1, "request_id": request_id,
                    "tool": "create_transactions", "idempotent_replay": False,
                    "items": [{"index": 0, "ok": True, "written": True, "id": tx_id}]}
        with core.db_connection() as db:
            db.execute("""INSERT INTO mcp_batch_operations
                (request_id,tool,request_fingerprint,response_json,created_at_ms)
                VALUES(?,?,?,?,?)""",
                (request_id, "create_transactions", "legacy",
                 json.dumps(response), TS))
            mcp_batch.schema(db)
        admin = mcp_access.token_identity.set("admin")
        try:
            result = svc.undo_operation(operation_id)
            replay = svc.undo_operation(operation_id)
        finally:
            mcp_access.token_identity.reset(admin)
        self.assertTrue(result["ok"], result)
        self.assertEqual(result["removed"], 1)
        self.assertIsNone(self.row(tx_id))
        self.assertTrue(replay["already_undone"])

    def test_legacy_update_batch_without_before_values_is_refused(self):
        request_id = "legacy-update-operation"
        operation_id = mcp_batch.operation_id_for("update_transactions", request_id)
        with core.db_connection() as db:
            db.execute("""INSERT INTO mcp_batch_operations
                (request_id,tool,request_fingerprint,response_json,created_at_ms)
                VALUES(?,?,?,?,?)""",
                (request_id, "update_transactions", "legacy",
                 json.dumps({"ok": True, "items": []}), TS))
            mcp_batch.schema(db)
        admin = mcp_access.token_identity.set("admin")
        try:
            result = svc.undo_operation(operation_id)
        finally:
            mcp_access.token_identity.reset(admin)
        self.assertFalse(result["ok"], result)
        self.assertIn("predates undo support", result["error"])

    def test_unknown_operation_and_backup_restore_are_rejected(self):
        self.assertIn("not found",
                      svc.undo_operation("imp_does_not_exist")["error"])
        with core.db_connection() as db:
            db.execute("""INSERT INTO import_operations
                (operation_id,kind,created_at_ms) VALUES('rst_test','backup_restore',?)""",
                (TS,))
        result = svc.undo_operation("rst_test")
        self.assertFalse(result["ok"], result)
        self.assertIn("cannot be undone", result["error"])

    def test_undo_is_registered_as_a_write_tool(self):
        self.assertEqual(mcp_access.TOOL_SCOPES["undo_operation"], "finance:write")
        self.assertIn("undo_operation", mcp_access.WRITE_TOOLS)


if __name__ == "__main__":
    unittest.main()
