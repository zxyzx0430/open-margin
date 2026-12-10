"""Phase 1 catalog sync: snapshot, revisioned push, migration, old clients."""
from __future__ import annotations

import json
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

import app as core
import ledger_catalog
from test_ledger_catalog import (
    catalog_snapshot,
    create_v1493_database,
    file_sha,
    ledger_digest,
)


class CatalogSyncTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix="pfs-catalog-sync-")
        self.old_db = core.DB
        self.old_token = core.DEVICE_TOKEN
        self.path = Path(self.folder.name) / "finance.sqlite3"
        core.DB = self.path
        core.DEVICE_TOKEN = "synthetic-device-token"
        core._DB_INITIALIZED.discard(str(self.path.resolve()))
        self.client = TestClient(core.app)
        self.headers = {"X-Device-Token": "synthetic-device-token"}
        self.catalog_path = "/api/v2/sync/catalog"
        self.sync_path = "/api/v2/sync"

    def tearDown(self):
        self.client.close()
        core._DB_INITIALIZED.discard(str(self.path.resolve()))
        core.DB = self.old_db
        core.DEVICE_TOKEN = self.old_token
        self.folder.cleanup()

    # -- helpers ---------------------------------------------------------

    def snapshot(self, **params):
        response = self.client.get(
            self.catalog_path, params=params, headers=self.headers
        )
        self.assertEqual(response.status_code, 200, response.text)
        return response.json()

    def catalog_push(self, operations, expected=200):
        response = self.client.post(
            f"{self.catalog_path}/push",
            json={"protocol": 1, "operations": operations},
            headers=self.headers,
        )
        self.assertEqual(response.status_code, expected, response.text)
        return response.json() if expected == 200 else response

    def op(self, mutation_id, entity, key, action="upsert", **fields):
        operation = {
            "mutation_id": mutation_id,
            "entity": entity,
            "key": key,
            "action": action,
            "base_revision": fields.pop("base_revision", 0),
        }
        for name in ("base", "patch", "create", "reassign_to"):
            if name in fields:
                operation[name] = fields.pop(name)
        self.assertEqual(fields, {}, f"unexpected op fields: {fields}")
        return operation

    def create_category(self, key, mutation_id, *, name=None, parent_key=None,
                        icon_key=None, color_argb=None):
        create = {"name": name or key}
        if parent_key is not None:
            create["parent_key"] = parent_key
        if icon_key is not None:
            create["icon_key"] = icon_key
        if color_argb is not None:
            create["color_argb"] = color_argb
        return self.catalog_push([self.op(
            mutation_id, "category", key, create=create
        )])["results"][0]

    def category(self, key):
        for row in self.snapshot()["categories"]:
            if row["key"] == key:
                return row
        return None

    def tag(self, key):
        for row in self.snapshot()["tags"]:
            if row["key"] == key:
                return row
        return None

    def base_of(self, row):
        return {
            "name": row["name"],
            "icon_key": row["icon_key"],
            "color_argb": row["color_argb"],
            "parent_key": row["parent_key"],
            "hidden": row["hidden"],
        }

    def sync_push(self, mutation_id, event_id, record, revision=0, **options):
        response = self.client.post(
            f"{self.sync_path}/push",
            json={"operations": [{
                "mutation_id": mutation_id,
                "event_id": event_id,
                "base_revision": revision,
                "action": "upsert",
                "record": record,
            }], **options},
            headers=self.headers,
        )
        return response

    def changes(self, since=0):
        response = self.client.get(
            f"{self.sync_path}/changes",
            params={"since": since, "limit": 100},
            headers=self.headers,
        )
        self.assertEqual(response.status_code, 200, response.text)
        return response.json()

    def record(self, **overrides):
        record = {
            "timestamp_ms": 1791791400000,
            "amount_cents": 1230,
            "currency": "CNY",
            "direction": "EXPENSE",
            "source": "WECHAT",
            "category": "FOOD",
            "merchant": "Demo cafe",
        }
        record.update(overrides)
        return record

    # -- pull ------------------------------------------------------------

    def test_empty_catalog_snapshot_and_authentication(self):
        self.assertEqual(
            self.client.get(self.catalog_path).status_code, 401
        )
        self.assertEqual(
            self.client.get(self.catalog_path, headers=self.headers).status_code, 200
        )
        changes = self.changes()
        body = self.snapshot()
        self.assertEqual(body["protocol"], 1)
        self.assertEqual(body["server_id"], changes["server_id"])
        self.assertGreaterEqual(body["catalog_revision"], 1)
        self.assertGreater(body["generated_at_ms"], 0)
        self.assertFalse(body["categories_has_more"])
        self.assertFalse(body["tags_has_more"])
        self.assertEqual(body["tags"], [])
        self.assertEqual(
            len(body["categories"]), len(ledger_catalog.CATEGORIES)
        )
        food = self.category("FOOD")
        self.assertEqual(food["name"], "餐饮")
        self.assertTrue(food["builtin"])
        self.assertFalse(food["hidden"])
        self.assertEqual(food["created_by"], "builtin")
        self.assertIsNone(food["deleted_at_ms"])
        self.assertIsNone(food["reassign_to"])

    def test_catalog_lifecycle_with_before_and_after_snapshots(self):
        before = self.snapshot()

        parent = self.create_category(
            "饮品", "catalog-parent-0001", icon_key="cafe", color_argb=0xFF112233
        )
        self.assertEqual(parent["status"], "applied")
        self.assertEqual(parent["current"]["key"], "饮品")
        self.assertEqual(parent["current"]["created_by"], "catalog")
        self.assertEqual(parent["current"]["revision"], 1)

        child = self.create_category(
            "咖啡", "catalog-child-0001", parent_key="饮品"
        )
        self.assertEqual(child["status"], "applied")
        self.assertEqual(child["current"]["parent_key"], "饮品")

        parent_row = self.category("饮品")
        renamed = self.catalog_push([self.op(
            "catalog-rename-0001", "category", "饮品",
            base_revision=parent_row["revision"],
            base=self.base_of(parent_row),
            patch={"name": "饮品酒水"},
        )])["results"][0]
        self.assertEqual(renamed["status"], "applied")
        self.assertEqual(renamed["current"]["key"], "饮品")
        self.assertEqual(renamed["current"]["name"], "饮品酒水")
        self.assertEqual(
            renamed["current"]["revision"], parent_row["revision"] + 1
        )

        child_row = self.category("咖啡")
        moved = self.catalog_push([self.op(
            "catalog-move-0001", "category", "咖啡",
            base_revision=child_row["revision"],
            base=self.base_of(child_row),
            patch={"parent_key": "FOOD"},
        )])["results"][0]
        self.assertEqual(moved["status"], "applied")
        self.assertEqual(moved["current"]["parent_key"], "FOOD")

        parent_row = self.category("饮品")
        hidden = self.catalog_push([self.op(
            "catalog-hide-0001", "category", "饮品",
            base_revision=parent_row["revision"],
            base=self.base_of(parent_row),
            patch={"hidden": True},
        )])["results"][0]
        self.assertEqual(hidden["status"], "applied")
        self.assertTrue(hidden["current"]["hidden"])

        parent_row = self.category("饮品")
        deleted = self.catalog_push([self.op(
            "catalog-delete-0001", "category", "饮品", action="delete",
            base_revision=parent_row["revision"], reassign_to="OTHER",
        )])["results"][0]
        self.assertEqual(deleted["status"], "applied")
        self.assertEqual(
            deleted["reassigned"], {"transactions": 0, "splits": 0, "rules": 0}
        )
        self.assertIsNotNone(deleted["current"]["deleted_at_ms"])
        self.assertEqual(deleted["current"]["reassign_to"], "OTHER")

        after = self.snapshot()
        self.assertNotIn("饮品", {row["key"] for row in before["categories"]})
        self.assertIn("饮品", {row["key"] for row in after["categories"]})
        tombstone = self.category("饮品")
        self.assertIsNotNone(tombstone["deleted_at_ms"])
        self.assertEqual(tombstone["reassign_to"], "OTHER")
        self.assertGreater(tombstone["revision"], parent_row["revision"])
        self.assertEqual(self.category("咖啡")["parent_key"], "FOOD")

        # A late transaction from an old device must not resurrect the key.
        pushed = self.sync_push(
            "old-device-after-delete-01", "android:old-phone:1",
            self.record(category="饮品"),
        )
        self.assertEqual(pushed.status_code, 200, pushed.text)
        self.assertEqual(pushed.json()["results"][0]["status"], "applied")
        with core.db_connection() as db:
            self.assertEqual(
                db.execute(
                    "SELECT category FROM transactions WHERE event_id=?",
                    ("android:old-phone:1",),
                ).fetchone()[0],
                "OTHER",
            )
            self.assertIsNotNone(
                db.execute(
                    "SELECT deleted_at_ms FROM categories WHERE id='饮品'"
                ).fetchone()[0]
            )

    def test_delete_with_active_child_is_blocked_then_applies(self):
        self.create_category("父级", "catalog-block-parent")
        self.create_category("子级", "catalog-block-child", parent_key="父级")
        blocked = self.catalog_push([self.op(
            "catalog-block-delete", "category", "父级", action="delete"
        )])["results"][0]
        self.assertEqual(blocked["status"], "blocked")
        self.assertEqual(blocked["blocked_by"], ["子级"])
        self.assertIsNone(self.category("父级")["deleted_at_ms"])

        parent_row = self.category("父级")
        hidden = self.catalog_push([self.op(
            "catalog-block-hide", "category", "父级",
            base_revision=parent_row["revision"],
            base=self.base_of(parent_row),
            patch={"hidden": True},
        )], expected=422)
        self.assertIn("child", hidden.json()["detail"])

        self.catalog_push([self.op(
            "catalog-block-delete-child", "category", "子级", action="delete"
        )])
        applied = self.catalog_push([self.op(
            "catalog-block-delete-retry", "category", "父级", action="delete"
        )])["results"][0]
        self.assertEqual(applied["status"], "applied")

    def test_tag_snapshot_pagination(self):
        for index, name in enumerate(("旅行", "出差", "装修")):
            result = self.catalog_push([self.op(
                f"catalog-tag-page-{index}", "tag", name,
                create={"name": name},
            )])["results"][0]
            self.assertEqual(result["status"], "applied")
        first = self.snapshot(tag_limit=2)
        self.assertEqual(len(first["tags"]), 2)
        self.assertTrue(first["tags_has_more"])
        second = self.snapshot(tag_limit=2, tag_after=first["tags"][-1]["key"])
        self.assertEqual(len(second["tags"]), 1)
        self.assertFalse(second["tags_has_more"])
        self.assertEqual(
            {row["key"] for row in first["tags"] + second["tags"]},
            {"旅行", "出差", "装修"},
        )

    def test_tag_icon_round_trips_and_category_ops_reject_it(self):
        created = self.catalog_push([self.op(
            "catalog-tag-icon-create", "tag", "旅行",
            create={"name": "旅行", "icon": "flight"},
        )])["results"][0]
        self.assertEqual(created["status"], "applied")
        self.assertEqual(created["current"]["icon"], "flight")
        self.assertEqual(self.tag("旅行")["icon"], "flight")
        revision = created["current"]["revision"]

        patched = self.catalog_push([self.op(
            "catalog-tag-icon-patch", "tag", "旅行",
            base_revision=revision,
            base={"name": "旅行", "color_argb": None, "icon": "flight"},
            patch={"icon": "gift"},
        )])["results"][0]
        self.assertEqual(patched["status"], "applied")
        self.assertEqual(patched["current"]["icon"], "gift")
        self.assertGreater(patched["current"]["revision"], revision)

        # An old client's patch neither sends nor erases the icon.
        renamed = self.catalog_push([self.op(
            "catalog-tag-icon-old", "tag", "旅行",
            base_revision=patched["current"]["revision"],
            base={"name": "旅行", "color_argb": None},
            patch={"name": "出差"},
        )])["results"][0]
        self.assertEqual(renamed["current"]["name"], "出差")
        self.assertEqual(renamed["current"]["icon"], "gift")

        rejected = self.client.post(
            f"{self.catalog_path}/push",
            json={"protocol": 1, "operations": [self.op(
                "catalog-tag-icon-category", "category", "咖啡",
                create={"name": "咖啡", "icon": "cafe"},
            )]},
            headers=self.headers,
        )
        self.assertEqual(rejected.status_code, 422, rejected.text)

    def test_tag_icon_travels_with_transaction_tag_refs(self):
        pushed = self.sync_push(
            "icon-tag-tx-000001", "android:icon-phone:1",
            self.record(
                tags=["旅行"],
                tag_refs=[{"key": "旅行", "name": "旅行", "icon": "flight"}],
            ),
        )
        self.assertEqual(pushed.status_code, 200, pushed.text)
        pull = self.changes()
        self.assertEqual(pull["items"][0]["record"]["tags"], ["旅行"])
        self.assertEqual(
            pull["items"][0]["record"]["tag_refs"],
            [{"key": "旅行", "name": "旅行", "icon": "flight"}],
        )

        # A later old-client update names the tag without tag_refs; the icon
        # already stored on the definition must survive.
        updated = self.sync_push(
            "icon-tag-tx-000002", "android:icon-phone:1",
            self.record(tags=["旅行"]), revision=pull["head_revision"],
        )
        self.assertEqual(updated.status_code, 200, updated.text)
        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT icon FROM tags WHERE name='旅行'").fetchone()[0],
                "flight",
            )
        # Nothing about the tag set changed, so no new journal row is needed;
        # the record a device pulls still carries the stored icon.
        self.assertEqual(
            self.changes()["items"][0]["record"]["tag_refs"],
            [{"key": "旅行", "name": "旅行", "icon": "flight"}],
        )

    # -- push semantics --------------------------------------------------

    def test_revision_conflicts_are_field_level_server_wins(self):
        self.create_category("咖啡", "conflict-create")
        first = self.category("咖啡")

        renamed = self.catalog_push([self.op(
            "conflict-device-a", "category", "咖啡",
            base_revision=first["revision"],
            base=self.base_of(first),
            patch={"name": "咖啡A"},
        )])["results"][0]
        self.assertEqual(renamed["status"], "applied")

        # Device B still holds the original base and proposes another name.
        conflict = self.catalog_push([self.op(
            "conflict-device-b", "category", "咖啡",
            base_revision=first["revision"],
            base=self.base_of(first),
            patch={"name": "咖啡B"},
        )])["results"][0]
        self.assertEqual(conflict["status"], "conflict")
        self.assertEqual(conflict["conflicts"], ["name"])
        self.assertEqual(conflict["current"]["name"], "咖啡A")
        self.assertEqual(self.category("咖啡")["name"], "咖啡A")
        retry = self.catalog_push([self.op(
            "conflict-device-b", "category", "咖啡",
            base_revision=first["revision"],
            base=self.base_of(first),
            patch={"name": "咖啡B"},
        )])["results"][0]
        self.assertEqual(retry, {**conflict, "replayed": True})

        # A different field from the same stale base still merges cleanly.
        merged = self.catalog_push([self.op(
            "conflict-device-b-hidden", "category", "咖啡",
            base_revision=conflict["current"]["revision"],
            base=self.base_of(conflict["current"]),
            patch={"icon_key": "cafe"},
        )])["results"][0]
        self.assertEqual(merged["status"], "applied")
        self.assertEqual(merged["current"]["name"], "咖啡A")
        self.assertEqual(merged["current"]["icon_key"], "cafe")

    def test_create_existing_key_reports_exists_and_explicit_create_revives(self):
        self.create_category("咖啡", "exists-create")
        again = self.create_category("咖啡", "exists-create-2")
        self.assertEqual(again["status"], "exists")
        self.assertEqual(self.category("咖啡")["revision"], 1)

        self.catalog_push([self.op(
            "exists-delete", "category", "咖啡", action="delete"
        )])
        self.assertIsNotNone(self.category("咖啡")["deleted_at_ms"])
        revived = self.create_category("咖啡", "exists-revive")
        self.assertEqual(revived["status"], "applied")
        self.assertIsNone(self.category("咖啡")["deleted_at_ms"])

    def test_mutation_id_is_idempotent_and_bound_to_payload(self):
        operation = self.op(
            "idempotent-create-0001", "category", "咖啡",
            create={"name": "咖啡"},
        )
        first = self.catalog_push([operation])["results"][0]
        self.assertEqual(first["status"], "applied")
        before = self.snapshot()["catalog_revision"]

        replay = self.catalog_push([operation])["results"][0]
        self.assertEqual(replay["status"], "replayed")
        self.assertEqual(replay["revision"], first["revision"])

        with core.db_connection() as db:
            self.assertEqual(
                db.execute(
                    "SELECT COUNT(*) FROM categories WHERE id='咖啡'"
                ).fetchone()[0],
                1,
            )
            self.assertEqual(
                db.execute(
                    """SELECT COUNT(*) FROM catalog_mutations
                       WHERE mutation_id='idempotent-create-0001'"""
                ).fetchone()[0],
                1,
            )

        changed = self.op(
            "idempotent-create-0001", "category", "咖啡",
            create={"name": "咖啡2"},
        )
        conflict = self.catalog_push([changed], expected=409)
        self.assertIn("reused", conflict.json()["detail"])
        self.assertEqual(before, self.snapshot()["catalog_revision"])

    def test_replay_distinguishes_omitted_parent_from_explicit_clear(self):
        self.create_category("Drinks", "nullable-parent")
        self.create_category("Tea", "nullable-child", parent_key="Drinks")
        row = self.category("Tea")
        operation = self.op(
            "nullable-patch", "category", "Tea", base_revision=row["revision"],
            base=self.base_of(row), patch={"name": "Green tea"},
        )
        self.catalog_push([operation])
        clear = {**operation, "patch": {**operation["patch"], "parent_key": None}}
        self.catalog_push([clear], expected=409)
        self.assertEqual(self.category("Tea")["parent_key"], "Drinks")
        self.assertEqual(self.catalog_push([operation])["results"][0]["status"], "replayed")

        # Older stored receipts have only the legacy hash. Requests that were
        # already accepted must still replay against the upgraded database.
        with core.db_connection() as db:
            db.execute(
                "UPDATE catalog_mutations SET request_fields_hash=NULL WHERE mutation_id=?",
                (operation["mutation_id"],),
            )
        self.assertEqual(self.catalog_push([operation])["results"][0]["status"], "replayed")
        self.catalog_push([{**operation, "patch": {"name": "Black tea"}}], expected=409)

    def test_changed_catalog_retry_reports_conflict_and_preserves_committed_prefix(self):
        self.create_category("Tea", "recovery-create")
        row = self.category("Tea")
        original = self.op(
            "recovery-rename", "category", "Tea", base_revision=row["revision"],
            base=self.base_of(row), patch={"name": "Green tea"},
        )
        self.catalog_push([original])
        changed = {**original, "base": {**original["base"], "icon_key": "new-icon"}}
        self.assertEqual(set(self.catalog_push([changed], expected=409).json()), {"detail"})
        prefix = self.op("recovery-prefix", "category", "Coffee", create={"name": "Coffee"})
        suffix = self.op("recovery-suffix", "category", "Soda", create={"name": "Soda"})
        reply = self.client.post(
            f"{self.catalog_path}/push",
            json={"operations": [prefix, changed, suffix]},
            headers={**self.headers, "X-OpenMargin-Catalog-Receipt": "2"},
        )
        self.assertEqual(reply.status_code, 409, reply.text)
        receipt = reply.json()
        self.assertEqual([item["mutation_id"] for item in receipt["results"]], [prefix["mutation_id"]])
        self.assertEqual(receipt["failed"]["mutation_id"], original["mutation_id"])
        self.assertEqual(receipt["failed"]["status"], "conflict")
        self.assertEqual(receipt["failed"]["current"]["name"], "Green tea")
        self.assertIsNotNone(self.category("Coffee"))
        self.assertIsNone(self.category("Soda"))
        self.assertEqual(self.catalog_push([suffix])["results"][0]["status"], "applied")

    def test_first_delivered_transaction_retry_preserves_newer_catalog_fields(self):
        self.create_category("Tea", "guard-tea-create", parent_key="FOOD")
        tea = self.category("Tea")
        created_tags = self.catalog_push([
            self.op("guard-trip-create", "tag", "Trip", create={"name": "Trip", "icon": "plane"}),
            self.op("guard-work-create", "tag", "Work", create={"name": "Work", "icon": "clock"}),
        ])["results"]
        trip = created_tags[0]["current"]
        frozen = self.record(
            category="Tea", category_parent_id="FOOD", tags=["Trip", "Work"],
            tag_refs=[{"name": "Trip", "icon": "plane"}, {"name": "Work", "icon": "briefcase"}],
        )
        # Another device edits the directory before the first request arrives.
        self.catalog_push([
            self.op("guard-parent-edit", "category", "Tea", base_revision=tea["revision"],
                    base=self.base_of(tea), patch={"parent_key": None}),
            self.op("guard-icon-edit", "tag", "Trip", base_revision=trip["revision"],
                    base={"icon": "plane"}, patch={"icon": "train"}),
        ])
        sent = self.sync_push("guarded-transaction", "fixture:guarded:tea", frozen,
                              protocol_version=2,
                              retry_catalog_guard={"parent": True, "tag_icons": ["Trip"]})
        self.assertEqual(sent.status_code, 200, sent.text)
        receipt = sent.json()["results"][0]
        self.assertIsNone(self.category("Tea")["parent_key"])
        self.assertEqual(self.tag("Trip")["icon"], "train")
        self.assertEqual(self.tag("Work")["icon"], "briefcase")
        replay = self.sync_push("guarded-transaction", "fixture:guarded:tea", frozen)
        self.assertEqual(replay.json()["results"][0], {**receipt, "replayed": True})
        transaction = self.changes()["items"][-1]["record"]
        self.assertEqual(set(transaction["tags"]), {"Trip", "Work"})
        self.assertEqual(transaction["category"], "Tea")

    def test_validation_rejects_reserved_names_and_missing_base(self):
        reserved = self.catalog_push([self.op(
            "invalid-reserved-name", "category", "我的餐饮",
            create={"name": "餐饮"},
        )], expected=422)
        self.assertIn("reserved", reserved.json()["detail"])

        builtin_delete = self.catalog_push([self.op(
            "invalid-builtin-delete", "category", "FOOD", action="delete"
        )], expected=422)
        self.assertIn("built-in", builtin_delete.json()["detail"])

        # update with base_revision > 0 must carry its base snapshot
        self.create_category("咖啡", "invalid-base-create")
        revision = self.category("咖啡")["revision"]
        missing_base = self.catalog_push([self.op(
            "invalid-missing-base", "category", "咖啡",
            base_revision=revision, patch={"name": "咖啡2"},
        )], expected=422)
        self.assertEqual(missing_base.status_code, 422)

        grandchild = self.create_category("子级", "invalid-child", parent_key="咖啡")
        self.assertEqual(grandchild["status"], "applied")
        self.catalog_push([self.op(
            "invalid-grandchild", "category", "孙级",
            create={"name": "孙级", "parent_key": "子级"},
        )], expected=422)

    # -- old client compatibility ---------------------------------------

    def test_old_client_push_and_pull_bodies_are_byte_identical(self):
        operation = {
            "mutation_id": "legacy-bytes-0001",
            "event_id": "android:old-phone:9",
            "base_revision": 0,
            "action": "upsert",
            "record": {
                "timestamp_ms": 1791791400000,
                "amount_cents": 1230,
                "currency": "CNY",
                "direction": "EXPENSE",
                "source": "WECHAT",
                "category": "FOOD",
                "merchant": "Demo cafe",
                "review_status": "unverified",
            },
        }
        response = self.client.post(
            f"{self.sync_path}/push",
            json={"operations": [operation]},
            headers=self.headers,
        )
        self.assertEqual(response.status_code, 200, response.text)
        expected_push = {
            "results": [{
                "mutation_id": "legacy-bytes-0001",
                "status": "applied",
                "revision": 1,
            }]
        }
        self.assertEqual(
            response.content,
            json.dumps(
                expected_push, ensure_ascii=False, separators=(",", ":")
            ).encode("utf-8"),
        )

        with closing(sqlite3.connect(self.path)) as raw:
            server_id = raw.execute(
                "SELECT value FROM ledger_settings WHERE key='sync_v2_server_id'"
            ).fetchone()[0]
            changed_at, payload = raw.execute(
                "SELECT changed_at_ms,payload FROM sync_journal "
                "WHERE revision=1"
            ).fetchone()
        record = json.loads(payload)
        record["event_time_needs_confirmation"] = False
        record["tags"] = []
        record["category_parent_id"] = None
        expected_pull = {
            "server_id": server_id,
            "head_revision": 1,
            "items": [{
                "revision": 1,
                "event_id": "android:old-phone:9",
                "action": "upsert",
                "record": record,
                "changed_at_ms": changed_at,
            }],
            "cursor": 1,
            "has_more": False,
        }
        pull = self.client.get(
            f"{self.sync_path}/changes",
            params={"since": 0, "limit": 100},
            headers=self.headers,
        )
        self.assertEqual(pull.status_code, 200, pull.text)
        self.assertEqual(
            pull.content,
            json.dumps(
                expected_pull, ensure_ascii=False, separators=(",", ":")
            ).encode("utf-8"),
        )
        # No catalog-era fields leaked into the legacy transaction bodies.
        self.assertNotIn("catalog_revision", pull.json())
        self.assertNotIn("dropped_tags", response.json()["results"][0])

    # -- defect fixes ----------------------------------------------------

    def test_tombstoned_category_update_reassigns_instead_of_sticking(self):
        self.create_category("咖啡", "defect-category-create")
        created = self.sync_push(
            "defect-category-tx-01", "android:new-phone:1",
            self.record(category="咖啡"),
        )
        self.assertEqual(created.status_code, 200, created.text)
        revision = self.changes()["head_revision"]

        deleted = self.catalog_push([self.op(
            "defect-category-delete", "category", "咖啡", action="delete",
            reassign_to="OTHER",
        )])["results"][0]
        self.assertEqual(deleted["status"], "applied")
        self.assertEqual(deleted["reassigned"]["transactions"], 1)

        # Deleting the category rewrote the transaction, so its journal
        # revision advanced; the old device now pushes from that base.
        revision = self.changes()["head_revision"]
        updated = self.sync_push(
            "defect-category-tx-02", "android:new-phone:1",
            self.record(category="咖啡", amount_cents=1330),
            revision=revision,
        )
        self.assertEqual(updated.status_code, 200, updated.text)
        self.assertEqual(updated.json()["results"][0]["status"], "applied")
        with core.db_connection() as db:
            self.assertEqual(
                db.execute(
                    "SELECT category FROM transactions WHERE event_id=?",
                    ("android:new-phone:1",),
                ).fetchone()[0],
                "OTHER",
            )
            self.assertIsNotNone(
                db.execute(
                    "SELECT deleted_at_ms FROM categories WHERE id='咖啡'"
                ).fetchone()[0]
            )

        # A brand-new row naming the tombstone is reassigned too.
        inserted = self.sync_push(
            "defect-category-tx-03", "android:new-phone:2",
            self.record(category="咖啡"),
        )
        self.assertEqual(inserted.status_code, 200, inserted.text)
        with core.db_connection() as db:
            self.assertEqual(
                db.execute(
                    "SELECT category FROM transactions WHERE event_id=?",
                    ("android:new-phone:2",),
                ).fetchone()[0],
                "OTHER",
            )

    def test_implicit_tag_write_drops_tombstone_and_only_explicit_create_revives(self):
        tagged = self.sync_push(
            "defect-tag-tx-01", "android:new-phone:3",
            self.record(tags=["旅行"]),
        )
        self.assertEqual(tagged.status_code, 200, tagged.text)
        revision = self.changes()["head_revision"]
        with core.db_connection() as db:
            tag_id = db.execute(
                "SELECT id FROM tags WHERE name='旅行'"
            ).fetchone()[0]

        self.catalog_push([self.op(
            "defect-tag-delete", "tag", "旅行", action="delete"
        )])
        # Detaching the link bumped the transaction's journal revision.
        revision = self.changes()["head_revision"]

        with self.assertLogs("ledger_catalog", level="WARNING") as logs:
            update = self.sync_push(
                "defect-tag-tx-02", "android:new-phone:3",
                self.record(tags=["旅行"]), revision=revision,
            )
        self.assertEqual(update.status_code, 200, update.text)
        self.assertIn("dropped implicit tag", "\n".join(logs.output))
        self.assertNotIn("dropped_tags", update.json()["results"][0])
        with core.db_connection() as db:
            self.assertIsNotNone(
                db.execute(
                    "SELECT deleted_at_ms FROM tags WHERE id=?", (tag_id,)
                ).fetchone()[0]
            )
            self.assertEqual(
                db.execute(
                    "SELECT COUNT(*) FROM transaction_tags WHERE tx_id IN "
                    "(SELECT id FROM transactions WHERE event_id=?)",
                    ("android:new-phone:3",),
                ).fetchone()[0],
                0,
            )

        revived = self.catalog_push([self.op(
            "defect-tag-revive", "tag", "旅行",
            create={"name": "旅行"},
        )])["results"][0]
        self.assertEqual(revived["status"], "applied")
        self.assertIsNone(revived["current"]["deleted_at_ms"])

        revision = self.changes()["head_revision"]
        relinked = self.sync_push(
            "defect-tag-tx-03", "android:new-phone:3",
            self.record(tags=["旅行"]), revision=revision,
        )
        self.assertEqual(relinked.status_code, 200, relinked.text)
        with core.db_connection() as db:
            self.assertEqual(
                db.execute(
                    "SELECT COUNT(*) FROM transaction_tags WHERE tx_id IN "
                    "(SELECT id FROM transactions WHERE event_id=?)",
                    ("android:new-phone:3",),
                ).fetchone()[0],
                1,
            )


class CatalogMigrationTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix="pfs-catalog-migrate-")
        self.old_db = core.DB
        self.old_token = core.DEVICE_TOKEN
        self.path = Path(self.folder.name) / "finance.sqlite3"
        core.DB = self.path
        core.DEVICE_TOKEN = "synthetic-device-token"
        core._DB_INITIALIZED.discard(str(self.path.resolve()))

    def tearDown(self):
        core._DB_INITIALIZED.discard(str(self.path.resolve()))
        core.DB = self.old_db
        core.DEVICE_TOKEN = self.old_token
        self.folder.cleanup()

    def test_snapshot_is_taken_once_and_second_start_changes_nothing(self):
        create_v1493_database(self.path)
        with self.assertLogs("catalog_migration", level="INFO") as logs:
            with core.db_connection():
                pass
        output = "\n".join(logs.output)
        self.assertIn("pre-migration snapshot:", output)
        backup = Path(
            output.rsplit("pre-migration snapshot:", 1)[1].strip().splitlines()[0]
        )
        self.assertTrue(backup.is_file(), backup)
        with closing(sqlite3.connect(backup)) as old:
            columns = {row[1] for row in old.execute("PRAGMA table_info(categories)")}
            self.assertNotIn("name_fold", columns)
            self.assertEqual(
                old.execute("SELECT COUNT(*) FROM transactions").fetchone()[0], 3
            )

        first_snapshot = catalog_snapshot(self.path)
        first_digest = ledger_digest(self.path)
        first_backups = sorted(backup.parent.glob("*"))
        with core.db_connection():
            pass
        self.assertEqual(first_snapshot, catalog_snapshot(self.path))
        self.assertEqual(first_digest, ledger_digest(self.path))
        self.assertEqual(first_backups, sorted(backup.parent.glob("*")))

    def test_pre_catalog_tables_are_upgraded_additively(self):
        """A populated categories/tags table from the previous release upgrades."""
        create_v1493_database(self.path)
        with closing(sqlite3.connect(self.path)) as raw:
            raw.execute(
                """CREATE TABLE categories(
                     id TEXT PRIMARY KEY NOT NULL,name TEXT NOT NULL,
                     parent_id TEXT,is_builtin INTEGER NOT NULL DEFAULT 0,
                     is_hidden INTEGER NOT NULL DEFAULT 0,icon_key TEXT,
                     color_argb INTEGER,updated_at_ms INTEGER NOT NULL DEFAULT 0,
                     deleted_at_ms INTEGER)"""
            )
            raw.execute(
                """CREATE TABLE tags(
                     id INTEGER PRIMARY KEY AUTOINCREMENT,
                     name TEXT NOT NULL COLLATE NOCASE UNIQUE,color_argb INTEGER,
                     created_at_ms INTEGER NOT NULL DEFAULT 0,
                     updated_at_ms INTEGER NOT NULL DEFAULT 0,
                     deleted_at_ms INTEGER)"""
            )
            raw.execute(
                "INSERT INTO categories(id,name,is_builtin) VALUES('FOOD','餐饮',1)"
            )
            raw.execute(
                "INSERT INTO categories(id,name,is_builtin) "
                "VALUES('咖啡','咖啡',0)"
            )
            raw.execute(
                "INSERT INTO tags(name,created_at_ms,updated_at_ms) "
                "VALUES('旅行',1,1)"
            )
            raw.commit()

        with core.db_connection() as db:
            category = db.execute(
                "SELECT * FROM categories WHERE id='咖啡'"
            ).fetchone()
            self.assertEqual(category["name_fold"], "咖啡")
            self.assertEqual(category["created_by"], "unknown")
            self.assertEqual(category["revision"], 1)
            self.assertIsNone(category["deleted_reassign_to"])
            tag = db.execute("SELECT * FROM tags WHERE name='旅行'").fetchone()
            self.assertEqual(tag["key"], "旅行")
            self.assertEqual(tag["name_fold"], "旅行")
            self.assertEqual(tag["created_by"], "unknown")
            self.assertEqual(tag["revision"], 1)
            self.assertEqual(
                db.execute(
                    "SELECT value FROM ledger_settings WHERE key='catalog_identity_v1'"
                ).fetchone()[0],
                "1",
            )
            self.assertIsNotNone(
                db.execute(
                    "SELECT 1 FROM sqlite_master WHERE type='index' "
                    "AND name='tags_key'"
                ).fetchone()
            )
            # Old column values are untouched; only defaults/derived fields
            # were filled.
            self.assertEqual(
                db.execute(
                    "SELECT name FROM categories WHERE id='FOOD'"
                ).fetchone()[0],
                "餐饮",
            )

    def test_injected_failure_rolls_back_the_whole_initializer(self):
        create_v1493_database(self.path)
        before_sha = file_sha(self.path)
        before_digest = ledger_digest(self.path)
        with patch(
            "catalog_migration.migrate",
            side_effect=RuntimeError("synthetic migration failure"),
        ):
            with self.assertRaisesRegex(
                RuntimeError, "Catalog identity migration failed"
            ):
                with core.db_connection():
                    pass
        self.assertEqual(before_sha, file_sha(self.path))
        self.assertEqual(before_digest, ledger_digest(self.path))
        with closing(sqlite3.connect(self.path)) as raw:
            self.assertEqual(
                raw.execute("SELECT COUNT(*) FROM transactions").fetchone()[0], 3
            )
            self.assertIsNone(
                raw.execute(
                    "SELECT 1 FROM sqlite_master WHERE name='categories'"
                ).fetchone()
            )

        with core.db_connection() as db:
            self.assertEqual(
                db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0], 3
            )
            self.assertEqual(
                db.execute(
                    "SELECT value FROM ledger_settings WHERE key='catalog_identity_v1'"
                ).fetchone()[0],
                "1",
            )

    def test_provable_normalization_adopts_categories_and_skips_refunds(self):
        create_v1493_database(self.path)
        with closing(sqlite3.connect(self.path)) as raw:
            raw.execute("UPDATE transactions SET category='餐饮' WHERE id=1")
            raw.execute("UPDATE transactions SET category='转账' WHERE id=2")
            raw.execute(
                """CREATE TABLE transaction_splits(
                     id INTEGER PRIMARY KEY, transaction_id INTEGER NOT NULL,
                     category TEXT NOT NULL, amount_cents INTEGER NOT NULL)"""
            )
            raw.execute(
                "INSERT INTO transaction_splits(transaction_id,category,amount_cents) "
                "VALUES(1,'餐饮',400)"
            )
            raw.execute(
                """CREATE TABLE merchant_rules(
                     id INTEGER PRIMARY KEY, needle TEXT NOT NULL COLLATE NOCASE UNIQUE,
                     category TEXT NOT NULL, sub_id INTEGER,
                     created_at TEXT DEFAULT CURRENT_TIMESTAMP)"""
            )
            raw.execute(
                "INSERT INTO merchant_rules(needle,category) VALUES('cafe','餐饮')"
            )
            raw.execute(
                """CREATE TABLE refund_links(
                     refund_tx_id INTEGER PRIMARY KEY REFERENCES transactions(id),
                     original_tx_id INTEGER NOT NULL REFERENCES transactions(id),
                     amount_cents INTEGER NOT NULL CHECK(amount_cents>0))"""
            )
            raw.execute(
                "INSERT INTO refund_links(refund_tx_id,original_tx_id,amount_cents) "
                "VALUES(2,1,100)"
            )
            raw.execute(
                """INSERT INTO transactions(
                     event_id,timestamp_ms,amount_cents,currency,direction,
                     source,category,merchant)
                   VALUES('android:old-phone:4',1791791800000,660,'CNY',
                          'EXPENSE','MANUAL','咖啡','Old roastery')"""
            )
            raw.commit()

        with core.db_connection() as db:
            self.assertEqual(
                db.execute(
                    "SELECT category FROM transactions WHERE id=1"
                ).fetchone()[0],
                "FOOD",
            )
            # The refund-linked row must not become a TRANSFER.
            self.assertEqual(
                db.execute(
                    "SELECT category FROM transactions WHERE id=2"
                ).fetchone()[0],
                "转账",
            )
            self.assertEqual(
                db.execute(
                    "SELECT category FROM transaction_splits WHERE transaction_id=1"
                ).fetchone()[0],
                "FOOD",
            )
            self.assertEqual(
                db.execute(
                    "SELECT category FROM merchant_rules WHERE needle='cafe'"
                ).fetchone()[0],
                "FOOD",
            )
            self.assertEqual(
                db.execute(
                    "SELECT created_by FROM categories WHERE id='咖啡'"
                ).fetchone()[0],
                "migration",
            )
            report = json.loads(
                db.execute(
                    "SELECT value FROM ledger_settings "
                    "WHERE key='catalog_migration_report_v1'"
                ).fetchone()[0]
            )
            self.assertEqual(report["normalized"]["transactions"], 1)
            self.assertEqual(report["normalized"]["splits"], 1)
            self.assertEqual(report["normalized"]["rules"], 1)
            self.assertEqual(report["skipped_refund_transaction_ids"], [2])
            self.assertIn("咖啡", report["adopted_category_keys"])

        # The category rewrite was published through the journal installed by
        # sync_v2.schema, so already-synced devices see it on the next pull.
        with closing(sqlite3.connect(self.path)) as raw:
            latest = raw.execute(
                "SELECT payload FROM sync_journal WHERE event_id=? "
                "ORDER BY revision DESC LIMIT 1",
                ("android:old-phone:1",),
            ).fetchone()
        self.assertIsNotNone(latest)
        self.assertEqual(json.loads(latest[0])["category"], "FOOD")

    def test_additive_schema_still_accepts_a_legacy_column_list(self):
        create_v1493_database(self.path)
        with core.db_connection():
            pass
        with closing(sqlite3.connect(self.path)) as raw:
            # An old binary names only the columns it knows about.
            raw.execute(
                """INSERT INTO transactions(
                     event_id,timestamp_ms,amount_cents,currency,direction,
                     source,category,merchant)
                   VALUES('android:old-phone:legacy',1791791700000,990,'CNY',
                          'EXPENSE','MANUAL','FOOD','Old shop')"""
            )
            # Old catalogs insert only the columns they know; every new column
            # must have a default.
            raw.execute(
                "INSERT INTO categories(id,name) VALUES('旧分类','旧分类')"
            )
            raw.execute("INSERT INTO tags(name) VALUES('旧标签')")
            raw.commit()
            self.assertEqual(
                raw.execute(
                    "SELECT COUNT(*) FROM transactions WHERE event_id=?",
                    ("android:old-phone:legacy",),
                ).fetchone()[0],
                1,
            )
            transaction_columns = {
                row[1] for row in raw.execute("PRAGMA table_info(transactions)")
            }
            self.assertNotIn("name_fold", transaction_columns)
            category_columns = {
                row[1] for row in raw.execute("PRAGMA table_info(categories)")
            }
            self.assertTrue(
                {"name_fold", "created_by", "revision", "deleted_reassign_to"}
                <= category_columns
            )


if __name__ == "__main__":
    unittest.main()
