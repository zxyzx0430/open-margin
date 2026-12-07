"""Filtered ledger export for ``GET /api/v1/export/standard-csv``.

This module owns only that HTTP route. It deliberately does not touch
``wallos_ledger.export_month_csv`` (a different, Wallos-facing route) or the
MCP ``app_csv_export`` contract:

* ``format=csv`` keeps the route's existing seven-column import format
  (``timestamp_ms,amount_cents,currency,direction,source,merchant,category``)
  so an exported file still imports back unchanged. Filters only narrow which
  rows are written.
* ``format=xlsx`` is the human-readable workbook: the same thirteen Chinese
  columns, real date cells, numeric amounts and a final ``合计`` row.

Filter semantics mirror the Android export (``BillExportFilter``):

* time: ``start_ms <= timestamp_ms < end_ms`` (half-open, end day handled by
  the caller's next-midnight bound);
* merchant: trimmed, case-insensitive exact match;
* category: selecting an active parent also selects its active direct
  children; unknown or deleted keys stay exact;
* tags: union — a row matches when it carries any selected tag;
* account: the backend has no account column, so this is the source-derived
  account the App shows for auto-captured rows (WECHAT/ALIPAY/BANK_SMS);
* review status: defaults to confirmed+unverified, matching the App;
* amount: inclusive cents bounds.

The bill-page total rule is shared with ``ledgerTotals``:
``isLedgerTotalsCandidate`` is CNY only and excludes excluded/refund/
possible-duplicate/duplicate statuses; an EXPENSE in the TRANSFER category is
not added to the expense total. ``sync_deleted`` and local duplicate links do
not exist on the server, so there is nothing to exclude for them here.
"""
from __future__ import annotations

import csv
import io
import sqlite3
import zipfile
from dataclasses import dataclass
from datetime import date, datetime
from xml.sax.saxutils import escape as _xml_escape
from zoneinfo import ZoneInfo

import review_status
# The label maps and cell encoders are the App-compatible CSV contract's own
# helpers; reusing them keeps the xlsx cells from drifting away from CSV.
from app_csv_export import (
    CATEGORY_LABELS,
    MAX_ROWS,
    REVIEW_STATUS_LABELS as REVIEW_LABELS,
    SOURCE_LABELS,
    TYPE_LABELS,
    _amount,
    _currency,
    _encode_tags,
    _tags_by_transaction,
)
from config import LOCAL_TIMEZONE

MAX_FILTER_VALUES = 500

ALL_REVIEW_STATUSES = tuple(sorted(review_status.ALL))
NOT_COUNTED_IN_TOTALS = frozenset({
    review_status.EXCLUDED,
    review_status.REFUND,
    review_status.POSSIBLE_DUPLICATE,
    review_status.DUPLICATE,
})

UNASSIGNED_ACCOUNT = "未归类账户"

#: SQL mirror of ``AccountNormalization.effectiveAccount`` for rows without a
#: local account/note column.
ACCOUNT_EXPRESSION = (
    "CASE UPPER(TRIM(source))"
    " WHEN 'WECHAT' THEN '微信'"
    " WHEN 'ALIPAY' THEN '支付宝'"
    " WHEN 'BANK_SMS' THEN '银行卡'"
    f" ELSE '{UNASSIGNED_ACCOUNT}' END"
)

CSV_HEADERS = (
    "timestamp_ms",
    "amount_cents",
    "currency",
    "direction",
    "source",
    "merchant",
    "category",
)

XLSX_HEADERS = (
    "日期", "时间", "类型", "金额（元）", "分类", "父分类",
    "商户", "账户", "来源", "标签", "审核状态", "币种", "备注",
)

STYLE_DEFAULT = 0
STYLE_HEADER = 1
STYLE_CURRENCY = 2
STYLE_DATE = 3


class ExportFilterError(ValueError):
    """A query parameter cannot be turned into a ledger filter."""


@dataclass(frozen=True)
class ExportFilters:
    start_ms: int | None = None
    end_ms: int | None = None
    merchants: tuple[str, ...] = ()
    categories: tuple[str, ...] = ()
    tags: tuple[str, ...] = ()
    accounts: tuple[str, ...] = ()
    review_statuses: tuple[str, ...] = ALL_REVIEW_STATUSES
    min_amount_cents: int | None = None
    max_amount_cents: int | None = None


