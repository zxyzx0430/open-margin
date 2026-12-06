"""Bill CSV export that matches the Android ``BillExport`` contract exactly.

Column order, Chinese labels, integer-cent formatting, RFC 4180 quoting,
UTF-8 BOM and CRLF line endings are copied from
``android/app/src/main/java/com/qingheng/app/billexport/BillExport.kt``.

The first eight columns are the frozen v1 contract. Four optional columns
(``标签,父分类,审核状态,币种``) are appended for v2 exports; they are on by
default so the MCP surface matches the App default, and
``include_optional_columns=False`` reproduces the v1 bytes exactly.

The backend ledger has no account or note columns (the sync protocol never
uploads local notes). Those two App columns are therefore emitted as empty
fields; every other column is populated from the same ledger row.
"""
from __future__ import annotations

import hashlib
import sqlite3
from datetime import datetime
from zoneinfo import ZoneInfo

from config import LOCAL_TIMEZONE

MAX_ROWS = 100_000
HEADERS = ("时间", "类型", "金额（元）", "分类", "商户", "账户", "来源", "备注")
OPTIONAL_HEADERS = ("标签", "父分类", "审核状态", "币种")
HEADERS_V2 = HEADERS + OPTIONAL_HEADERS

TYPE_LABELS = {"EXPENSE": "支出", "INCOME": "收入"}
CATEGORY_LABELS = {
    "FOOD": "餐饮",
    "TRANSPORT": "交通",
    "SHOPPING": "购物",
    "ENTERTAINMENT": "娱乐",
    "HOUSING": "住房",
    "UTILITIES": "水电",
    "HEALTH": "医疗",
    "EDUCATION": "教育",
    "SALARY": "工资",
    "BONUS": "奖金",
    "INVESTMENT": "理财",
    "INSURANCE": "保险",
    "GIFT": "红包",
    "TRANSFER": "转账",
    "OTHER": "其他",
}
SOURCE_LABELS = {
    "MANUAL": "手动",
    "ALIPAY": "支付宝",
    "WECHAT": "微信",
    "BANK_SMS": "银行短信",
    "OTHER": "其他来源",
}
REVIEW_STATUS_LABELS = {
    "unverified": "未审核",
    "confirmed": "已确认",
    "excluded": "已排除",
    "transfer": "转账",
    "refund": "退款",
    "possible_duplicate": "疑似重复",
    "duplicate": "重复",
}

MAX_TAG_NAME_LENGTH = 24
MAX_TAGS_PER_TRANSACTION = 20


def export_csv(db: sqlite3.Connection, timezone_name: str = LOCAL_TIMEZONE,
               include_optional_columns: bool = True) -> dict:
    """Return the CSV text, row count and SHA-256 of the exact UTF-8 bytes."""
    extra_columns = ",id,currency,review_status" if include_optional_columns else ""
    rows = db.execute(f"""SELECT timestamp_ms,amount_cents,direction,category,
                                merchant,source{extra_columns}
                         FROM transactions
                         ORDER BY timestamp_ms DESC, id DESC
                         LIMIT ?""", (MAX_ROWS + 1,)).fetchall()
    if len(rows) > MAX_ROWS:
        raise ValueError(f"Ledger exceeds the {MAX_ROWS}-row MCP export limit")

    tags_by_transaction = {}
    parent_by_category = {}
    name_by_category = {}
    if include_optional_columns and rows:
        tags_by_transaction = _tags_by_transaction(db, [row["id"] for row in rows])
        for category in db.execute(
                "SELECT id,name,parent_id FROM categories WHERE deleted_at_ms IS NULL"):
            name_by_category[category["id"]] = category["name"]
            if category["parent_id"]:
                parent_by_category[category["id"]] = category["parent_id"]

    zone = ZoneInfo(timezone_name)
    headers = HEADERS_V2 if include_optional_columns else HEADERS
    lines = ["﻿" + _join(headers)]
    for row in rows:
        cells = [
            _timestamp(row["timestamp_ms"], zone),
            TYPE_LABELS.get(row["direction"], row["direction"]),
            _amount(row["amount_cents"]),
            CATEGORY_LABELS.get(row["category"], row["category"]),
            row["merchant"] or "",
            "",  # account: never uploaded by the sync protocol
            SOURCE_LABELS.get(row["source"], row["source"]),
            "",  # note: local-only on the device
        ]
        if include_optional_columns:
            parent_key = parent_by_category.get(row["category"])
            cells.extend((
                _encode_tags(tags_by_transaction.get(row["id"], ())),
                name_by_category.get(parent_key, "") if parent_key else "",
                REVIEW_STATUS_LABELS.get(row["review_status"], row["review_status"] or "未审核"),
                _currency(row["currency"]),
            ))
        lines.append(_join(cells))
    text = "\r\n".join(lines) + "\r\n"
    payload = text.encode("utf-8")
    return {
        "csv": text,
        "columns": list(headers),
        "csv_contract_version": 2 if include_optional_columns else 1,
        "row_count": len(rows),
        "sha256": hashlib.sha256(payload).hexdigest(),
        "size_bytes": len(payload),
        "timezone": timezone_name,
        "filename_suffix": ".csv",
    }


def _tags_by_transaction(db: sqlite3.Connection, transaction_ids: list[int]) -> dict:
    """One IN-query per chunk, grouped in memory; never N+1 per ledger row."""
    grouped: dict[int, list[str]] = {}
    for start in range(0, len(transaction_ids), 500):
        chunk = transaction_ids[start:start + 500]
        placeholders = ",".join("?" for _ in chunk)
        for row in db.execute(
                f"""SELECT tt.tx_id AS transaction_id, t.name AS name
                    FROM transaction_tags tt
                    INNER JOIN tags t ON t.id = tt.tag_id
                    WHERE t.deleted_at_ms IS NULL
                      AND tt.tx_id IN ({placeholders})""", chunk):
            grouped.setdefault(row["transaction_id"], []).append(row["name"])
    return grouped


def _encode_tags(raw_names) -> str:
    """`|`-joined tags with backslash escaping, mirroring ``BillExport.encodeTags``."""
    names = []
    seen = set()
    for raw in raw_names:
        candidate = " ".join(str(raw).split())
        if (not candidate
                or len(candidate) > MAX_TAG_NAME_LENGTH
                or any(ord(char) < 32 for char in candidate)):
            continue
        key = candidate.lower()
        if key in seen:
            continue
        if len(names) >= MAX_TAGS_PER_TRANSACTION:
            break
        seen.add(key)
        names.append(candidate)
    names.sort(key=lambda name: (name.lower(), name))
    return "|".join(name.replace("\\", "\\\\").replace("|", "\\|") for name in names)


def _currency(raw: str | None) -> str:
    code = (raw or "").strip().upper()
    return code or "CNY"


def _join(cells) -> str:
    return ",".join(_escape(str(cell)) for cell in cells)


def _escape(value: str) -> str:
    if any(char in value for char in (",", '"', "\r", "\n")):
        return '"' + value.replace('"', '""') + '"'
    return value


def _timestamp(milliseconds: int, zone: ZoneInfo) -> str:
    return datetime.fromtimestamp(milliseconds // 1000, zone).strftime("%Y-%m-%d %H:%M:%S")


def _amount(cents: int) -> str:
    sign = "-" if cents < 0 else ""
    absolute = abs(int(cents))
    return f"{sign}{absolute // 100}.{absolute % 100:02d}"
