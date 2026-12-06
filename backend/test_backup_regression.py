"""Regression tests for online/atomic finance and Wallos SQLite backups."""
from datetime import datetime,timezone,timedelta
import importlib.util
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor, TimeoutError as FutureTimeout
from testutil import connect as sqlite_connect
from pathlib import Path
from unittest.mock import patch

BACKUP_CODE=Path(__file__).parent.parent/"deploy/backup.py"
spec=importlib.util.spec_from_file_location("finance_deploy_backup",BACKUP_CODE)
backup=importlib.util.module_from_spec(spec)
spec.loader.exec_module(backup)

class BackupRegressionTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.root=Path(self.tmp.name)
    def tearDown(self):
        self.tmp.cleanup()
    def test_container_layout_imports_the_shared_snapshot_module(self):
        """compose mounts backup.py and backup_snapshot.py side by side."""
        scripts=self.root/"scripts"
        scripts.mkdir()
        shutil.copy2(BACKUP_CODE,scripts/"backup.py")
        shutil.copy2(BACKUP_CODE.parent.parent/"backend/backup_snapshot.py",
                     scripts/"backup_snapshot.py")
        result=subprocess.run([sys.executable,str(scripts/"backup.py"),"--help"],
                              cwd=self.root,capture_output=True,text=True)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertIn("usage",result.stdout.lower())
    def test_snapshot_integrity_and_missing_source(self):
        src=self.root/"finance.sqlite3"
        out=self.root/"archive.sqlite3"
        with sqlite_connect(src) as c:
            c.execute("CREATE TABLE items(id INTEGER PRIMARY KEY, name TEXT)")
            c.execute("INSERT INTO items(name) VALUES ('a real transaction')")
        backup.snapshot_one(src,out)
        with sqlite_connect(out) as c:
            self.assertEqual(c.execute("SELECT count(*) FROM items").fetchone()[0],1)
            self.assertEqual(c.execute("PRAGMA integrity_check").fetchone()[0],"ok")
        with self.assertRaises(FileNotFoundError):
            backup.snapshot_one(self.root/"missing.sqlite3",self.root/"never.sqlite3")
        self.assertFalse((self.root/"never.sqlite3").exists())
    def test_optional_oauth_snapshot_is_included_after_initialization(self):
        original_oauth=backup.OAUTH_DB
        original_sources=backup.SOURCES
        original_backups=backup.BACKUPS
        try:
            finance=self.root/"finance.sqlite3"
            wallos=self.root/"wallos.db"
            oauth=self.root/"oauth.sqlite3"
            for path in (finance,wallos):
                with sqlite_connect(path) as db:
                    db.execute("CREATE TABLE fixture(value TEXT)")
            backup.OAUTH_DB=oauth
            backup.SOURCES={"transactions":finance,"wallos":wallos}
            backup.BACKUPS=self.root/"backups"
            self.assertNotIn("oauth",backup.sources_for_backup())
            backup.run()
            self.assertEqual(len(list(backup.BACKUPS.glob("snapshot-*/*.sqlite3"))),2)
            with sqlite_connect(oauth) as db:
                db.execute("CREATE TABLE grants(token TEXT)")
                db.execute("INSERT INTO grants VALUES ('synthetic-grant')")
            self.assertIn("oauth",backup.sources_for_backup())
            backup.run()
            snapshots=list(backup.BACKUPS.glob("snapshot-*/oauth.sqlite3"))
            self.assertEqual(len(snapshots),1)
            with sqlite_connect(snapshots[0]) as db:
                self.assertEqual(db.execute("SELECT token FROM grants").fetchone()[0],"synthetic-grant")
        finally:
            backup.OAUTH_DB=original_oauth
            backup.SOURCES=original_sources
            backup.BACKUPS=original_backups

    def test_wal_mode_backup_is_standalone_without_orphan_sidecars(self):
        # Real finance.sqlite3 uses WAL; never touch any live data in tests.
        src=self.root/"synthetic-live-wal.sqlite3"
        dest=self.root/"wal-archive.sqlite3"
        with sqlite_connect(src) as live:
            self.assertEqual(live.execute("PRAGMA journal_mode=WAL").fetchone()[0],"wal")
            live.execute("CREATE TABLE expense(id INTEGER PRIMARY KEY, cents INTEGER)")
            live.execute("INSERT INTO expense(cents) VALUES(1886)")
        backup.snapshot_one(src,dest)
        self.assertEqual({p.name for p in self.root.glob("wal-archive.sqlite3*")},
                         {"wal-archive.sqlite3"})
        with sqlite_connect(f"file:{dest}?mode=ro&immutable=1",uri=True) as restored:
            self.assertEqual(restored.execute("PRAGMA journal_mode").fetchone()[0],"delete")
            self.assertEqual(restored.execute("SELECT cents FROM expense").fetchone()[0],1886)
            self.assertEqual(restored.execute("PRAGMA integrity_check").fetchone()[0],"ok")
        with sqlite_connect(src) as original:
            self.assertEqual(original.execute("PRAGMA journal_mode").fetchone()[0],"wal")

    def test_30_day_retention_keeps_daily_sets(self):
        now=datetime.now(timezone.utc)
        for days,minute in [(0,0),(0,1),(0,2),(0,3),(1,0),(3,0),(31,0)]:
            stamp=(now-timedelta(days=days)).strftime("%Y%m%d")+"-"+f"{minute:06d}"
            (self.root/f"wallos-{stamp}.sqlite3").write_bytes(b"x")
        backup.retention("wallos",now,self.root)
        dates={p.name.split("-")[1] for p in self.root.glob("wallos-*.sqlite3")}
        self.assertIn((now-timedelta(days=3)).strftime("%Y%m%d"),dates)
        self.assertNotIn((now-timedelta(days=31)).strftime("%Y%m%d"),dates)

    def test_failed_backup_preserves_a_completed_set_and_marks_its_copy_only(self):
        finance = self.root / "finance.sqlite3"
        wallos = self.root / "wallos.db"
        with sqlite_connect(finance) as db:
            db.execute("CREATE TABLE ledger_settings(key TEXT PRIMARY KEY, value TEXT)")
        with sqlite_connect(wallos) as db:
            db.execute("CREATE TABLE open_margin_calendar_feeds(owner_id INTEGER, token_hash TEXT)")
            db.execute("INSERT INTO open_margin_calendar_feeds VALUES(1,'synthetic_hash')")
        folder = self.root / "backups"
        with patch.multiple(backup, SOURCES={"transactions": finance, "wallos": wallos},
                            OAUTH_DB=self.root / "missing-oauth.sqlite3", BACKUPS=folder):
            backup.run()
            completed, = folder.glob("snapshot-*")
            snapshot = backup.snapshot_one

            def fail_second(src, dest, **kwargs):
                if src == wallos:
                    raise RuntimeError("synthetic snapshot failure")
                return snapshot(src, dest, **kwargs)

            with patch.object(backup, "snapshot_one", side_effect=fail_second):
                with self.assertRaisesRegex(RuntimeError, "synthetic snapshot failure"):
                    backup.run()
            self.assertEqual(list(folder.iterdir()), [completed])
            key = "SELECT value FROM ledger_settings WHERE key='restore_requires_new_sync_id'"
            with sqlite_connect(completed / "transactions.sqlite3") as restored:
                self.assertEqual(restored.execute(key).fetchone(), ("1",))
            with sqlite_connect(finance) as original:
                self.assertIsNone(original.execute(key).fetchone())
            with sqlite_connect(completed / "wallos.sqlite3") as restored:
                self.assertEqual(restored.execute("SELECT count(*) FROM open_margin_calendar_feeds").fetchone(), (0,))
            with sqlite_connect(wallos) as original:
                self.assertEqual(original.execute("SELECT count(*) FROM open_margin_calendar_feeds").fetchone(), (1,))

    def test_backup_waits_for_subscription_write_to_finish(self):
        finance = self.root / "finance.sqlite3"
        wallos = self.root / "wallos.db"
        gate = finance.with_suffix(".subscription-operations.sqlite3")
        folder = self.root / "backups"
        for database in (finance, wallos):
            with sqlite_connect(database) as db:
                db.execute("CREATE TABLE fixture(value TEXT)")
        with patch.multiple(backup, SOURCES={"transactions": finance, "wallos": wallos},
                            OAUTH_DB=self.root / "missing.sqlite3", BACKUPS=folder):
            with ThreadPoolExecutor(max_workers=1) as executor, sqlite_connect(gate) as writer:
                writer.execute("BEGIN IMMEDIATE")
                task = executor.submit(backup.run)
                with self.assertRaises(FutureTimeout):
                    task.result(timeout=0.25)
                self.assertFalse(list(folder.glob("snapshot-*")))
                writer.rollback()
                task.result(timeout=5)
        self.assertEqual(len(list(folder.glob("snapshot-*/manifest.json"))), 1)

if __name__=="__main__":
    unittest.main()
