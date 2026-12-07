"""Filter parity for the standard-csv export route (CSV and XLSX).

The fixture matches android/.../BillExportFilterTest.kt on purpose: the App
preview, the App files, the server CSV and the server XLSX must all report the
same count and the same bill-page total for the same filter set.
"""
import csv
import io
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

import app as core
import ledger_export
import xlsx_reader

ROWS = (
    # event_id, timestamp_ms, amount_cents, currency, direction, source,
    # merchant, category, review_status
    ("t1", 1_000, 1_000, "CNY", "EXPENSE", "WECHAT", "Cafe", "FOOD_COFFEE", "confirmed"),
    ("t2", 2_000, 2_000, "CNY", "EXPENSE", "ALIPAY", "食堂", "FOOD", "unverified"),
    ("t3", 3_000, 3_000, "CNY", "EXPENSE", "BANK_SMS", "Taxi", "TRANSPORT", "confirmed"),
    ("t4", 4_000, 4_000, "CNY", "EXPENSE", "WECHAT", "Cafe", "FOOD", "possible_duplicate"),
    ("t5", 5_000, 5_000, "CNY", "EXPENSE", "ALIPAY", "Cafe", "FOOD", "excluded"),
    ("t6", 6_000, 6_000, "CNY", "INCOME", "MANUAL", "Boss", "SALARY", "confirmed"),
    ("t7", 7_000, 7_000, "USD", "EXPENSE", "WECHAT", "Metro", "TRANSPORT", "confirmed"),
    ("t8", 8_000, 8_000, "CNY", "EXPENSE", "MANUAL", "Self", "TRANSFER", "confirmed"),
)

TAGGED = {"t1", "t2", "t4"}

# name -> (query params, expected row count, expected total cents)
CASES = {
    "default": ({}, 8, 12_000),
    "tag": ({"tag": "出差"}, 3, 3_000),
    "parent_category": ({"category": "FOOD"}, 4, 3_000),
    "child_category": ({"category": "FOOD_COFFEE"}, 1, 1_000),
    "merchant_case_insensitive": ({"merchant": " cafe "}, 3, 1_000),
    "source_account": ({"account": "微信"}, 3, 1_000),
    "amount_range": ({"min_amount_cents": 2_000, "max_amount_cents": 6_000}, 5, 11_000),
    "time_half_open": ({"start_ms": 2_000, "end_ms": 5_000}, 3, 5_000),
    "excluded_only": ({"review_status": "excluded"}, 1, 0),
    "confirmed_only": ({"review_status": "confirmed"}, 5, 10_000),
}


