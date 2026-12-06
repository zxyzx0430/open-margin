"""Shared transaction import used by the HTTP route and the MCP tools.

The parser is the existing normalized ledger CSV contract from
``features.py``; this module only splits it into preview and execute phases so
both callers classify rows with exactly the same rules. XLSX input uses the
same header names and the dependency-free reader in ``xlsx_reader``.

Preview performs reads only. Execute assumes the caller already holds
``BEGIN IMMEDIATE`` and writes each valid row through the same event-id
deduplication and sync_v2 tombstone rules as the original HTTP route.
"""
from __future__ import annotations

import csv
import hashlib
import io
import sqlite3
import time
from collections import defaultdict

from xlsx_reader import XlsxError, read_rows

MAX_BYTES = 3_000_000
MAX_ROWS = 10_000
REQUIRED_COLUMNS = ("timestamp_ms", "amount_cents", "currency",
                    "direction", "merchant", "source")
VALID_SOURCES = {"WECHAT", "ALIPAY", "BANK_SMS", "MANUAL", "OTHER"}
VALID_DIRECTIONS = {"EXPENSE", "INCOME"}


class ImportRejected(ValueError):
    """Whole-file rejection (bad encoding, missing columns, too large)."""


class ImportTooLarge(ImportRejected):
    """The request exceeds the row or byte limit."""


def decode_rows(data: bytes, filename: str = "") -> tuple[list[dict], str]:
    """Decode CSV/XLSX bytes into dict rows plus the detected format name."""
    if len(data) > MAX_BYTES:
        raise ImportTooLarge(f"Import file exceeds {MAX_BYTES} bytes")
    is_xlsx = filename.lower().endswith(".xlsx") or data[:4] == b"PK\x03\x04"
    if is_xlsx:
        try:
            # Read one row past the data limit so _table_to_rows can reject an
            # oversized workbook instead of silently truncating it.
            table = read_rows(data, MAX_ROWS + 2)
        except XlsxError as exc:
            raise ImportRejected(str(exc)) from exc
        return _table_to_rows(table), "xlsx"
    try:
        text = data.decode("utf-8-sig")
    except UnicodeDecodeError as exc:
        raise ImportRejected("Only UTF-8/UTF-8-BOM CSV supported") from exc
    try:
        reader = csv.DictReader(io.StringIO(text))
        fieldnames = reader.fieldnames or []
        rows = []
        for row in reader:
            if len(rows) >= MAX_ROWS:
                raise ImportTooLarge("Too many rows")
            rows.append(row)
    except csv.Error as exc:
        raise ImportRejected(f"Invalid CSV: {exc}") from exc
    _require_columns(fieldnames)
    return rows, "csv"


def _table_to_rows(table: list[list[str]]) -> list[dict]:
    if not table:
        return []
    header = [str(value or "").strip() for value in table[0]]
    _require_columns(header)
    rows: list[dict] = []
    for values in table[1:]:
        if not any(str(value or "").strip() for value in values):
            continue
        rows.append({name: (values[index] if index < len(values) else "")
                     for index, name in enumerate(header) if name})
    if len(rows) > MAX_ROWS:
        raise ImportTooLarge("Too many rows")
    return rows


def _require_columns(fieldnames) -> None:
    missing = sorted(set(REQUIRED_COLUMNS) - set(fieldnames or ()))
    if missing:
        raise ImportRejected("Missing required columns: " + ",".join(missing))


def preview(db: sqlite3.Connection, data: bytes, filename: str = "") -> dict:
    """Classify every row without writing anything."""
    rows, file_format = decode_rows(data, filename)
    return _classify(db, rows, file_format=file_format, apply=False,
                     filename=filename, now_ms=0)


def execute(db: sqlite3.Connection, data: bytes, filename: str = "",
            *, operation_id: str | None = None,
            principal: str = "local-stdio") -> dict:
    """Insert valid rows. The caller must hold ``BEGIN IMMEDIATE``."""
    rows, file_format = decode_rows(data, filename)
    return _classify(db, rows, file_format=file_format, apply=True,
                     filename=filename, operation_id=operation_id,
                     principal=principal)


def import_parsed_rows(db: sqlite3.Connection, rows: list[dict], *,
                       file_format: str = "csv", filename: str = "",
                       operation_id: str | None = None,
                       principal: str = "local-stdio") -> dict:
    """Insert already-decoded rows (used by the legacy HTTP route)."""
    return _classify(db, rows, file_format=file_format, apply=True,
                     filename=filename, operation_id=operation_id,
                     principal=principal)


