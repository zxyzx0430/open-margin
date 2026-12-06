"""MCP backup export/restore and confirm gating (AC-20261206-10)."""
import base64
import hashlib
import io
import json
import sqlite3
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

import app as core
import backup_snapshot
import import_operations
import mcp_service

TS = 1791756000000


class MCPBackupTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="openmargin-ac10-")
        self.root = Path(self.tmp.name)
        core.DB = self.root / "transactions.sqlite3"
        core.ADMIN_TOKEN = "test-admin-key-1234567890"
        self.original_backup_dir = backup_snapshot.BACKUP_DIR
        backup_snapshot.BACKUP_DIR = self.root / "backups"
        with core.db_connection() as db:
            for index in range(3):
                db.execute("""INSERT INTO transactions
                    (event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant,review_status)
                    VALUES(?,?,?,'CNY','EXPENSE','MANUAL','FOOD',?,'confirmed')""",
                    (f"backup:{index}", TS + index * 1000, 100 + index,
                     f"Shop {index}"))

    def tearDown(self):
        backup_snapshot.BACKUP_DIR = self.original_backup_dir
        self.tmp.cleanup()

    def count(self):
        with core.db_connection() as db:
            return db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0]

    def digest(self):
        return backup_snapshot.ledger_digest(core.DB)

    def make_archive(self):
        path = self.root / "source.zip"
        info = backup_snapshot.create_archive(path, {"transactions": core.DB})
        return path.read_bytes(), info

    def test_read_only_wallos_source_skips_the_optional_lock(self):
        class FakeConnection:
            def __init__(self, message):
                self.message = message
                self.closed = False

            def execute(self, _sql):
                raise sqlite3.OperationalError(self.message)

            def close(self):
                self.closed = True

        readonly = FakeConnection("attempt to write a readonly database")
        with patch.object(backup_snapshot.sqlite3, "connect", return_value=readonly):
            self.assertIsNone(backup_snapshot._lock_source(
                self.root / "wallos.db", "wallos"))
        self.assertTrue(readonly.closed)

        locked = FakeConnection("database is locked")
        with patch.object(backup_snapshot.sqlite3, "connect", return_value=locked):
            with self.assertRaises(sqlite3.OperationalError):
                backup_snapshot._lock_source(self.root / "wallos.db", "wallos")

        finance = FakeConnection("attempt to write a readonly database")
        with patch.object(backup_snapshot.sqlite3, "connect", return_value=finance):
            with self.assertRaises(sqlite3.OperationalError):
                backup_snapshot._lock_source(self.root / "finance.sqlite3", "transactions")

    def test_export_archive_has_manifest_and_ledger_digest(self):
        result = mcp_service.export_backup()
        self.assertIn("archive_base64", result, result)
        data = base64.b64decode(result["archive_base64"])
        self.assertEqual(hashlib.sha256(data).hexdigest(), result["sha256"])
        manifest, entries = backup_snapshot.read_archive(data)
        self.assertEqual(manifest["format"], backup_snapshot.ARCHIVE_FORMAT)
        self.assertEqual([item["name"] for item in manifest["databases"]], ["transactions"])
        self.assertEqual(manifest["databases"][0]["ledger"], self.digest())
        self.assertIn("transactions.sqlite3", entries)
        self.assertNotIn("wallos.sqlite3", entries)

    def test_restore_without_confirm_is_rejected_and_changes_nothing(self):
        data, info = self.make_archive()
        before = self.digest()
        result = mcp_service.restore_backup(base64.b64encode(data).decode(), confirm=False)
        self.assertFalse(result["restored"])
        self.assertIn("confirm=true", result["error"])
        self.assertEqual(self.digest(), before)

    def test_restore_replaces_the_ledger_in_one_transaction(self):
        data, info = self.make_archive()
        expected = info["manifest"]["databases"][0]["ledger"]
        with core.db_connection() as db:
            db.execute("DELETE FROM transactions WHERE event_id='backup:1'")
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES('backup:extra',?,'999','CNY','EXPENSE','MANUAL','OTHER',
                       'Extra','confirmed')""", (TS + 9000,))
        self.assertEqual(self.count(), 3)
        self.assertNotEqual(self.digest(), expected)

        result = mcp_service.restore_backup(
            base64.b64encode(data).decode(), confirm=True,
            archive_sha256=info["sha256"])
        self.assertTrue(result["restored"], result)
        self.assertEqual(result["backup_ledger"], expected)
        self.assertEqual(result["after"], expected)
        self.assertEqual(self.count(), 3)
        self.assertEqual(self.digest(), expected)
        self.assertTrue(Path(result["safety_archive"]).is_file())
        with core.db_connection() as db:
            marker = db.execute("""SELECT value FROM ledger_settings
                WHERE key='restore_requires_new_sync_id'""").fetchone()
            operation = db.execute("""SELECT * FROM import_operations
                WHERE operation_id=?""", (result["operation_id"],)).fetchone()
        self.assertEqual(marker[0], "1")
        self.assertEqual(operation["kind"], "backup_restore")
        # Triggers were recreated: a normal insert still publishes a sync event.
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES('backup:after-restore',?,'1','CNY','EXPENSE','MANUAL','OTHER',
                       'After','confirmed')""", (TS + 10000,))
            journal = db.execute("""SELECT action FROM sync_journal
                WHERE event_id='backup:after-restore'""").fetchone()
        self.assertEqual(journal[0], "upsert")

    def test_corrupt_archive_is_rejected_before_any_write(self):
        before = self.digest()
        result = mcp_service.restore_backup(
            base64.b64encode(b"this is not a zip").decode(), confirm=True)
        self.assertFalse(result["restored"])
        self.assertIn("valid zip", result["error"])
        self.assertEqual(self.digest(), before)

    def test_schema_mismatch_is_rejected_before_any_write(self):
        data, _info = self.make_archive()
        before = self.digest()
        raw = sqlite3.connect(self.root / "bad.sqlite3")
        raw.execute("CREATE TABLE transactions(id INTEGER, event_id TEXT)")
        raw.commit()
        raw.close()
        bad_db = (self.root / "bad.sqlite3").read_bytes()
        manifest = {
            "format": backup_snapshot.ARCHIVE_FORMAT,
            "schema_version": 1,
            "created_at": "2026-12-06T00:00:00+00:00",
            "databases": [{"name": "transactions", "file": "transactions.sqlite3",
                           "sha256": hashlib.sha256(bad_db).hexdigest()}],
        }
        output = io.BytesIO()
        with zipfile.ZipFile(output, "w") as archive:
            archive.writestr("transactions.sqlite3", bad_db)
            archive.writestr("manifest.json", json.dumps(manifest))
        result = mcp_service.restore_backup(
            base64.b64encode(output.getvalue()).decode(), confirm=True)
        self.assertFalse(result["restored"])
        self.assertIn("transactions columns", result["error"])
        self.assertEqual(self.digest(), before)

    def test_constraint_failure_rolls_back_the_whole_restore(self):
        data, _info = self.make_archive()
        before = self.digest()
        manifest, entries = backup_snapshot.read_archive(data)
        broken = self.root / "broken.sqlite3"
        broken.write_bytes(entries["transactions.sqlite3"])
        connection = sqlite3.connect(broken)
        connection.execute("""INSERT INTO tx_subscription_links
            (tx_id,sub_id,cycle_key) VALUES(999999,1,'bogus')""")
        connection.commit()
        connection.close()
        broken_bytes = broken.read_bytes()
        manifest["databases"][0]["sha256"] = hashlib.sha256(broken_bytes).hexdigest()
        manifest["databases"][0]["size_bytes"] = len(broken_bytes)
        output = io.BytesIO()
        with zipfile.ZipFile(output, "w") as archive:
            archive.writestr("transactions.sqlite3", broken_bytes)
            archive.writestr("manifest.json", json.dumps(manifest))
        result = mcp_service.restore_backup(
            base64.b64encode(output.getvalue()).decode(), confirm=True)
        self.assertFalse(result["restored"])
        self.assertIn("foreign keys", result["error"])
        self.assertEqual(self.digest(), before)

    def test_import_operation_records_are_linked(self):
        with core.db_connection() as db:
            operation_id = import_operations.new_operation_id("imp")
            db.execute("BEGIN IMMEDIATE")
            import_operations.create(db, operation_id=operation_id,
                                     kind="transaction_import", created_at_ms=TS,
                                     total_rows=2, written_rows=1)
            import_operations.link(db, operation_id, "transaction", [7])
        with core.db_connection() as db:
            record = import_operations.get(db, operation_id)
        self.assertEqual(record["kind"], "transaction_import")
        self.assertEqual(record["records"], [{"record_kind": "transaction",
                                              "record_id": 7}])


if __name__ == "__main__":
    unittest.main()
