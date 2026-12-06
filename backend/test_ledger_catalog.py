"""v1.49.4 category hierarchy, tags, and migration compatibility.

The fixture is a v1.49.3 ledger: the same `transactions` schema that shipped in
the Android/server pair plus a real journal row. The migration must leave every
ledger field untouched, survive a failed statement without changing the file,
and be a no-op on a second run.
"""
from __future__ import annotations

import hashlib
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path

from fastapi.testclient import TestClient

import app as core
import ledger_catalog
import sync_v2


LEDGER_COLUMNS = (
    "id,event_id,timestamp_ms,amount_cents,currency,direction,source,category,"
    "merchant,review_status,event_time_needs_confirmation"
)

V1493_TRANSACTIONS_SCHEMA = """(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_id TEXT NOT NULL UNIQUE,
    timestamp_ms INTEGER NOT NULL,
    amount_cents INTEGER NOT NULL,
    currency TEXT NOT NULL,
    direction TEXT NOT NULL,
    source TEXT NOT NULL,
    category TEXT NOT NULL,
    merchant TEXT NOT NULL,
    event_time_needs_confirmation INTEGER NOT NULL DEFAULT 0
      CHECK(event_time_needs_confirmation IN (0,1)),
    review_status TEXT NOT NULL DEFAULT 'unverified',
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP)"""


def create_v1493_database(path: Path) -> None:
    """Create the ledger tables and rows a v1.49.3 server leaves on disk."""
    connection = sqlite3.connect(path)
    try:
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA journal_mode=WAL")
        connection.execute("CREATE TABLE transactions " + V1493_TRANSACTIONS_SCHEMA)
        connection.execute("CREATE INDEX tx_timestamp ON transactions(timestamp_ms)")
        connection.execute(
            """CREATE INDEX tx_dedup_lookup
               ON transactions(amount_cents,currency,direction,timestamp_ms)"""
        )
        connection.execute(
            "CREATE TABLE ledger_settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)"
        )
        connection.execute(
            """CREATE TABLE sync_journal(
                 revision INTEGER PRIMARY KEY AUTOINCREMENT,
                 event_id TEXT NOT NULL,
                 action TEXT NOT NULL CHECK(action IN ('upsert','delete')),
                 payload TEXT,
                 changed_at_ms INTEGER NOT NULL)"""
        )
        connection.execute(
            "CREATE INDEX sync_event_latest ON sync_journal(event_id,revision DESC)"
        )
        connection.execute(
            """CREATE TABLE sync_mutations(
                 mutation_id TEXT PRIMARY KEY,
                 event_id TEXT NOT NULL,
                 revision INTEGER NOT NULL,
                 request_hash TEXT)"""
        )
        connection.execute(
            """CREATE TABLE subscription_sync_meta(
                 sync_uuid TEXT PRIMARY KEY,
                 wallos_id INTEGER UNIQUE,
                 payment_channel TEXT NOT NULL DEFAULT '',
                 pending_cancel INTEGER NOT NULL DEFAULT 0,
                 note TEXT NOT NULL DEFAULT '',
                 updated_at_ms INTEGER NOT NULL,
                 deleted_at_ms INTEGER,
                 last_wallos_hash TEXT NOT NULL DEFAULT '')"""
        )
        rows = [
            (
                1,
                "android:old-phone:1",
                1791791400000,
                1230,
                "CNY",
                "EXPENSE",
                "WECHAT",
                "FOOD",
                "Old cafe",
                "unverified",
                0,
            ),
            (
                2,
                "android:old-phone:2",
                1791791500000,
                8800,
                "CNY",
                "EXPENSE",
                "ALIPAY",
                "咖啡",
                "Old roastery",
                "confirmed",
                1,
            ),
            (
                3,
                "android:old-phone:3",
                1791791600000,
                500000,
                "CNY",
                "INCOME",
                "MANUAL",
                "SALARY",
                "Old employer",
                "unverified",
                0,
            ),
        ]
        connection.executemany(
            f"INSERT INTO transactions({LEDGER_COLUMNS}) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            rows,
        )
        payload = {
            "event_id": "android:old-phone:1",
            "timestamp_ms": 1791791400000,
            "amount_cents": 1230,
            "currency": "CNY",
            "direction": "EXPENSE",
            "source": "WECHAT",
            "category": "FOOD",
            "merchant": "Old cafe",
            "review_status": "unverified",
        }
        connection.execute(
            """INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
               VALUES(?,'upsert',?,0)""",
            (payload["event_id"], json.dumps(payload, ensure_ascii=False)),
        )
        connection.execute(
            "INSERT INTO ledger_settings(key,value) VALUES('sync_v2_seeded','1')"
        )
        connection.execute(
            "INSERT INTO ledger_settings(key,value) VALUES('sync_v2_server_id','v1493fixture')"
        )
        connection.commit()
        connection.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    finally:
        connection.close()
    for suffix in ("-wal", "-shm"):
        sidecar = Path(str(path) + suffix)
        if sidecar.exists():
            sidecar.unlink()


