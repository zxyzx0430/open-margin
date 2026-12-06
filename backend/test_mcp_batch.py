"""Atomic and idempotent MCP batch writes (AC-20261206-5)."""
import os
import tempfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

import app as core
import mcp_service

TS = 1791756000000
LEDGER_TOKEN = "test-ledger-token"
LEDGER_HEADERS = {"X-Wallos-Ledger-Token": LEDGER_TOKEN}


class MCPBatchTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        core.DB = Path(self.tmp.name) / "transactions.sqlite"
        core.ADMIN_TOKEN = "test-admin-key-1234567890"
        core.DEVICE_TOKEN = "test-device-key-1234567890"
        # Calls do not enter the lifespan; every route opens its own connection.
        self.client = TestClient(core.app)
        self.ledger_env = patch.dict(os.environ,
                                     {"FINANCE_WALLOS_LEDGER_TOKEN": LEDGER_TOKEN})
        self.ledger_env.start()

    def tearDown(self):
        self.ledger_env.stop()
        self.client.close()
        self.tmp.cleanup()

    def insert(self, event_id, amount=1000, merchant="Synthetic Shop",
               direction="EXPENSE", category="OTHER", review_status="confirmed"):
        with core.db_connection() as db:
            return db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                (event_id, TS, amount, "CNY", direction, "MANUAL",
                 category, merchant, review_status)).lastrowid

    def count(self, table="transactions"):
        with core.db_connection() as db:
            return db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0]

    def row(self, tx_id):
        with core.db_connection() as db:
            return dict(db.execute("SELECT * FROM transactions WHERE id=?",
                                   (tx_id,)).fetchone())

    def item(self, **overrides):
        payload = {"timestamp_ms": TS, "amount_cents": 1500,
                   "currency": "CNY", "direction": "EXPENSE",
                   "category": "FOOD", "merchant": "Synthetic Batch"}
        payload.update(overrides)
        return payload

    # --- create ---------------------------------------------------------

    def test_create_writes_every_item(self):
        response = mcp_service.create_transactions(
            "batch-create-normal",
            [self.item(merchant="Batch Cafe"), self.item(amount_cents=900, direction="INCOME",
                                                         category="SALARY", merchant="Batch Payroll")])
        self.assertTrue(response["ok"], response)
        self.assertTrue(response["applied"])
        self.assertEqual(response["written"], 2)
        self.assertFalse(response["idempotent_replay"])
        ids = [entry["id"] for entry in response["items"]]
        self.assertEqual([entry["index"] for entry in response["items"]], [0, 1])
        self.assertEqual(self.count(), 2)
        first, second = self.row(ids[0]), self.row(ids[1])
        self.assertEqual((first["merchant"], first["category"], first["direction"]),
                         ("Batch Cafe", "FOOD", "EXPENSE"))
        self.assertEqual((second["merchant"], second["category"], second["direction"]),
                         ("Batch Payroll", "SALARY", "INCOME"))
        self.assertEqual((first["source"], first["review_status"]), ("MANUAL", "unverified"))

    def test_one_invalid_item_means_nothing_is_written(self):
        response = mcp_service.create_transactions(
            "batch-create-invalid",
            [self.item(merchant="Would Be Rolled Back"),
             self.item(amount_cents=0),
             self.item(category="NOT_A_CATEGORY")])
        self.assertFalse(response["ok"], response)
        self.assertFalse(response["applied"])
        self.assertEqual(response["written"], 0)
        self.assertEqual(self.count(), 0)
        items = {entry["index"]: entry for entry in response["items"]}
        self.assertEqual(items[0], {"index": 0, "ok": True, "written": False})
        self.assertFalse(items[1]["ok"])
        self.assertIn("amount_cents", items[1]["error"])
        self.assertEqual(items[2]["error"], "Invalid currency, direction, or category")

    def test_create_replayed_three_times_keeps_one_copy(self):
        request = ("batch-create-replay", [self.item(merchant="Replay Cafe")])
        first = mcp_service.create_transactions(*request)
        second = mcp_service.create_transactions(*request)
        third = mcp_service.create_transactions(*request)
        self.assertFalse(first["idempotent_replay"])
        self.assertTrue(second["idempotent_replay"])
        self.assertTrue(third["idempotent_replay"])
        self.assertEqual(first["items"][0]["id"], second["items"][0]["id"])
        self.assertEqual(first["items"][0]["id"], third["items"][0]["id"])
        self.assertEqual(self.count(), 1)

    def test_create_same_request_id_with_different_items_is_rejected(self):
        mcp_service.create_transactions("batch-create-conflict", [self.item()])
        response = mcp_service.create_transactions(
            "batch-create-conflict", [self.item(amount_cents=9999)])
        self.assertFalse(response["ok"], response)
        self.assertIn("different items", response["error"])
        self.assertEqual(self.count(), 1)

    def test_create_replay_wins_even_if_the_row_was_deleted(self):
        request = ("batch-create-deleted", [self.item(merchant="Later Deleted")])
        first = mcp_service.create_transactions(*request)
        tx_id = first["items"][0]["id"]
        with core.db_connection() as db:
            db.execute("DELETE FROM transactions WHERE id=?", (tx_id,))
        replay = mcp_service.create_transactions(*request)
        self.assertTrue(replay["ok"], replay)
        self.assertTrue(replay["idempotent_replay"])
        self.assertEqual(replay["items"][0]["id"], tx_id)
        self.assertEqual(self.count(), 0)

    def test_create_validation_matches_the_single_entry_route(self):
        invalid = {"timestamp_ms": TS, "amount_cents": 100, "category": "NOPE"}
        http = self.client.post("/api/v1/wallos-ledger/manual", headers=LEDGER_HEADERS,
                                json={**invalid, "idempotency_key": str(uuid.uuid4())})
        self.assertEqual(http.status_code, 422, http.text)
        batch = mcp_service.create_transactions("batch-create-parity", [invalid])
        self.assertEqual(batch["items"][0]["error"], http.json()["detail"])

        http = self.client.post("/api/v1/wallos-ledger/manual", headers=LEDGER_HEADERS,
                                json={**self.item(merchant="Parity Shop"),
                                      "idempotency_key": str(uuid.uuid4())})
        self.assertEqual(http.status_code, 200, http.text)
        batch = mcp_service.create_transactions(
            "batch-create-parity-valid", [self.item(merchant="Parity Shop")])
        self.assertTrue(batch["ok"], batch)
        single = self.row(http.json()["id"])
        batched = self.row(batch["items"][0]["id"])
        for field in ("amount_cents", "currency", "direction", "category", "merchant",
                      "source", "review_status", "timestamp_ms"):
            self.assertEqual(single[field], batched[field], field)
        self.assertNotEqual(single["event_id"], batched["event_id"])

    def test_create_envelope_is_validated(self):
        cases = [
            ("short", [self.item()]),
            ("bad request id", [self.item()]),
            ("batch-empty", []),
            ("batch-not-list", self.item()),
            ("batch-not-object", ["not an object"]),
            ("batch-too-large", [self.item() for _ in range(101)]),
        ]
        for request_id, items in cases:
            with self.subTest(request_id=request_id):
                response = mcp_service.create_transactions(request_id, items)
                self.assertFalse(response["ok"], response)
                self.assertTrue(response["error"])
        self.assertEqual(self.count(), 0)

    # --- update ---------------------------------------------------------

    def test_update_applies_every_item_with_history(self):
        first = self.insert("test:batch:update:1", merchant="Old One")
        second = self.insert("test:batch:update:2", merchant="Old Two")
        response = mcp_service.update_transactions(
            "batch-update-normal",
            [{"id": first, "merchant": "New One"},
             {"id": second, "merchant": "New Two", "category": "SHOPPING"}])
        self.assertTrue(response["ok"], response)
        self.assertEqual(response["written"], 2)
        self.assertEqual(self.row(first)["merchant"], "New One")
        self.assertEqual(self.row(second)["merchant"], "New Two")
        self.assertEqual(self.row(second)["category"], "SHOPPING")
        self.assertEqual(response["items"][0]["changed_fields"], ["merchant"])
        self.assertCountEqual(response["items"][1]["changed_fields"],
                              ["merchant", "category"])
        self.assertEqual(self.count("transaction_edits"), 3)

    def test_one_invalid_update_means_nothing_is_written(self):
        first = self.insert("test:batch:update:3", merchant="Untouched")
        response = mcp_service.update_transactions(
            "batch-update-invalid",
            [{"id": first, "merchant": "Should Not Persist"},
             {"id": 999999, "merchant": "Missing"}])
        self.assertFalse(response["ok"], response)
        self.assertEqual(response["written"], 0)
        self.assertEqual(self.row(first)["merchant"], "Untouched")
        self.assertEqual(self.count("transaction_edits"), 0)
        items = {entry["index"]: entry for entry in response["items"]}
        self.assertEqual(items[0], {"index": 0, "ok": True, "written": False})
        self.assertIn("not found", items[1]["error"].lower())

    def test_update_replayed_three_times_keeps_one_history(self):
        tx_id = self.insert("test:batch:update:replay", merchant="Before Replay")
        request = ("batch-update-replay", [{"id": tx_id, "merchant": "After Replay"}])
        first = mcp_service.update_transactions(*request)
        second = mcp_service.update_transactions(*request)
        third = mcp_service.update_transactions(*request)
        self.assertFalse(first["idempotent_replay"])
        self.assertTrue(second["idempotent_replay"])
        self.assertTrue(third["idempotent_replay"])
        self.assertEqual(self.count("transaction_edits"), 1)
        self.assertEqual(self.row(tx_id)["merchant"], "After Replay")

    def test_update_replay_wins_even_if_the_row_was_deleted(self):
        tx_id = self.insert("test:batch:update:deleted", merchant="Later Deleted")
        request = ("batch-update-deleted", [{"id": tx_id, "merchant": "Replayed"}])
        first = mcp_service.update_transactions(*request)
        self.assertTrue(first["ok"], first)
        with core.db_connection() as db:
            db.execute("DELETE FROM transactions WHERE id=?", (tx_id,))
        replay = mcp_service.update_transactions(*request)
        self.assertTrue(replay["ok"], replay)
        self.assertTrue(replay["idempotent_replay"])
        self.assertEqual(self.count(), 0)

    def test_update_validation_matches_the_single_edit_route(self):
        tx_id = self.insert("test:batch:update:parity")
        http = self.client.patch(
            f"/api/v1/wallos-ledger/integration/transaction/{tx_id}",
            headers=LEDGER_HEADERS, json={"category": "NOPE"})
        self.assertEqual(http.status_code, 422, http.text)
        batch = mcp_service.update_transactions(
            "batch-update-parity", [{"id": tx_id, "category": "NOPE"}])
        self.assertEqual(batch["items"][0]["error"], http.json()["detail"])

        http = self.client.patch(
            f"/api/v1/wallos-ledger/integration/transaction/{tx_id}",
            headers=LEDGER_HEADERS, json={})
        self.assertEqual(http.status_code, 422, http.text)
        batch = mcp_service.update_transactions(
            "batch-update-parity-empty", [{"id": tx_id}])
        self.assertEqual(batch["items"][0]["error"], http.json()["detail"])

    def test_update_requires_a_positive_integer_id(self):
        response = mcp_service.update_transactions(
            "batch-update-bad-id", [{"id": "1", "merchant": "x"}])
        self.assertFalse(response["ok"], response)
        self.assertIn("positive integer", response["items"][0]["error"])


if __name__ == "__main__":
    unittest.main()