def _classify(db: sqlite3.Connection, rows: list[dict], *, file_format: str,
              apply: bool, filename: str, now_ms: int = 0,
              operation_id: str | None = None,
              principal: str = "local-stdio") -> dict:
    if len(rows) > MAX_ROWS:
        raise ImportTooLarge("Too many rows")
    from sync_v2 import latest
    import import_operations

    operation_id = operation_id or import_operations.new_operation_id("imp")
    now_ms = now_ms or int(time.time() * 1000)
    occurrences: dict[str, int] = defaultdict(int)
    accepted: set[str] = set()
    results: list[dict] = []
    inserted_ids: list[int] = []
    valid = duplicates = invalid = skipped_deleted = 0

    for index, row in enumerate(rows):
        row_number = index + 2
        values, reason = _validate(row)
        if reason is not None:
            invalid += 1
            results.append({"row": row_number, "status": "error", "reason": reason})
            continue

        timestamp, amount, currency, direction, source, category, merchant, external_id = values
        if external_id:
            identity = f"external:{source}:{external_id}"
        else:
            identity = "|".join([str(timestamp), str(amount), currency,
                                 direction, source, merchant])
        dedup = "csv:" + hashlib.sha256(identity.encode()).hexdigest()
        occurrences[dedup] += 1
        if not external_id and occurrences[dedup] > 1:
            dedup += f":{occurrences[dedup]}"

        previous = latest(db, dedup)
        if previous is not None and previous["action"] == "delete":
            skipped_deleted += 1
            results.append({"row": row_number, "status": "duplicate",
                            "event_id": dedup,
                            "reason": "previously deleted (tombstone); not imported"})
            continue

        if apply:
            if dedup in accepted:
                duplicates += 1
                results.append({"row": row_number, "status": "duplicate",
                                "event_id": dedup,
                                "reason": "duplicate external_id in this file"})
                continue
            cursor = db.execute("""INSERT OR IGNORE INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES (?,?,?,?,?,?,?,?,?)""",
                (dedup, timestamp, amount, currency, direction, source,
                 category, merchant, "unverified"))
            if cursor.rowcount == 1:
                valid += 1
                accepted.add(dedup)
                transaction_id = int(cursor.lastrowid)
                inserted_ids.append(transaction_id)
                results.append({"row": row_number, "status": "valid",
                                "event_id": dedup,
                                "transaction_id": transaction_id})
            else:
                duplicates += 1
                results.append({"row": row_number, "status": "duplicate",
                                "event_id": dedup, "reason": "already exists"})
        else:
            exists = db.execute("SELECT 1 FROM transactions WHERE event_id=?",
                                (dedup,)).fetchone() is not None
            if exists or dedup in accepted:
                duplicates += 1
                results.append({"row": row_number, "status": "duplicate",
                                "event_id": dedup,
                                "reason": "already exists" if exists
                                          else "duplicate external_id in this file"})
            else:
                valid += 1
                accepted.add(dedup)
                results.append({"row": row_number, "status": "valid",
                                "event_id": dedup})

    if apply:
        import_operations.create(
            db, operation_id=operation_id, kind="transaction_import",
            created_at_ms=now_ms, source_name=filename,
            total_rows=len(rows), written_rows=valid,
            duplicate_rows=duplicates, error_rows=invalid,
            details={"format": file_format})
        import_operations.link(db, operation_id, "transaction", inserted_ids)
        import undo_operations
        undo_operations.register(db, operation_id=operation_id, kind="import",
                                 principal=principal, created_at_ms=now_ms)

    return {
        "dry_run": not apply,
        "operation_id": None if not apply else operation_id,
        "format": file_format,
        "total_rows": len(rows),
        "valid": valid,
        "duplicates": duplicates,
        "skipped_deleted": skipped_deleted,
        "duplicate_total": duplicates + skipped_deleted,
        "invalid_rows": invalid,
        "rows": results,
    }


def _validate(row: dict):
    """Return ((timestamp, amount, currency, direction, source, category,
    merchant, external_id), None) or (None, reason)."""
    for name in REQUIRED_COLUMNS:
        if name == "merchant":
            # An empty merchant is valid: the ledger keeps an empty string.
            continue
        value = row.get(name)
        if value is None or str(value).strip() == "":
            return None, f"missing required value: {name}"
    try:
        timestamp = int(row["timestamp_ms"])
    except (TypeError, ValueError):
        return None, "timestamp_ms must be an integer"
    try:
        amount = int(row["amount_cents"])
    except (TypeError, ValueError):
        return None, "amount_cents must be an integer"
    if not (946684800000 < timestamp < 4102444800000):
        return None, "timestamp_ms is outside the supported range"
    if not (0 <= amount <= 100_000_000_000):
        return None, "amount_cents is outside the supported range"
    source = str(row["source"])
    if source not in VALID_SOURCES:
        return None, "source must be one of " + ", ".join(sorted(VALID_SOURCES))
    direction = str(row["direction"])
    if direction not in VALID_DIRECTIONS:
        return None, "direction must be EXPENSE or INCOME"
    currency = str(row["currency"]).upper()
    if len(currency) != 3 or not currency.isalpha() or not currency.isascii():
        return None, "currency must be a 3-letter code"
    merchant = str(row.get("merchant") or "")[:140]
    category = str(row.get("category") or "OTHER")[:45]
    external_id = str(row.get("external_id") or "").strip()
    return (timestamp, amount, currency, direction, source, category,
            merchant, external_id), None