def filters_from_query(
    *,
    start_ms: int | None = None,
    end_ms: int | None = None,
    merchants: list[str] | None = None,
    categories: list[str] | None = None,
    tags: list[str] | None = None,
    accounts: list[str] | None = None,
    review_statuses: list[str] | None = None,
    min_amount_cents: int | None = None,
    max_amount_cents: int | None = None,
) -> ExportFilters:
    if start_ms is not None and end_ms is not None and start_ms > end_ms:
        raise ExportFilterError("start_ms must not be greater than end_ms")
    if (min_amount_cents is not None and max_amount_cents is not None
            and min_amount_cents > max_amount_cents):
        raise ExportFilterError(
            "min_amount_cents must not be greater than max_amount_cents")

    # Omitting review_status means "every status": the App no longer sends
    # this filter, while keeping the parameter preserves older callers.
    statuses = ALL_REVIEW_STATUSES if review_statuses is None \
        else _statuses(review_statuses)
    return ExportFilters(
        start_ms=start_ms,
        end_ms=end_ms,
        merchants=_values(merchants, "merchant", fold=True),
        categories=_values(categories, "category"),
        tags=_values(tags, "tag", fold=True),
        accounts=_values(accounts, "account"),
        review_statuses=statuses,
        min_amount_cents=min_amount_cents,
        max_amount_cents=max_amount_cents,
    )


def _statuses(values: list[str]) -> tuple[str, ...]:
    cleaned = []
    for raw in values:
        value = str(raw).strip()
        if value not in review_status.ALL:
            raise ExportFilterError(f"unknown review_status: {raw!r}")
        if value not in cleaned:
            cleaned.append(value)
    if not cleaned:
        raise ExportFilterError("review_status must name at least one status")
    return tuple(cleaned)


def _values(values: list[str] | None, name: str, fold: bool = False) -> tuple[str, ...]:
    if not values:
        return ()
    cleaned = []
    seen = set()
    for raw in values:
        value = str(raw).strip()
        if not value:
            continue
        key = value.lower() if fold else value
        if key in seen:
            continue
        seen.add(key)
        cleaned.append(key)
    if len(cleaned) > MAX_FILTER_VALUES:
        raise ExportFilterError(
            f"{name} accepts at most {MAX_FILTER_VALUES} values")
    return tuple(cleaned)


def normalize_account(raw: str | None) -> str:
    """Same normalisation as ``AccountNormalization.normalize``."""
    text = (raw or "").strip()
    if not text:
        return UNASSIGNED_ACCOUNT
    if text in ("微信支付", "微信零钱", "微信"):
        return "微信"
    if text in ("支付宝余额", "支付宝", "花呗", "蚂蚁花呗"):
        return "支付宝"
    if text == UNASSIGNED_ACCOUNT:
        return UNASSIGNED_ACCOUNT
    lowered = text.lower()
    if lowered in ("wechat", "wechat pay"):
        return "微信"
    if lowered in ("alipay", "huabei", "ant credit pay", "ant check later") \
            or "花呗" in text:
        return "支付宝"
    return text


def source_account(source: str | None) -> str:
    return {
        "WECHAT": "微信",
        "ALIPAY": "支付宝",
        "BANK_SMS": "银行卡",
    }.get((source or "").strip().upper(), UNASSIGNED_ACCOUNT)


def expand_category_keys(db: sqlite3.Connection, keys: tuple[str, ...]) -> tuple[str, ...]:
    """Expand each active top-level key to itself plus active direct children."""
    if not keys:
        return ()
    parent_by_id = {
        row["id"]: row["parent_id"]
        for row in db.execute(
            "SELECT id,parent_id FROM categories WHERE deleted_at_ms IS NULL")
    }
    expanded: list[str] = []
    for key in keys:
        branch = [key]
        if key in parent_by_id and parent_by_id[key] is None:
            branch.extend(child for child, parent in parent_by_id.items() if parent == key)
        for value in branch:
            if value not in expanded:
                expanded.append(value)
    return tuple(expanded)


def _sqlite_unicode_lower(value):
    """SQLite's built-in LOWER() only folds ASCII; this folds like Python."""
    return value.lower() if isinstance(value, str) else value