def ledger_digest(path: Path) -> str:
    connection = sqlite3.connect(path)
    try:
        connection.row_factory = sqlite3.Row
        rows = [
            dict(row)
            for row in connection.execute(
                f"SELECT {LEDGER_COLUMNS} FROM transactions ORDER BY id"
            )
        ]
    finally:
        connection.close()
    canonical = json.dumps(rows, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def file_sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def catalog_snapshot(path: Path) -> str:
    connection = sqlite3.connect(path)
    try:
        connection.row_factory = sqlite3.Row
        tables = [
            row["name"]
            for row in connection.execute(
                """SELECT name FROM sqlite_master
                   WHERE type='table' AND name IN
                     ('categories','tags','transaction_tags')
                   ORDER BY name"""
            )
        ]
        data = {}
        for table in tables:
            data[table] = [
                dict(row) for row in connection.execute(f"SELECT * FROM {table} ORDER BY 1")
            ]
    finally:
        connection.close()
    canonical = json.dumps(data, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


class LedgerMigrationTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix="pfs-v1494-migration-")
        self.path = Path(self.folder.name) / "finance.sqlite3"
        self.old_db = core.DB
        self.old_token = core.DEVICE_TOKEN
        core.DB = self.path
        core.DEVICE_TOKEN = "synthetic-device-token"
        # The production initializer caches completed paths; this fixture must
        # always go through the real migration.
        core._DB_INITIALIZED.discard(str(self.path.resolve()))

    def tearDown(self):
        core._DB_INITIALIZED.discard(str(self.path.resolve()))
        core.DB = self.old_db
        core.DEVICE_TOKEN = self.old_token
        self.folder.cleanup()

    def test_v1493_ledger_survives_migration_and_second_run_is_idempotent(self):
        create_v1493_database(self.path)
        before = ledger_digest(self.path)

        with core.db_connection():
            pass

        self.assertEqual(before, ledger_digest(self.path))
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM categories").fetchone()[0],
                len(ledger_catalog.CATEGORIES),
            )
            self.assertEqual(
                db.execute("SELECT name FROM categories WHERE id='FOOD'").fetchone()[0],
                "餐饮",
            )
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM transaction_tags").fetchone()[0], 0
            )
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM tags").fetchone()[0], 0
            )

        first_snapshot = catalog_snapshot(self.path)
        with core.db_connection() as db:
            ledger_catalog.schema(db)
        self.assertEqual(first_snapshot, catalog_snapshot(self.path))
        self.assertEqual(before, ledger_digest(self.path))

    def test_failed_migration_rolls_back_earlier_tables_and_keeps_file_bytes(self):
        create_v1493_database(self.path)
        # A view with the target name makes CREATE TABLE IF NOT EXISTS a no-op
        # and the following index fail after categories/tags were created.
        connection = sqlite3.connect(self.path)
        try:
            connection.execute(
                "CREATE VIEW transaction_tags AS SELECT 1 AS tx_id"
            )
            connection.commit()
        finally:
            connection.close()
        before_digest = ledger_digest(self.path)
        before_sha = file_sha(self.path)

        with self.assertRaises(sqlite3.OperationalError):
            with core.db_connection():
                pass

        self.assertEqual(before_sha, file_sha(self.path))
        self.assertEqual(before_digest, ledger_digest(self.path))
        connection = sqlite3.connect(self.path)
        try:
            self.assertIsNone(
                connection.execute(
                    "SELECT 1 FROM sqlite_master WHERE name='categories' AND type='table'"
                ).fetchone()
            )
            self.assertIsNone(
                connection.execute(
                    "SELECT 1 FROM sqlite_master WHERE name='tags' AND type='table'"
                ).fetchone()
            )
            self.assertIsNotNone(
                connection.execute(
                    "SELECT 1 FROM sqlite_master WHERE name='transaction_tags' AND type='view'"
                ).fetchone()
            )
        finally:
            connection.close()

        connection = sqlite3.connect(self.path)
        try:
            connection.execute("DROP VIEW transaction_tags")
            connection.commit()
        finally:
            connection.close()
        with core.db_connection():
            pass
        self.assertEqual(before_digest, ledger_digest(self.path))
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM categories").fetchone()[0],
                len(ledger_catalog.CATEGORIES),
            )

    def test_direct_migration_is_atomic_outside_the_initializer(self):
        """The schema function itself is safe on a v1.49.3 file + injected view."""
        create_v1493_database(self.path)
        connection = sqlite3.connect(self.path)
        try:
            connection.execute(
                "CREATE VIEW transaction_tags AS SELECT 1 AS tx_id"
            )
            connection.commit()
        finally:
            connection.close()
        before_sha = file_sha(self.path)
        connection = sqlite3.connect(self.path, isolation_level=None)
        connection.row_factory = sqlite3.Row
        try:
            connection.execute("BEGIN IMMEDIATE")
            with self.assertRaises(sqlite3.OperationalError):
                ledger_catalog.schema(connection)
            connection.execute("ROLLBACK")
        finally:
            connection.close()
        self.assertEqual(before_sha, file_sha(self.path))


class SyncCatalogCompatibilityTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix="pfs-v1494-sync-")
        self.old_db = core.DB
        self.old_token = core.DEVICE_TOKEN
        self.path = Path(self.folder.name) / "finance.sqlite3"
        core.DB = self.path
        core.DEVICE_TOKEN = "synthetic-device-token"
        core._DB_INITIALIZED.discard(str(self.path.resolve()))
        self.client = TestClient(core.app)
        self.headers = {"X-Device-Token": "synthetic-device-token"}
        self.event = {
            "event_id": "android:new-phone:1",
            "timestamp_ms": 1791791400000,
            "amount_cents": 1230,
            "currency": "CNY",
            "direction": "EXPENSE",
            "source": "WECHAT",
            "category": "FOOD",
            "merchant": "Demo cafe",
        }

    def tearDown(self):
        self.client.close()
        core._DB_INITIALIZED.discard(str(self.path.resolve()))
        core.DB = self.old_db
        core.DEVICE_TOKEN = self.old_token
        self.folder.cleanup()

    def record(self, **overrides):
        record = {key: value for key, value in self.event.items() if key != "event_id"}
        record.update(overrides)
        return record

    def push(self, mutation_id, record=None, revision=0, event_id=None):
        operation = {
            "mutation_id": mutation_id,
            "event_id": event_id or self.event["event_id"],
            "base_revision": revision,
            "action": "upsert",
            "record": record if record is not None else self.record(),
        }
        response = self.client.post(
            f"/api/v2/sync/push",
            json={"operations": [operation]},
            headers=self.headers,
        )
        self.assertEqual(response.status_code, 200, response.text)
        return response.json()["results"][0]

    def changes(self, since=0):
        response = self.client.get(
            "/api/v2/sync/changes",
            params={"since": since, "limit": 100},
            headers=self.headers,
        )
        self.assertEqual(response.status_code, 200, response.text)
        return response.json()

    def latest_record(self):
        items = self.changes()["items"]
        return items[-1]["record"]

    def test_category_parent_change_reaches_devices_that_already_synced(self):
        """A parent-only edit must create a journal revision for every row.

        Without this, a device that already consumed the current head would
        never learn the new hierarchy: the transaction update changes no
        business field and no tag, so the ordinary journal trigger stays
        silent.
        """
        parent = "餐饮父类"
        first = self.push(
            "parent-seed-0001",
            self.record(category="咖啡", category_parent_id=parent),
        )
        self.push(
            "parent-seed-0002",
            self.record(category="咖啡", category_parent_id=parent),
            event_id="android:new-phone:2",
        )
        head = self.changes()["head_revision"]

        applied = self.push(
            "parent-move-0001",
            self.record(category="咖啡", category_parent_id="饮品父类"),
            revision=first["revision"],
        )
        self.assertEqual(applied["status"], "applied")

        moved = self.changes(since=head)
        self.assertEqual(
            {"android:new-phone:1", "android:new-phone:2"},
            {item["event_id"] for item in moved["items"]},
        )
        for item in moved["items"]:
            self.assertEqual("饮品父类", item["record"]["category_parent_id"])

        # Repeating the same parent must not mint another revision.
        head_after_move = self.changes()["head_revision"]
        self.push(
            "parent-move-0002",
            self.record(category="咖啡", category_parent_id="饮品父类"),
            revision=applied["revision"],
        )
        self.assertEqual(head_after_move, self.changes()["head_revision"])

    def test_old_client_payload_reads_back_with_optional_fields(self):
        applied = self.push("legacy-record-0001")
        self.assertEqual(applied["status"], "applied")
        record = self.latest_record()
        self.assertEqual(record["category"], "FOOD")
        self.assertEqual(record["tags"], [])
        self.assertIsNone(record["category_parent_id"])

    def test_unknown_category_parent_is_omitted_until_this_ledger_knows_it(self):
        """A custom category that predates the catalog must not send null.

        Null would mean "explicitly top level" to a new client and could erase
        a hierarchy the phone set locally before its first push.
        """
        with core.db_connection() as db:
            db.execute(
                """INSERT INTO transactions(
                     event_id,timestamp_ms,amount_cents,currency,direction,source,
                     category,merchant)
                   VALUES('android:old-phone:9',1791791700000,990,'CNY','EXPENSE',
                          'MANUAL','旧自定义','Old shop')"""
            )
        items = self.changes()["items"]
        record = items[-1]["record"]
        self.assertEqual(record["category"], "旧自定义")
        self.assertEqual(record["tags"], [])
        self.assertNotIn("category_parent_id", record)

        child = self.push(
            "unknown-category-parent-02",
            self.record(category="旧自定义", category_parent_id="FOOD"),
            revision=items[-1]["revision"],
            event_id="android:old-phone:9",
        )
        self.assertEqual(child["status"], "applied")
        self.assertEqual(self.latest_record()["category_parent_id"], "FOOD")

        promoted = self.push(
            "unknown-category-parent-03",
            self.record(category="旧自定义", category_parent_id=None),
            revision=child["revision"],
            event_id="android:old-phone:9",
        )
        self.assertEqual(promoted["status"], "applied")
        self.assertIn("category_parent_id", self.latest_record())
        self.assertIsNone(self.latest_record()["category_parent_id"])

    def test_tags_round_trip_and_old_client_update_preserves_them(self):
        applied = self.push(
            "tag-record-create-01",
            self.record(tags=["旅行", "出差"]),
        )
        revision = applied["revision"]
        record = self.latest_record()
        self.assertEqual(sorted(record["tags"]), ["出差", "旅行"])
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM transaction_tags").fetchone()[0], 2
            )

        # A v1.49.3 client omits both new fields. Its update must not clear tags.
        legacy_update = self.push(
            "legacy-record-update-02",
            self.record(merchant="Renamed cafe"),
            revision=revision,
        )
        self.assertEqual(legacy_update["status"], "applied")
        self.assertEqual(sorted(self.latest_record()["tags"]), ["出差", "旅行"])

        one_tag = self.push(
            "tag-record-update-03",
            self.record(tags=["旅行"]),
            revision=legacy_update["revision"],
        )
        self.assertEqual(one_tag["status"], "applied")
        self.assertEqual(self.latest_record()["tags"], ["旅行"])

        cleared = self.push(
            "tag-record-update-04",
            self.record(tags=[]),
            revision=one_tag["revision"],
        )
        self.assertEqual(cleared["status"], "applied")
        self.assertEqual(self.latest_record()["tags"], [])

    def test_tags_do_not_change_category_totals(self):
        self.push("tag-total-create-01", self.record(tags=["旅行"]))
        with core.db_connection() as db:
            before_rows = [
                dict(row)
                for row in db.execute(
                    """SELECT currency,direction,category,COUNT(*) AS tx_count,
                              SUM(amount_cents) AS total_cents
                       FROM transactions
                       GROUP BY currency,direction,category
                       ORDER BY currency,direction,category"""
                )
            ]
        self.push(
            "tag-total-update-02",
            self.record(tags=["旅行", "装修"]),
            revision=self.latest_record_revision(),
        )
        with core.db_connection() as db:
            after_rows = [
                dict(row)
                for row in db.execute(
                    """SELECT currency,direction,category,COUNT(*) AS tx_count,
                              SUM(amount_cents) AS total_cents
                       FROM transactions
                       GROUP BY currency,direction,category
                       ORDER BY currency,direction,category"""
                )
            ]
        self.assertEqual(before_rows, after_rows)

    def latest_record_revision(self):
        items = self.changes()["items"]
        return items[-1]["revision"]

    def test_two_level_category_parent_round_trip_and_grandchild_rejected(self):
        child = self.push(
            "category-child-01",
            self.record(category="咖啡", category_parent_id="FOOD"),
        )
        self.assertEqual(child["status"], "applied")
        record = self.latest_record()
        self.assertEqual(record["category"], "咖啡")
        self.assertEqual(record["category_parent_id"], "FOOD")
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT parent_id FROM categories WHERE id='咖啡'").fetchone()[0],
                "FOOD",
            )

        with core.db_connection() as db:
            count_before = db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0]
        grandchild = self.client.post(
            "/api/v2/sync/push",
            json={
                "operations": [
                    {
                        "mutation_id": "category-grandchild-02",
                        "event_id": "android:new-phone:2",
                        "base_revision": 0,
                        "action": "upsert",
                        "record": self.record(
                            category="拿铁", category_parent_id="咖啡"
                        ),
                    }
                ]
            },
            headers=self.headers,
        )
        self.assertEqual(grandchild.status_code, 422, grandchild.text)
        with core.db_connection() as db:
            self.assertEqual(
                count_before, db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0]
            )

        builtin_child = self.client.post(
            "/api/v2/sync/push",
            json={
                "operations": [
                    {
                        "mutation_id": "category-builtin-child-03",
                        "event_id": "android:new-phone:3",
                        "base_revision": 0,
                        "action": "upsert",
                        "record": self.record(
                            category="FOOD", category_parent_id="咖啡"
                        ),
                    }
                ]
            },
            headers=self.headers,
        )
        self.assertEqual(builtin_child.status_code, 422, builtin_child.text)

    def test_v1_upload_and_tombstone_keep_tag_links_consistent(self):
        applied = self.push(
            "tag-lifecycle-create-01", self.record(tags=["旅行"])
        )
        response = self.client.post(
            "/api/v1/transactions/batch",
            json={"events": [self.event]},
            headers=self.headers,
        )
        self.assertEqual(response.status_code, 200, response.text)
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM transaction_tags").fetchone()[0], 1
            )
        deletion = self.client.post(
            "/api/v2/sync/push",
            json={
                "operations": [
                    {
                        "mutation_id": "tag-lifecycle-delete-02",
                        "event_id": self.event["event_id"],
                        "base_revision": applied["revision"],
                        "action": "delete",
                    }
                ]
            },
            headers=self.headers,
        )
        self.assertEqual(deletion.status_code, 200, deletion.text)
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM transaction_tags").fetchone()[0], 0
            )
            # Deleting a link is not deleting the tag itself.
            self.assertEqual(db.execute("SELECT COUNT(*) FROM tags").fetchone()[0], 1)

    def test_old_mutation_hash_formula_is_unchanged(self):
        legacy_record = {**self.record(), "review_status": None}
        operation = {
            "mutation_id": "legacy-hash-0001",
            "event_id": self.event["event_id"],
            "base_revision": 0,
            "action": "upsert",
            "record": legacy_record,
        }
        parsed = sync_v2.Mutation(**operation)
        canonical = json.dumps(
            operation, sort_keys=True, separators=(",", ":"), ensure_ascii=False
        )
        self.assertEqual(
            sync_v2.mutation_hash(parsed),
            hashlib.sha256(canonical.encode("utf-8")).hexdigest(),
        )
        # Explicit new fields are part of the request identity.
        with_tags = sync_v2.Mutation(
            **{**operation, "record": {**legacy_record, "tags": ["旅行"]}}
        )
        self.assertNotEqual(sync_v2.mutation_hash(parsed), sync_v2.mutation_hash(with_tags))


