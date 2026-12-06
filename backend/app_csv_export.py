"""Bill CSV export that matches the Android ``BillExport`` contract exactly.

Column order, Chinese labels, integer-cent formatting, RFC 4180 quoting,
UTF-8 BOM and CRLF line endings are copied from
``android/app/src/main/java/com/qingheng/app/billexport/BillExport.kt``.
The App export deliberately does not include currency, review status or a
formula-injection prefix, so neither does this exporter.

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


def export_csv(db: sqlite3.Connection, timezone_name: str = LOCAL_TIMEZONE) -> dict:
    """Return the CSV text, row count and SHA-256 of the exact UTF-8 bytes."""
    rows = db.execute("""SELECT timestamp_ms,amount_cents,direction,category,
                                merchant,source
                         FROM transactions
                         ORDER BY timestamp_ms DESC, id DESC
                         LIMIT ?""", (MAX_ROWS + 1,)).fetchall()
    if len(rows) > MAX_ROWS:
        raise ValueError(f"Ledger exceeds {MAX_ROWS} rows; export it over HTTP instead")
    zone = ZoneInfo(timezone_name)
    lines = ["﻿" + _join(HEADERS)]
    for row in rows:
        lines.append(_join((
            _timestamp(row["timestamp_ms"], zone),
            TYPE_LABELS.get(row["direction"], row["direction"]),
            _amount(row["amount_cents"]),
            CATEGORY_LABELS.get(row["category"], row["category"]),
            row["merchant"] or "",
            "",  # account: never uploaded by the sync protocol
            SOURCE_LABELS.get(row["source"], row["source"]),
            "",  # note: local-only on the device
        )))
    text = "\r\n".join(lines) + "\r\n"
    payload = text.encode("utf-8")
    return {
        "csv": text,
        "columns": list(HEADERS),
        "row_count": len(rows),
        "sha256": hashlib.sha256(payload).hexdigest(),
        "size_bytes": len(payload),
        "timezone": timezone_name,
        "filename_suffix": ".csv",
    }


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
