"""MCP import preview/execute and App-compatible CSV export (AC-20261206-8/9)."""
import io
import json
import sqlite3
import tempfile
import unittest
import unittest.mock
import zipfile
from pathlib import Path

import app as core
import app_csv_export
import mcp_access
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

import transaction_import

TS = 1791756000000


def _xlsx(rows: list[list[str]]) -> bytes:
    """Build a minimal single-sheet XLSX with inline strings."""
    def cell(column: int, row: int, value: str) -> str:
        name = ""
        index = column
        while True:
            name = chr(ord("A") + index % 26) + name
            index = index // 26 - 1
            if index < 0:
                break
        return (f'<c r="{name}{row}" t="inlineStr"><is><t>{value}</t></is></c>')
    sheet_rows = "".join(
        f'<row r="{index}">' + "".join(cell(column, index, value)
                                       for column, value in enumerate(values)) + "</row>"
        for index, values in enumerate(rows, start=1))
    sheet = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
             '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
             f"<sheetData>{sheet_rows}</sheetData></worksheet>")
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w") as archive:
        archive.writestr("xl/worksheets/sheet1.xml", sheet)
    return output.getvalue()


class MCPImportExportTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="openmargin-ac8-")
        core.DB = Path(self.tmp.name) / "transactions.sqlite3"
        core.ADMIN_TOKEN = "test-admin-key-1234567890"
        import hashlib
        identity = f"{TS}|1234|CNY|EXPENSE|MANUAL|Existing Cafe"
        event_id = "csv:" + hashlib.sha256(identity.encode()).hexdigest()
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,1234,'CNY','EXPENSE','MANUAL','FOOD',
                       'Existing Cafe','confirmed')""", (event_id, TS))

    def tearDown(self):
        self.tmp.cleanup()

    def count(self):
        with core.db_connection() as db:
            return db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0]

    def csv(self, rows):
        header = "timestamp_ms,amount_cents,currency,direction,merchant,source,category\n"
        return (header + "\n".join(rows) + "\n").encode("utf-8")

    def preview(self, data, filename="bill.csv"):
        return svc.preview_import(__import__("base64").b64encode(data).decode(),
                                          filename)

    def execute(self, data, filename="bill.csv"):
        return svc.execute_import(__import__("base64").b64encode(data).decode(),
                                          filename)

    def test_preview_never_writes_and_execute_matches_preview_groups(self):
        data = self.csv([
            f"{TS + 1000},500,CNY,EXPENSE,New Shop,WECHAT,FOOD",
            f"{TS},1234,CNY,EXPENSE,Existing Cafe,MANUAL,FOOD",
            f"{TS + 2000},0,CNY,EXPENSE,Bad Shop,NOT_A_SOURCE,FOOD",
            f"{TS + 3000},700,CNY,EXPENSE,Alipay Shop,ALIPAY,",
        ])
        before = self.count()
        preview = self.preview(data)
        self.assertTrue(preview["dry_run"], preview)
        self.assertEqual(preview["total_rows"], 4)
        self.assertEqual((preview["valid"], preview["duplicates"], preview["invalid_rows"]),
                         (2, 1, 1))
        self.assertEqual([row["status"] for row in preview["rows"]],
                         ["valid", "duplicate", "error", "valid"])
        self.assertEqual(preview["rows"][1]["reason"], "already exists")
        self.assertIn("source must be one of", preview["rows"][2]["reason"])
        self.assertEqual(self.count(), before, "preview wrote to the ledger")

        result = self.execute(data)
        self.assertFalse(result["dry_run"])
        self.assertRegex(result["operation_id"], r"^imp_[0-9a-f]{32}$")
        self.assertEqual((result["valid"], result["duplicates"], result["invalid_rows"]),
                         (preview["valid"], preview["duplicates"], preview["invalid_rows"]))
        self.assertEqual([row["status"] for row in result["rows"]],
                         [row["status"] for row in preview["rows"]])
        self.assertEqual(self.count(), before + 2)
        with core.db_connection() as db:
            operation = db.execute("SELECT * FROM import_operations WHERE operation_id=?",
                                   (result["operation_id"],)).fetchone()
            links = db.execute("""SELECT record_id FROM import_operation_records
                WHERE operation_id=? AND record_kind='transaction'""",
                (result["operation_id"],)).fetchall()
        self.assertEqual((operation["kind"], operation["total_rows"],
                          operation["written_rows"], operation["duplicate_rows"],
                          operation["error_rows"]),
                         ("transaction_import", 4, 2, 1, 1))
        self.assertEqual({row[0] for row in links},
                         {row["transaction_id"] for row in result["rows"]
                          if row["status"] == "valid"})

    def test_execute_twice_is_idempotent_for_the_ledger(self):
        data = self.csv([f"{TS + 1000},500,CNY,EXPENSE,Replay Shop,WECHAT,FOOD"])
        first = self.execute(data)
        second = self.execute(data)
        self.assertEqual(first["valid"], 1)
        self.assertEqual(second["valid"], 0)
        self.assertEqual(second["duplicates"], 1)
        self.assertEqual(self.count(), 2)

    def test_xlsx_uses_the_same_columns_and_classification(self):
        data = _xlsx([
            ["timestamp_ms", "amount_cents", "currency", "direction", "merchant",
             "source", "category"],
            [str(TS + 4000), "900", "CNY", "EXPENSE", "Workbook Shop", "BANK_SMS", "SHOPPING"],
            [str(TS + 5000), "not-a-number", "CNY", "EXPENSE", "Broken", "WECHAT", "FOOD"],
        ])
        preview = self.preview(data, "bill.xlsx")
        self.assertEqual(preview["format"], "xlsx")
        self.assertEqual((preview["valid"], preview["invalid_rows"]), (1, 1))
        self.assertEqual(preview["rows"][0]["status"], "valid")
        self.assertIn("amount_cents must be an integer", preview["rows"][1]["reason"])
        result = self.execute(data, "bill.xlsx")
        self.assertEqual(result["valid"], 1)
        self.assertEqual(self.count(), 2)

    def test_xlsx_reads_shared_strings_and_cached_values_from_preferred_sheet(self):
        from xlsx_reader import read_rows

        output = io.BytesIO()
        with zipfile.ZipFile(output, "w") as archive:
            archive.writestr("xl/worksheets/extra.xml",
                             "<worksheet><sheetData><row><c><v>wrong sheet</v></c></row></sheetData></worksheet>")
            archive.writestr("xl/worksheets/sheet1.xml", """
                <worksheet><sheetData><row r="2">
                    <c r="A2" t="s"><v>0</v></c>
                    <c r="C2"><f>23+7</f><v>30</v></c>
                    <c r="D2" t="b"><v>1</v></c>
                </row></sheetData></worksheet>
            """)
            archive.writestr("xl/sharedStrings.xml", "<sst><si><r><t>Ledger </t></r><r><t>shop</t></r></si></sst>")
            archive.writestr("docProps/core.xml", "<properties/>")
        self.assertEqual(read_rows(output.getvalue()), [[], ["Ledger shop", "", "30", "TRUE"]])

    def test_xlsx_rejects_a_dtd_instead_of_expanding_entities(self):
        sheet = ('<?xml version="1.0"?>'
                 '<!DOCTYPE worksheet [<!ENTITY boom "boom">]>'
                 '<worksheet xmlns="http://schemas.openxmlformats.org/'
                 'spreadsheetml/2006/main"><sheetData/></worksheet>')
        output = io.BytesIO()
        with zipfile.ZipFile(output, "w") as archive:
            archive.writestr("xl/worksheets/sheet1.xml", sheet)
        result = self.preview(output.getvalue(), "bill.xlsx")
        self.assertIn("must not contain a DTD", result["error"])
        self.assertEqual(self.count(), 1)

    def test_xlsx_rejects_out_of_range_column(self):
        sheet = ('<?xml version="1.0" encoding="UTF-8"?>'
                 '<worksheet xmlns="http://schemas.openxmlformats.org/'
                 'spreadsheetml/2006/main"><sheetData>'
                 '<row r="1"><c r="ZZZZZZ1" t="inlineStr"><is><t>far</t></is></c></row>'
                 '</sheetData></worksheet>')
        output = io.BytesIO()
        with zipfile.ZipFile(output, "w") as archive:
            archive.writestr("xl/worksheets/sheet1.xml", sheet)
        result = self.preview(output.getvalue(), "bill.xlsx")
        self.assertIn("outside the supported range", result["error"])

    def test_xlsx_rejects_an_oversized_sheet_instead_of_truncating(self):
        data = _xlsx([
            ["timestamp_ms", "amount_cents", "currency", "direction", "merchant",
             "source", "category"],
            [str(TS + 4000), "100", "CNY", "EXPENSE", "One", "WECHAT", "FOOD"],
            [str(TS + 5000), "200", "CNY", "EXPENSE", "Two", "WECHAT", "FOOD"],
            [str(TS + 6000), "300", "CNY", "EXPENSE", "Three", "WECHAT", "FOOD"],
        ])
        with unittest.mock.patch.object(transaction_import, "MAX_ROWS", 2):
            result = self.preview(data, "bill.xlsx")
        self.assertIn("Too many rows", result["error"])
        self.assertEqual(self.count(), 1)

    def test_same_file_external_id_is_duplicate_in_preview_and_execute(self):
        header = ("timestamp_ms,amount_cents,currency,direction,merchant,source,"
                  "category,external_id\n")
        data = (header
                + f"{TS + 7000},100,CNY,EXPENSE,Shop A,ALIPAY,FOOD,ext-1\n"
                + f"{TS + 8000},200,CNY,EXPENSE,Shop B,ALIPAY,FOOD,ext-1\n").encode()
        preview = self.preview(data)
        self.assertEqual((preview["valid"], preview["duplicates"]), (1, 1))
        self.assertEqual([row["status"] for row in preview["rows"]],
                         ["valid", "duplicate"])
        self.assertIn("duplicate external_id", preview["rows"][1]["reason"])
        result = self.execute(data)
        self.assertEqual([row["status"] for row in result["rows"]],
                         [row["status"] for row in preview["rows"]])
        self.assertEqual(self.count(), 2)

    def test_tombstoned_row_is_reported_and_not_reinserted(self):
        data = self.csv([f"{TS + 1000},500,CNY,EXPENSE,Tombstone Shop,WECHAT,FOOD"])
        result = self.execute(data)
        event_id = result["rows"][0]["event_id"]
        with core.db_connection() as db:
            db.execute("""INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
                          VALUES(?,'delete',NULL,?)""", (event_id, TS))
        preview = self.preview(data)
        self.assertEqual(preview["valid"], 0)
        self.assertEqual(preview["skipped_deleted"], 1)
        self.assertEqual(preview["rows"][0]["status"], "duplicate")
        self.assertIn("tombstone", preview["rows"][0]["reason"])
        self.assertEqual(self.count(), 2)

    def test_whole_file_errors_are_reported_without_writing(self):
        missing = svc.preview_import(
            __import__("base64").b64encode(b"merchant\nshop\n").decode(), "bill.csv")
        self.assertIn("Missing required columns", missing["error"])
        invalid = svc.preview_import("not-base64!!", "bill.csv")
        self.assertIn("not valid base64", invalid["error"])
        self.assertEqual(self.count(), 1)

    def test_csv_export_matches_the_app_contract(self):
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES('export:food',?,'1234','CNY','EXPENSE','WECHAT','FOOD',
                       'Cafe, "A"','confirmed')""", (TS + 2000,))
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES('export:salary',?,'500000','CNY','INCOME','BANK_SMS','SALARY',
                       'Employer','confirmed')""", (TS + 3000,))
        result = svc.export_transactions_csv(include_optional_columns=False)
        self.assertEqual(result["columns"],
                         ["时间", "类型", "金额（元）", "分类", "商户", "账户", "来源", "备注"])
        self.assertEqual(result["csv_contract_version"], 1)
        self.assertEqual(result["row_count"], 3)
        text = result["csv"]
        self.assertTrue(text.startswith("﻿时间,类型,金额（元）,分类,商户,账户,来源,备注\r\n"))
        self.assertTrue(text.endswith("\r\n"))
        lines = text.split("\r\n")
        # Newest first; the seed row is oldest.
        self.assertEqual(lines[1], "2026-10-12 06:00:03,收入,5000.00,工资,Employer,,银行短信,")
        self.assertEqual(lines[2], '2026-10-12 06:00:02,支出,12.34,餐饮,"Cafe, ""A""",,微信,')
        self.assertEqual(lines[3], "2026-10-12 06:00:00,支出,12.34,餐饮,Existing Cafe,,手动,")
        import hashlib
        self.assertEqual(result["sha256"], hashlib.sha256(text.encode("utf-8")).hexdigest())
        self.assertEqual(result["size_bytes"], len(text.encode("utf-8")))

    def test_export_does_not_filter_review_status(self):
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES('export:excluded',?,'100','CNY','EXPENSE','MANUAL','OTHER',
                       'Excluded','excluded')""", (TS + 4000,))
        result = svc.export_transactions_csv(include_optional_columns=False)
        self.assertEqual(result["row_count"], 2)
        self.assertIn("Excluded", result["csv"])

    def test_csv_export_v2_appends_optional_columns(self):
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES('export:coffee',?,'4500','USD','EXPENSE','MANUAL','咖啡',
                       'Coffee Shop','confirmed')""", (TS + 5000,))
            tx_id = db.execute(
                "SELECT id FROM transactions WHERE event_id='export:coffee'").fetchone()[0]
            db.execute("""INSERT INTO categories(id,name,parent_id,is_builtin)
                          VALUES('咖啡','咖啡','FOOD',0)""")
            for name in ("a|b", "c\\d"):
                db.execute("INSERT INTO tags(name) VALUES(?)", (name,))
            db.execute("""INSERT INTO transaction_tags(tx_id,tag_id)
                          SELECT ?,id FROM tags""", (tx_id,))
        result = svc.export_transactions_csv()
        self.assertEqual(result["csv_contract_version"], 2)
        self.assertEqual(result["columns"],
                         ["时间", "类型", "金额（元）", "分类", "商户", "账户", "来源", "备注",
                          "标签", "父分类", "审核状态", "币种"])
        lines = result["csv"].split("\r\n")
        self.assertEqual(lines[0], "﻿时间,类型,金额（元）,分类,商户,账户,来源,备注,"
                                   "标签,父分类,审核状态,币种")
        self.assertEqual(lines[1], "2026-10-12 06:00:05,支出,45.00,咖啡,Coffee Shop,,"
                                   "手动,,a\\|b|c\\\\d,餐饮,已确认,USD")

    def test_new_tools_have_explicit_scopes(self):
        self.assertEqual(mcp_access.required_scope(
            {"method": "tools/call", "params": {"name": "preview_import", "arguments": {}}}),
            "finance:read")
        self.assertEqual(mcp_access.required_scope(
            {"method": "tools/call", "params": {"name": "execute_import", "arguments": {}}}),
            "finance:write")
        self.assertEqual(mcp_access.required_scope(
            {"method": "tools/call", "params": {"name": "export_transactions_csv",
                                                "arguments": {}}}),
            "finance:read")


if __name__ == "__main__":
    unittest.main()