class CatalogCrudTests(unittest.TestCase):
    """MCP-facing category CRUD reuses the chain-1 hierarchy rules."""

    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix="pfs-catalog-crud-")
        self.old_db = core.DB
        self.path = Path(self.folder.name) / "finance.sqlite3"
        core.DB = self.path
        core._DB_INITIALIZED.discard(str(self.path.resolve()))

    def tearDown(self):
        core._DB_INITIALIZED.discard(str(self.path.resolve()))
        core.DB = self.old_db
        self.folder.cleanup()

    def test_create_rename_hide_restore_delete_moves_references(self):
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            created = ledger_catalog.create_category(db, "饮品")
            self.assertTrue(created["category"]["builtin"] is False)
            child = ledger_catalog.create_category(db, "咖啡", parent_id="饮品")
            self.assertEqual(child["category"]["parent_id"], "饮品")
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "two levels"):
                ledger_catalog.create_category(db, "拿铁", parent_id="咖啡")
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "already exists"):
                ledger_catalog.create_category(db, "咖啡")
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "reserved"):
                ledger_catalog.create_category(db, "FOOD")

            # Renaming a parent keeps its key, so children still resolve.
            parent_renamed = ledger_catalog.rename_category(db, "饮品", "饮品酒水")
            self.assertEqual(parent_renamed["category"]["id"], "饮品")
            self.assertEqual(ledger_catalog.category_parent_id(db, "咖啡"), "饮品")
            self.assertEqual(ledger_catalog.find_category(db, "饮品酒水")["id"], "饮品")

            # Built-ins may be parents; hiding one with an active child would
            # leave that child pointing at an invisible parent, so it is
            # refused just like deleting a parent with children.
            ledger_catalog.create_category(db, "外卖", parent_id="FOOD")
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "child"):
                ledger_catalog.hide_category(db, "FOOD")

            renamed = ledger_catalog.rename_category(db, "咖啡", "咖啡饮品")
            self.assertTrue(renamed["renamed"])
            # The key is stable; only the display name changes, so existing
            # transaction category strings keep resolving to this row.
            self.assertEqual(renamed["category"]["id"], "咖啡")
            self.assertEqual(renamed["category"]["name"], "咖啡饮品")
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "built-in"):
                ledger_catalog.rename_category(db, "FOOD", "Food")

            # Custom categories can be hidden temporarily too; the key and
            # historical rows stay untouched.
            custom_hidden = ledger_catalog.hide_category(db, "咖啡")
            self.assertTrue(custom_hidden["hidden"])
            self.assertTrue(custom_hidden["category"]["hidden"])
            self.assertTrue(ledger_catalog.restore_category(db, "咖啡")["restored"])

            hidden = ledger_catalog.hide_category(db, "ENTERTAINMENT")
            self.assertTrue(hidden["hidden"])
            again = ledger_catalog.hide_category(db, "ENTERTAINMENT")
            self.assertTrue(again["already_hidden"])
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "reserved"):
                ledger_catalog.hide_category(db, "OTHER")
            restored = ledger_catalog.restore_category(db, "ENTERTAINMENT")
            self.assertTrue(restored["restored"])

            tx_id = db.execute(
                """INSERT INTO transactions
                   (event_id,timestamp_ms,amount_cents,currency,direction,source,
                    category,merchant,review_status)
                   VALUES(?,?,?,?,?,?,?,?,?)""",
                ("test:catalog-crud", 1791756000000, 1000, "CNY", "EXPENSE",
                 "MANUAL", "咖啡", "synthetic cafe", "confirmed"),
            ).lastrowid
            db.execute(
                """INSERT INTO transaction_splits
                   (transaction_id,category,amount_cents) VALUES(?,?,?)""",
                (tx_id, "咖啡", 400),
            )
            db.execute(
                "INSERT INTO merchant_rules(needle,category) VALUES(?,?)",
                ("synthetic cafe", "咖啡"),
            )
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "child"):
                ledger_catalog.delete_category(db, "饮品", "OTHER")
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "built-in"):
                ledger_catalog.delete_category(db, "FOOD", "OTHER")
            deleted = ledger_catalog.delete_category(db, "咖啡", "OTHER")
            self.assertEqual(deleted["reassigned_transactions"], 1)
            self.assertEqual(deleted["reassigned_splits"], 1)
            self.assertEqual(deleted["reassigned_merchant_rules"], 1)
            self.assertEqual(
                db.execute(
                    "SELECT category FROM transactions WHERE id=?", (tx_id,)
                ).fetchone()[0],
                "OTHER",
            )
            self.assertIsNotNone(
                db.execute(
                    "SELECT deleted_at_ms FROM categories WHERE id='咖啡'"
                ).fetchone()[0]
            )
            self.assertIsNone(ledger_catalog.find_category(db, "咖啡"))

            # Re-creating a deleted custom category revives its row instead of
            # leaving two definitions with the same key.
            revived = ledger_catalog.create_category(db, "咖啡")
            self.assertTrue(revived["created"])
            self.assertIsNotNone(ledger_catalog.find_category(db, "咖啡"))
            count = db.execute(
                "SELECT COUNT(*) FROM categories WHERE id='咖啡'"
            ).fetchone()[0]
            self.assertEqual(count, 1)

    def test_writable_category_key_resolves_only_existing_definitions(self):
        """Write paths accept keys, labels and custom names but never invent one."""
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.create_category(db, "饮品")
            ledger_catalog.create_category(db, "咖啡", parent_id="饮品")
            ledger_catalog.rename_category(db, "咖啡", "咖啡饮品")

            # Custom categories resolve by stable key or current display name;
            # children and parents are both ordinary writable categories.
            self.assertEqual(ledger_catalog.writable_category_key(db, "咖啡"), "咖啡")
            self.assertEqual(
                ledger_catalog.writable_category_key(db, "咖啡饮品"), "咖啡")
            self.assertEqual(ledger_catalog.writable_category_key(db, "饮品"), "饮品")
            # Built-ins resolve by key or seeded label to the stable key.
            self.assertEqual(ledger_catalog.writable_category_key(db, "FOOD"), "FOOD")
            self.assertEqual(ledger_catalog.writable_category_key(db, "餐饮"), "FOOD")

            with self.assertRaisesRegex(
                    ledger_catalog.CatalogError, "unknown category"):
                ledger_catalog.writable_category_key(db, "NOT_A_CATEGORY")

            # Hiding only removes a category from the default picker list; an
            # edit that round-trips an existing row's category still resolves.
            ledger_catalog.hide_category(db, "咖啡")
            self.assertEqual(
                ledger_catalog.writable_category_key(db, "咖啡饮品"), "咖啡")

            # A deleted (tombstoned) definition is no longer writable.
            ledger_catalog.delete_category(db, "咖啡", "OTHER")
            with self.assertRaisesRegex(
                    ledger_catalog.CatalogError, "unknown category"):
                ledger_catalog.writable_category_key(db, "咖啡饮品")

    def test_delete_to_transfer_rejects_refund_linked_transactions(self):
        """Category deletion must not bypass the refund/transfer guard.

        prepare_edit and sync_v2.push require unlinking a refund before a
        transaction is reclassified as TRANSFER; reassignment into TRANSFER
        has to enforce the same rule, while normal targets stay allowed.
        """
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.create_category(db, "咖啡")

            def add_transaction(event_id, category, review_status="confirmed"):
                return db.execute(
                    """INSERT INTO transactions
                       (event_id,timestamp_ms,amount_cents,currency,direction,source,
                        category,merchant,review_status)
                       VALUES(?,?,?,?,?,?,?,?,?)""",
                    (event_id, 1791756000000, 1000, "CNY", "EXPENSE",
                     "MANUAL", category, "synthetic cafe", review_status),
                ).lastrowid

            original = add_transaction("test:catalog-crud:refund:original", "咖啡")
            refund = add_transaction(
                "test:catalog-crud:refund:refund", "OTHER", "refund")
            db.execute(
                """INSERT INTO refund_links(refund_tx_id,original_tx_id,amount_cents)
                   VALUES(?,?,?)""",
                (refund, original, 300),
            )
            with self.assertRaisesRegex(ledger_catalog.CatalogError, "refund"):
                ledger_catalog.delete_category(db, "咖啡", "TRANSFER")
            self.assertEqual(
                db.execute("SELECT category FROM transactions WHERE id=?",
                           (original,)).fetchone()[0],
                "咖啡",
            )
            self.assertIsNotNone(ledger_catalog.find_category(db, "咖啡"))

            # A normal target is still allowed with the refund link in place.
            moved = ledger_catalog.delete_category(db, "咖啡", "OTHER")
            self.assertEqual(moved["reassigned_transactions"], 1)
            self.assertEqual(
                db.execute("SELECT category FROM transactions WHERE id=?",
                           (original,)).fetchone()[0],
                "OTHER",
            )

            # Without a refund link, TRANSFER remains a legal target, matching
            # the editor's rule for ordinary transactions.
            ledger_catalog.create_category(db, "咖啡")
            plain = add_transaction("test:catalog-crud:plain", "咖啡")
            moved_to_transfer = ledger_catalog.delete_category(db, "咖啡", "TRANSFER")
            self.assertEqual(moved_to_transfer["reassigned_transactions"], 1)
            self.assertEqual(
                db.execute("SELECT category FROM transactions WHERE id=?",
                           (plain,)).fetchone()[0],
                "TRANSFER",
            )


if __name__ == "__main__":
    unittest.main()