def fetch_rows(db: sqlite3.Connection, filters: ExportFilters) -> list[sqlite3.Row]:
    # Fold stored merchant/tag names with the same Unicode rules as
    # ``_values(..., fold=True)``; SQLite's LOWER() leaves e.g. É untouched,
    # so a stored "CAFÉ" would never match the caller's "café".
    db.create_function("unicode_lower", 1, _sqlite_unicode_lower, deterministic=True)
    where: list[str] = []
    params: list[object] = []
    if filters.start_ms is not None:
        where.append("timestamp_ms >= ?")
        params.append(filters.start_ms)
    if filters.end_ms is not None:
        where.append("timestamp_ms < ?")
        params.append(filters.end_ms)
    if filters.merchants:
        where.append(
            f"unicode_lower(TRIM(merchant)) IN ({_placeholders(filters.merchants)})")
        params.extend(filters.merchants)
    categories = expand_category_keys(db, filters.categories)
    if categories:
        where.append(f"category IN ({_placeholders(categories)})")
        params.extend(categories)
    if filters.tags:
        where.append(
            "id IN (SELECT tt.tx_id FROM transaction_tags tt"
            " INNER JOIN tags t ON t.id = tt.tag_id"
            " WHERE t.deleted_at_ms IS NULL"
            f" AND unicode_lower(t.name) IN ({_placeholders(filters.tags)}))")
        params.extend(filters.tags)
    if filters.accounts:
        normalized = tuple(normalize_account(value) for value in filters.accounts)
        where.append(f"{ACCOUNT_EXPRESSION} IN ({_placeholders(normalized)})")
        params.extend(normalized)
    where.append(f"review_status IN ({_placeholders(filters.review_statuses)})")
    params.extend(filters.review_statuses)
    if filters.min_amount_cents is not None:
        where.append("amount_cents >= ?")
        params.append(filters.min_amount_cents)
    if filters.max_amount_cents is not None:
        where.append("amount_cents <= ?")
        params.append(filters.max_amount_cents)

    sql = (
        "SELECT id,timestamp_ms,amount_cents,currency,direction,source,"
        "merchant,category,review_status FROM transactions"
        f" WHERE {' AND '.join(where)}"
        " ORDER BY timestamp_ms ASC, id ASC LIMIT ?"
    )
    rows = db.execute(sql, (*params, MAX_ROWS + 1)).fetchall()
    if len(rows) > MAX_ROWS:
        raise ExportFilterError(
            f"Ledger exceeds the {MAX_ROWS}-row export limit")
    return rows


def _placeholders(values) -> str:
    return ",".join("?" for _ in values)


def _counted_in_totals(row: sqlite3.Row) -> bool:
    return (
        row["currency"] == "CNY"
        and row["review_status"] not in NOT_COUNTED_IN_TOTALS
    )


def summarize(rows: list[sqlite3.Row]) -> dict:
    expense = 0
    income = 0
    for row in rows:
        if not _counted_in_totals(row):
            continue
        if row["direction"] == "EXPENSE":
            if row["category"] != "TRANSFER":
                expense += row["amount_cents"]
        elif row["direction"] == "INCOME":
            income += row["amount_cents"]
    return {
        "count": len(rows),
        "expense_cents": expense,
        "income_cents": income,
        "total_cents": expense + income,
    }


def to_csv(rows: list[sqlite3.Row]) -> str:
    """The route's frozen seven-column format, including BOM and CRLF."""
    output = io.StringIO()
    writer = csv.writer(output)
    writer.writerow(CSV_HEADERS)
    for row in rows:
        cells = [
            row["timestamp_ms"],
            row["amount_cents"],
            row["currency"],
            row["direction"],
            row["source"],
            row["merchant"],
            row["category"],
        ]
        for column in (5, 6):
            if str(cells[column]).startswith(("=", "+", "-", "@")):
                cells[column] = "'" + str(cells[column])
        writer.writerow(cells)
    return "﻿" + output.getvalue()


