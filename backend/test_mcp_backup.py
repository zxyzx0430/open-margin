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

TS = 1791756000000


class MCPBackupTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="openmargin-ac10-")
        self.root = Path(self.tmp.name)
        core.DB = self.root / "transactions.sqlite3"
        core.ADMIN_TOKEN = "test-admin-key-1234567890"
        self.original_backup_dir = backup_snapshot.BACKUP_DIR
        backup_snapshot.BACKUP_DIR = self.root / "backups"
        # Isolate the backup sources to this temp dir. Without this the test
        # picks up whatever wallos/oauth databases another test module left in
        # the shared data dir, so the manifest depends on execution order.
        # The tool builds its source list from config/oauth_support, so those
        # are what must be redirected — patching backup_snapshot alone leaves
        # the real deployment paths in play.
        import config as deployment
        import oauth_support
        self.original_sources = backup_snapshot.SOURCES
        backup_snapshot.SOURCES = {"transactions": core.DB}
        self.original_oauth_db = backup_snapshot.OAUTH_DB
        backup_snapshot.OAUTH_DB = self.root / "no-oauth.sqlite3"
        self.original_wallos_db = deployment.WALLOS_DB
        deployment.WALLOS_DB = self.root / "no-wallos.db"
        self.original_support_oauth_db = oauth_support.OAUTH_DB
        oauth_support.OAUTH_DB = self.root / "no-oauth.sqlite3"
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
        backup_snapshot.SOURCES = self.original_sources
        backup_snapshot.OAUTH_DB = self.original_oauth_db
        import config as deployment
        import oauth_support
        deployment.WALLOS_DB = self.original_wallos_db
        oauth_support.OAUTH_DB = self.original_support_oauth_db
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
        result = svc.export_backup()
        self.assertIn("archive_base64", result, result)
        data = base64.b64decode(result["archive_base64"])
        self.assertEqual(hashlib.sha256(data).hexdigest(), result["sha256"])
        manifest, entries = backup_snapshot.read_archive(data)
        self.assertEqual(manifest["format"], backup_snapshot.ARCHIVE_FORMAT)
        self.assertEqual([item["name"] for item in manifest["databases"]], ["transactions"])
        self.assertEqual(manifest["databases"][0]["ledger"], self.digest())
        self.assertIn("transactions.sqlite3", entries)
        self.assertNotIn("wallos.sqlite3", entries)

    def seed_tag(self, name, color_argb=None, created_at_ms=1000, updated_at_ms=2000):
        with core.db_connection() as db:
            cursor = db.execute(
                """INSERT INTO tags(name,color_argb,created_at_ms,updated_at_ms)
                   VALUES(?,?,?,?)""",
                (name, color_argb, created_at_ms, updated_at_ms))
            return int(cursor.lastrowid)

    def link_tag(self, event_id, tag_id):
        with core.db_connection() as db:
            tx_id = db.execute(
                "SELECT id FROM transactions WHERE event_id=?", (event_id,)).fetchone()[0]
            db.execute("INSERT INTO transaction_tags(tx_id,tag_id) VALUES(?,?)",
                       (tx_id, tag_id))
            return int(tx_id)

    def tag_state(self):
        with core.db_connection() as db:
            tags = [tuple(row) for row in db.execute(
                """SELECT id,name,color_argb,created_at_ms,updated_at_ms
                   FROM tags ORDER BY id""")]
            links = [tuple(row) for row in db.execute(
                "SELECT tx_id,tag_id FROM transaction_tags ORDER BY tx_id,tag_id")]
        return tags, links

    def test_export_and_restore_round_trip_preserves_tags_and_links(self):
        coffee = self.seed_tag("咖啡", color_argb=0xFF123456,
                              created_at_ms=1000, updated_at_ms=2000)
        work = self.seed_tag("工作", created_at_ms=3000, updated_at_ms=4000)
        self.link_tag("backup:0", coffee)
        self.link_tag("backup:0", work)
        self.link_tag("backup:1", coffee)
        expected_tags, expected_links = self.tag_state()

        data, info = self.make_archive()
        manifest, entries = backup_snapshot.read_archive(data)
        snapshot_path = self.root / "snapshot-check.sqlite3"
        snapshot_path.write_bytes(entries["transactions.sqlite3"])
        snapshot = sqlite3.connect(snapshot_path)
        try:
            self.assertEqual(
                [tuple(row) for row in snapshot.execute(
                    """SELECT id,name,color_argb,created_at_ms,updated_at_ms
                       FROM tags ORDER BY id""")],
                expected_tags)
            self.assertEqual(
                [tuple(row) for row in snapshot.execute(
                    "SELECT tx_id,tag_id FROM transaction_tags ORDER BY tx_id,tag_id")],
                expected_links)
        finally:
            snapshot.close()

        # Change the live tag state after the snapshot so a successful restore
        # has to put the backup's catalog and links back.
        with core.db_connection() as db:
            db.execute("DELETE FROM transaction_tags")
            db.execute("UPDATE tags SET name='被改过的标签' WHERE id=?", (coffee,))
            db.execute("INSERT INTO tags(name,created_at_ms,updated_at_ms) VALUES('本地多出',1,2)")

        result = svc.restore_backup(
            base64.b64encode(data).decode(), confirm=True,
            archive_sha256=info["sha256"])

        self.assertTrue(result["restored"], result)
        self.assertEqual(result["tables"]["tags"], 2)
        self.assertEqual(result["tables"]["transaction_tags"], 3)
        self.assertEqual(self.tag_state(), (expected_tags, expected_links))
        self.assertEqual(result["after"], result["backup_ledger"])

    def test_restore_of_an_old_archive_without_tags_succeeds_and_keeps_local_tags(self):
        local_tag = self.seed_tag("本地标签", created_at_ms=500, updated_at_ms=600)
        tx_id = self.link_tag("backup:0", local_tag)
        expected_tags, expected_links = self.tag_state()

        data, info = self.make_archive()
        manifest, entries = backup_snapshot.read_archive(data)

        # A row recorded after that snapshot is tagged; restoring the old
        # archive removes the row, so its link must not break the restore.
        with core.db_connection() as db:
            later = db.execute(
                """INSERT INTO transactions
                   (event_id,timestamp_ms,amount_cents,currency,direction,source,
                    category,merchant,review_status)
                   VALUES('backup:later',?,'500','CNY','EXPENSE','MANUAL','FOOD',
                          'Later','confirmed')""", (TS + 20000,)).lastrowid
            db.execute("INSERT INTO transaction_tags(tx_id,tag_id) VALUES(?,?)",
                       (later, local_tag))

        # Simulate a backup written before tags existed: the same ledger
        # snapshot with the tag tables stripped out.
        legacy_path = self.root / "legacy.sqlite3"
        legacy_path.write_bytes(entries["transactions.sqlite3"])
        legacy = sqlite3.connect(legacy_path)
        legacy.execute("DROP TABLE transaction_tags")
        legacy.execute("DROP TABLE tags")
        legacy.commit()
        legacy.close()
        legacy_bytes = legacy_path.read_bytes()
        manifest["databases"][0]["sha256"] = hashlib.sha256(legacy_bytes).hexdigest()
        manifest["databases"][0]["size_bytes"] = len(legacy_bytes)
        output = io.BytesIO()
        with zipfile.ZipFile(output, "w") as archive:
            archive.writestr("transactions.sqlite3", legacy_bytes)
            archive.writestr("manifest.json", json.dumps(manifest))

        before_transactions = self.digest()
        result = svc.restore_backup(
            base64.b64encode(output.getvalue()).decode(), confirm=True)

        self.assertTrue(result["restored"], result)
        self.assertEqual(result["pruned_tag_links"], 1)
        self.assertNotIn("tags", result["tables"])
        self.assertNotIn("transaction_tags", result["tables"])
        self.assertEqual(result["before"], before_transactions)
        self.assertEqual(result["after"], result["backup_ledger"])
        # The legacy payload carries no tag tables, so nothing may be cleared
        # except the link whose transaction no longer exists.
        self.assertEqual(self.tag_state(), (expected_tags, expected_links))
        self.assertEqual(tx_id, expected_links[0][0])

    def test_restore_without_confirm_is_rejected_and_changes_nothing(self):
        data, info = self.make_archive()
        before = self.digest()
        result = svc.restore_backup(base64.b64encode(data).decode(), confirm=False)
        self.assertFalse(result["restored"])
        self.assertIn("confirm=true", result["error"])
        self.assertEqual(result["error_code"], "CONFIRMATION_REQUIRED")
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

        result = svc.restore_backup(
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
        result = svc.restore_backup(
            base64.b64encode(b"this is not a zip").decode(), confirm=True)
        self.assertFalse(result["restored"])
        self.assertIn("valid zip", result["error"])
        self.assertEqual(result["error_code"], "INVALID_ARGUMENT")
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
        result = svc.restore_backup(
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
        result = svc.restore_backup(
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