class TestExportFilters(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        core.DB = Path(self.tmp.name) / "transactions.sqlite"
        core.DEVICE_TOKEN = "test-device-key-1234567890"
        core.ADMIN_TOKEN = "test-admin-key-1234567890"
        self.client = TestClient(core.app)
        self.admin = {"X-Admin-Token": core.ADMIN_TOKEN}
        self._seed()

    def tearDown(self):
        self.client.close()
        self.tmp.cleanup()

    def _seed(self):
        with core.db_connection() as db:
            db.execute(
                "INSERT INTO categories(id,name,parent_id,is_builtin) "
                "VALUES('FOOD_COFFEE','咖啡','FOOD',0)")
            db.executemany(
                """INSERT INTO transactions(
                     event_id,timestamp_ms,amount_cents,currency,direction,
                     source,merchant,category,review_status)
                   VALUES(?,?,?,?,?,?,?,?,?)""",
                ROWS,
            )
            db.execute("INSERT INTO tags(name,key) VALUES('出差','出差')")
            tag_id = db.execute("SELECT id FROM tags WHERE name='出差'").fetchone()[0]
            ids = {
                row["event_id"]: row["id"]
                for row in db.execute("SELECT id,event_id FROM transactions")
            }
            db.executemany(
                "INSERT INTO transaction_tags(tx_id,tag_id) VALUES(?,?)",
                [(ids[event_id], tag_id) for event_id in sorted(TAGGED)],
            )

    def _get(self, params=None):
        response = self.client.get(
            "/api/v1/export/standard-csv", params=params, headers=self.admin)
        self.assertEqual(response.status_code, 200, response.text)
        return response

    def _csv_rows(self, params=None):
        text = self._get(params).content.decode("utf-8-sig")
        return list(csv.reader(io.StringIO(text)))

    def _xlsx_rows(self, params=None):
        query = dict(params or {})
        query["format"] = "xlsx"
        return xlsx_reader.read_rows(self._get(query).content)

    def test_csv_keeps_the_frozen_seven_column_contract(self):
        rows = self._csv_rows()

        self.assertEqual(
            ["timestamp_ms", "amount_cents", "currency", "direction",
             "source", "merchant", "category"],
            rows[0],
        )
        self.assertEqual(7, len(rows[0]))
        self.assertTrue(all(len(row) == 7 for row in rows))

    def test_csv_xlsx_and_app_fixture_agree_on_count_and_total(self):
        for name, (params, count, total_cents) in CASES.items():
            with self.subTest(name):
                data = self._csv_rows(params)[1:]
                self.assertEqual(count, len(data))

                sheet = self._xlsx_rows(params)
                self.assertEqual(count, len(sheet) - 2)
                self.assertEqual("合计", sheet[-1][0])
                self.assertEqual(f"{total_cents // 100}.{total_cents % 100:02d}",
                                 sheet[-1][3])

    def test_default_scope_includes_every_review_status(self):
        # Omitting review_status exports all statuses, including excluded and
        # possible duplicates. Totals still follow the bill-page rule.
        timestamps = [int(row[0]) for row in self._csv_rows()[1:]]

        self.assertEqual(
            [1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 7_000, 8_000],
            timestamps,
        )
        sheet = self._xlsx_rows()
        self.assertEqual("合计", sheet[-1][0])
        self.assertEqual("120.00", sheet[-1][3])

    def test_tag_filter_is_a_union(self):
        self.assertEqual(3, len(self._csv_rows({"tag": "出差"})) - 1)
        self.assertEqual(0, len(self._csv_rows({"tag": "不存在"})) - 1)

    def test_parent_category_includes_active_children(self):
        rows = self._csv_rows({"category": "FOOD"})

        self.assertEqual({1_000, 2_000, 4_000, 5_000}, {int(row[0]) for row in rows[1:]})

    def test_account_filter_uses_the_source_derived_account(self):
        rows = self._csv_rows({"account": "微信"})

        self.assertEqual([1_000, 4_000, 7_000], [int(row[0]) for row in rows[1:]])
        self.assertEqual(2, len(self._csv_rows({"account": "支付宝"})) - 1)

    def test_case_folding_handles_non_ascii_merchants_and_tags(self):
        with core.db_connection() as db:
            db.execute(
                """INSERT INTO transactions(
                     event_id,timestamp_ms,amount_cents,currency,direction,
                     source,merchant,category,review_status)
                   VALUES('accent',9000,900,'CNY','EXPENSE','MANUAL','CAFÉ','FOOD','confirmed')""")
            tx_id = db.execute(
                "SELECT id FROM transactions WHERE event_id='accent'").fetchone()[0]
            db.execute("INSERT INTO tags(name,key) VALUES('ReiseÖ','ReiseÖ')")
            tag_id = db.execute(
                "SELECT id FROM tags WHERE name='ReiseÖ'").fetchone()[0]
            db.execute(
                "INSERT INTO transaction_tags(tx_id,tag_id) VALUES(?,?)",
                (tx_id, tag_id),
            )

        for merchant in ("CAFÉ", "café"):
            with self.subTest(merchant=merchant):
                rows = self._csv_rows({"merchant": merchant})
                self.assertEqual(["9000"], [row[0] for row in rows[1:]])

        for tag in ("ReiseÖ", "reiseö"):
            with self.subTest(tag=tag):
                rows = self._csv_rows({"tag": tag})
                self.assertEqual(["9000"], [row[0] for row in rows[1:]])

    def test_row_limit_is_reported_as_422_instead_of_truncating(self):
        with patch.object(ledger_export, "MAX_ROWS", 2):
            response = self.client.get(
                "/api/v1/export/standard-csv", headers=self.admin)
        self.assertEqual(422, response.status_code)

    def test_invalid_review_status_is_422(self):
        response = self.client.get(
            "/api/v1/export/standard-csv", params={"review_status": "nope"},
            headers=self.admin)
        self.assertEqual(422, response.status_code)

    def test_unknown_format_is_422(self):
        response = self.client.get(
            "/api/v1/export/standard-csv", params={"format": "pdf"},
            headers=self.admin)
        self.assertEqual(422, response.status_code)

    def test_reversed_bounds_are_422(self):
        response = self.client.get(
            "/api/v1/export/standard-csv",
            params={"start_ms": 5_000, "end_ms": 1_000}, headers=self.admin)
        self.assertEqual(422, response.status_code)
        response = self.client.get(
            "/api/v1/export/standard-csv",
            params={"min_amount_cents": 5, "max_amount_cents": 1}, headers=self.admin)
        self.assertEqual(422, response.status_code)

    def test_xlsx_is_a_valid_minimal_ooxml_package(self):
        response = self._get({"format": "xlsx"})
        archive = zipfile.ZipFile(io.BytesIO(response.content))
        self.assertEqual(
            {
                "[Content_Types].xml",
                "_rels/.rels",
                "xl/workbook.xml",
                "xl/_rels/workbook.xml.rels",
                "xl/styles.xml",
                "xl/worksheets/sheet1.xml",
            },
            set(archive.namelist()),
        )
        for name in archive.namelist():
            ET.fromstring(archive.read(name))
        self.assertIn(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            response.headers["content-type"],
        )

    def test_xlsx_amounts_are_numeric_and_dates_are_date_cells(self):
        response = self._get({"format": "xlsx"})
        sheet = zipfile.ZipFile(io.BytesIO(response.content)) \
            .read("xl/worksheets/sheet1.xml").decode("utf-8")

        # First fixture row: 1970-01-01 Asia/Shanghai, numeric 10.00.
        self.assertIn('<c r="A2" s="3"><v>25569</v></c>', sheet)
        self.assertIn('<c r="D2" s="2"><v>10.00</v></c>', sheet)

    def test_xlsx_headers_mirror_the_app_export(self):
        sheet = self._xlsx_rows()

        self.assertEqual(
            ["日期", "时间", "类型", "金额（元）", "分类", "父分类",
             "商户", "账户", "来源", "标签", "审核状态", "币种", "备注"],
            sheet[0],
        )
        first = sheet[1]
        # Custom catalog keys fall back to the raw key, exactly like the App
        # CSV/xlsx writer; built-in keys use the Chinese label.
        self.assertEqual("FOOD_COFFEE", first[4])
        self.assertEqual("餐饮", first[5])
        self.assertEqual("微信", first[7])
        self.assertEqual("出差", first[9])
        self.assertEqual("已确认", first[10])
        self.assertEqual("CNY", first[11])