def to_xlsx(
    db: sqlite3.Connection,
    rows: list[sqlite3.Row],
    summary: dict,
    timezone_name: str = LOCAL_TIMEZONE,
) -> bytes:
    zone = ZoneInfo(timezone_name)
    tags_by_transaction = _tags_by_transaction(db, [row["id"] for row in rows]) if rows else {}
    category_rows = {
        row["id"]: row
        for row in db.execute("SELECT id,name,parent_id FROM categories WHERE deleted_at_ms IS NULL")
    }

    body: list[str] = [_row(1, [
        _inline(_column_name(index) + "1", header, STYLE_HEADER)
        for index, header in enumerate(XLSX_HEADERS)
    ])]
    for offset, row in enumerate(rows):
        number = offset + 2
        stamp = datetime.fromtimestamp(row["timestamp_ms"] // 1000, zone)
        category_row = category_rows.get(row["category"])
        parent_key = category_row["parent_id"] if category_row is not None else None
        parent_name = category_rows[parent_key]["name"] \
            if parent_key in category_rows else ""
        values = (
            _number(f"A{number}", _excel_serial(stamp.date()), STYLE_DATE),
            _inline(f"B{number}", stamp.strftime("%H:%M:%S")),
            _inline(f"C{number}", TYPE_LABELS.get(row["direction"], row["direction"])),
            _number(f"D{number}", _amount(row["amount_cents"]), STYLE_CURRENCY),
            _inline(f"E{number}", CATEGORY_LABELS.get(row["category"], row["category"])),
            _inline(f"F{number}", parent_name),
            _inline(f"G{number}", row["merchant"] or ""),
            _inline(f"H{number}", source_account(row["source"])),
            _inline(f"I{number}", SOURCE_LABELS.get(row["source"], row["source"])),
            _inline(f"J{number}", _encode_tags(tags_by_transaction.get(row["id"], ()))),
            _inline(f"K{number}", REVIEW_LABELS.get(
                row["review_status"], row["review_status"] or "未审核")),
            _inline(f"L{number}", _currency(row["currency"])),
            _inline(f"M{number}", ""),
        )
        body.append(_row(number, values))

    total_number = len(rows) + 2
    body.append(_row(total_number, [
        _inline(f"A{total_number}", "合计", STYLE_HEADER),
        _number(f"D{total_number}", _amount(summary["total_cents"]), STYLE_CURRENCY),
    ]))
    return _zip({
        "[Content_Types].xml": _content_types(),
        "_rels/.rels": _root_relationships(),
        "xl/workbook.xml": _workbook(),
        "xl/_rels/workbook.xml.rels": _workbook_relationships(),
        "xl/styles.xml": _styles(),
        "xl/worksheets/sheet1.xml": _worksheet(body, total_number),
    })


def _excel_serial(day: date) -> int:
    """Excel's 1900 date system counts days from 1899-12-30."""
    return day.toordinal() - date(1899, 12, 30).toordinal()


def _worksheet(rows: list[str], last_row: int) -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
        f'<dimension ref="A1:M{last_row}"/>'
        f'<sheetData>{"".join(rows)}</sheetData>'
        '</worksheet>'
    )


def _row(number: int, cells: list[str]) -> str:
    return f'<row r="{number}">{"".join(cells)}</row>'


def _inline(reference: str, value: str, style: int = STYLE_DEFAULT) -> str:
    style_attribute = "" if style == STYLE_DEFAULT else f' s="{style}"'
    return (
        f'<c r="{reference}"{style_attribute} t="inlineStr"><is>'
        f'<t xml:space="preserve">{_escape_xml(value)}</t></is></c>'
    )


def _number(reference: str, value: object, style: int) -> str:
    return f'<c r="{reference}" s="{style}"><v>{value}</v></c>'


def _column_name(index: int) -> str:
    value = index + 1
    name = []
    while value > 0:
        value, remainder = divmod(value - 1, 26)
        name.append(chr(ord("A") + remainder))
    return "".join(reversed(name))


def _escape_xml(value: object) -> str:
    text = "".join(
        character
        for character in str(value)
        if character in "\t\n\r" or ord(character) >= 0x20
    )
    return _xml_escape(text)


def _zip(parts: dict[str, str]) -> bytes:
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in parts.items():
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, content.encode("utf-8"))
    return output.getvalue()


def _content_types() -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>'
        '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>'
        '<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>'
        '</Types>'
    )


def _root_relationships() -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>'
        '</Relationships>'
    )


def _workbook() -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"'
        ' xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">'
        '<sheets><sheet name="账单" sheetId="1" r:id="rId1"/></sheets>'
        '</workbook>'
    )


def _workbook_relationships() -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>'
        '<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>'
        '</Relationships>'
    )


def _styles() -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
        '<numFmts count="2">'
        '<numFmt numFmtId="164" formatCode="¥#,##0.00"/>'
        '<numFmt numFmtId="165" formatCode="yyyy-mm-dd"/>'
        '</numFmts>'
        '<fonts count="2">'
        '<font><sz val="11"/><name val="Calibri"/></font>'
        '<font><b/><sz val="11"/><name val="Calibri"/></font>'
        '</fonts>'
        '<fills count="2">'
        '<fill><patternFill patternType="none"/></fill>'
        '<fill><patternFill patternType="gray125"/></fill>'
        '</fills>'
        '<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>'
        '<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>'
        '<cellXfs count="4">'
        '<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>'
        '<xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>'
        '<xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>'
        '<xf numFmtId="165" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>'
        '</cellXfs>'
        '<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>'
        '</styleSheet>'
    )
