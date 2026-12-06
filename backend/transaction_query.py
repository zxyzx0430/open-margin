"""Shared transaction query contract.

Both the MCP ``list_transactions`` tool and ``GET /api/v1/transactions``
parse their arguments and build SQL here. A filter added once automatically
applies to both surfaces, so the two cannot drift apart.

Contract:
- ``date_from`` / ``date_to``: inclusive calendar dates, ``YYYY-MM-DD`` in the
  ledger timezone (``FINANCE_TIMEZONE``, Asia/Shanghai by default). The query
  covers from 00:00 of ``date_from`` through 23:59:59.999 of ``date_to``.
- ``category``: category key or display name, ASCII case-insensitive.
  Selecting a top-level category covers the parent and all of its active
  children (the App's ``filterKeysFor`` rule); selecting a child covers only
  that child. A key the catalog does not know — a legacy category string or a
  tombstoned key — is not expanded and matches only rows literally stored
  under that string, which usually returns nothing.
- ``merchant``: literal case-insensitive substring (``%`` and ``_`` are not
  wildcards).
- ``direction``: ``EXPENSE`` or ``INCOME``, case-insensitive.
- ``amount_min`` / ``amount_max``: inclusive integer cents.
- ``tags``: array of tag names. A row must carry **every** supplied tag
  (intersection, case-insensitive) — the same AND rule as every other filter.
  Tag names are compared with SQLite ``NOCASE``, matching the tag table's
  unique identity. An unknown or deleted tag simply matches nothing.
- ``limit``: 1..500, default 50.
- ``cursor``: opaque value from the previous response's ``next_cursor``.
- All supplied filters combine with AND (intersection).
- Results are ordered by ``timestamp_ms DESC, id DESC`` so keyset paging is
  stable even when several rows share a timestamp.
- Each returned item includes ``tags``, the row's current visible tag names.
"""
from __future__ import annotations

import base64
import binascii
import re
import sqlite3
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

from config import LOCAL_TIMEZONE

DEFAULT_LIMIT = 50
MAX_LIMIT = 500
DIRECTIONS = ("EXPENSE", "INCOME")
# Values outside SQLite's signed 64-bit integer range raise OverflowError when
# bound, which would surface as a 500 instead of a validation error.
SQLITE_MAX_INT = 2**63 - 1

_DATE_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_INT_PATTERN = re.compile(r"^\d+$")
_TZ = ZoneInfo(LOCAL_TIMEZONE)


class QueryValidationError(ValueError):
    """A caller-supplied query argument cannot be honored."""


@dataclass(frozen=True)
class TransactionQuery:
    date_from_ms: int | None = None
    date_to_ms: int | None = None  # exclusive upper bound (start of next day)
    category: str | None = None
    merchant: str | None = None
    direction: str | None = None
    amount_min: int | None = None
    amount_max: int | None = None
    tags: tuple[str, ...] | None = None
    limit: int = DEFAULT_LIMIT
    cursor: tuple[int, int] | None = None
    before_ms: int | None = None  # deprecated HTTP-only bound


def _text(value, field: str) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise QueryValidationError(f"{field} must be a string")
    value = value.strip()
    return value or None


def _integer(value, field: str, *, minimum: int | None = None,
             maximum: int | None = None) -> int | None:
    if value is None:
        return None
    if isinstance(value, bool):
        raise QueryValidationError(f"{field} must be an integer")
    if isinstance(value, int):
        parsed = value
    elif isinstance(value, str):
        text = value.strip()
        if not _INT_PATTERN.fullmatch(text):
            raise QueryValidationError(f"{field} must be an integer")
        parsed = int(text)
    else:
        raise QueryValidationError(f"{field} must be an integer")
    if minimum is not None and parsed < minimum:
        raise QueryValidationError(f"{field} must be at least {minimum}")
    if maximum is not None and parsed > maximum:
        raise QueryValidationError(f"{field} must be at most {maximum}")
    return parsed


def _midnight_ms(day: date) -> int:
    return int(datetime(day.year, day.month, day.day, tzinfo=_TZ).timestamp() * 1000)


def _date_bound(value, field: str, *, next_day: bool = False) -> int | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise QueryValidationError(f"{field} must be a YYYY-MM-DD date")
    text = value.strip()
    if not _DATE_PATTERN.fullmatch(text):
        raise QueryValidationError(f"{field} must be a YYYY-MM-DD date")
    try:
        parsed = date.fromisoformat(text)
    except ValueError:
        raise QueryValidationError(f"{field} must be a valid YYYY-MM-DD date")
    if parsed.isoformat() != text:
        raise QueryValidationError(f"{field} must be a valid YYYY-MM-DD date")
    if not 2000 <= parsed.year <= 2099:
        raise QueryValidationError(f"{field} is outside the supported range (2000-2099)")
    if next_day:
        parsed += timedelta(days=1)
    return _midnight_ms(parsed)


def encode_cursor(timestamp_ms: int, tx_id: int) -> str:
    raw = f"{timestamp_ms}:{tx_id}".encode("ascii")
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _decode_cursor(value) -> tuple[int, int] | None:
    text = _text(value, "cursor")
    if text is None:
        return None
    try:
        raw = base64.b64decode(text + "=" * (-len(text) % 4),
                               altchars=b"-_", validate=True).decode("ascii")
        stamp, separator, tx_id = raw.partition(":")
        if separator != ":" or not _INT_PATTERN.fullmatch(stamp) \
                or not _INT_PATTERN.fullmatch(tx_id):
            raise ValueError
        stamp_value, tx_id_value = int(stamp), int(tx_id)
        if not 0 <= stamp_value <= SQLITE_MAX_INT or not 1 <= tx_id_value <= SQLITE_MAX_INT:
            raise ValueError
        return stamp_value, tx_id_value
    except (binascii.Error, UnicodeDecodeError, ValueError):
        raise QueryValidationError("cursor is invalid")


def _escape_like(value: str) -> str:
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")


def _tag_filter(value) -> tuple[str, ...] | None:
    """Normalize the multi-tag filter, preserving the caller's spelling.

    A single string is one tag: tag names may legally contain commas, so the
    HTTP surface uses repeated ``tags=`` parameters instead of a comma list.
    Duplicates are removed case-insensitively, matching the tag table identity.
    """
    if value is None:
        return None
    if isinstance(value, str):
        values = [value]
    elif isinstance(value, (list, tuple)):
        values = list(value)
    else:
        raise QueryValidationError("tags must be an array of tag names")
    from ledger_catalog import (MAX_TAGS_PER_TRANSACTION, CatalogError,
                                normalize_tag_name, tag_identity)
    names: list[str] = []
    seen: set[str] = set()
    for raw in values:
        try:
            name = normalize_tag_name(raw)
        except CatalogError as exc:
            raise QueryValidationError(f"tags: {exc}") from None
        key = tag_identity(name)
        if key in seen:
            continue
        seen.add(key)
        names.append(name)
    if not names:
        return None
    if len(names) > MAX_TAGS_PER_TRANSACTION:
        raise QueryValidationError(
            f"tags must contain at most {MAX_TAGS_PER_TRANSACTION} names")
    return tuple(names)


def parse_transaction_query(*, date_from=None, date_to=None, category=None,
                            merchant=None, direction=None, amount_min=None,
                            amount_max=None, tags=None, limit=None, cursor=None,
                            before_ms=None) -> TransactionQuery:
    """Validate and normalize one set of query arguments.

    Accepts either JSON values (MCP) or query-string values (HTTP); both
    surfaces funnel through this function.
    """
    date_from_ms = _date_bound(date_from, "date_from")
    date_to_ms = _date_bound(date_to, "date_to", next_day=True)
    if date_from_ms is not None and date_to_ms is not None and date_from_ms >= date_to_ms:
        raise QueryValidationError("date_from must not be later than date_to")

    category = _text(category, "category")
    merchant = _text(merchant, "merchant")

    direction = _text(direction, "direction")
    if direction is not None:
        direction = direction.upper()
        if direction not in DIRECTIONS:
            raise QueryValidationError("direction must be EXPENSE or INCOME")

    amount_min = _integer(amount_min, "amount_min", minimum=0, maximum=SQLITE_MAX_INT)
    amount_max = _integer(amount_max, "amount_max", minimum=0, maximum=SQLITE_MAX_INT)
    if amount_min is not None and amount_max is not None and amount_min > amount_max:
        raise QueryValidationError("amount_min must not be greater than amount_max")

    if limit is None:
        parsed_limit = DEFAULT_LIMIT
    else:
        parsed_limit = _integer(limit, "limit", minimum=1, maximum=MAX_LIMIT)

    return TransactionQuery(
        date_from_ms=date_from_ms,
        date_to_ms=date_to_ms,
        category=category,
        merchant=merchant,
        direction=direction,
        amount_min=amount_min,
        amount_max=amount_max,
        tags=_tag_filter(tags),
        limit=parsed_limit,
        cursor=_decode_cursor(cursor),
        before_ms=_integer(before_ms, "before_ms", minimum=0, maximum=SQLITE_MAX_INT),
    )


def build_transaction_sql(query: TransactionQuery,
                          category_keys: tuple[str, ...] | None = None) -> tuple[str, list]:
    """Return the SELECT and parameters for one parsed query.

    ``category_keys`` is the already-expanded set of stored keys for the
    ``category`` filter; omitted, the filter matches only the literal value.
    """
    clauses: list[str] = []
    params: list = []
    if query.date_from_ms is not None:
        clauses.append("timestamp_ms >= ?")
        params.append(query.date_from_ms)
    if query.date_to_ms is not None:
        clauses.append("timestamp_ms < ?")
        params.append(query.date_to_ms)
    if query.before_ms is not None:
        # Deprecated HTTP parameter kept for existing clients.
        clauses.append("timestamp_ms < ?")
        params.append(query.before_ms)
    if query.category is not None:
        keys = (query.category,) if category_keys is None else tuple(category_keys)
        if keys:
            placeholders = ",".join("?" for _ in keys)
            clauses.append(f"category COLLATE NOCASE IN ({placeholders})")
            params.extend(keys)
        else:
            # An empty selection can never match a row.
            clauses.append("0")
    if query.merchant is not None:
        clauses.append("merchant LIKE ? ESCAPE '\\'")
        params.append(f"%{_escape_like(query.merchant)}%")
    if query.direction is not None:
        clauses.append("direction = ?")
        params.append(query.direction)
    if query.amount_min is not None:
        clauses.append("amount_cents >= ?")
        params.append(query.amount_min)
    if query.amount_max is not None:
        clauses.append("amount_cents <= ?")
        params.append(query.amount_max)
    for tag in query.tags or ():
        # One EXISTS per tag, so multiple tags intersect (AND). The tag table's
        # NOCASE collation is the same identity used by the tags UNIQUE index.
        clauses.append(
            """EXISTS (SELECT 1 FROM transaction_tags tt
                       JOIN tags t ON t.id=tt.tag_id
                       WHERE tt.tx_id=transactions.id
                         AND t.name=? COLLATE NOCASE
                         AND t.deleted_at_ms IS NULL)"""
        )
        params.append(tag)
    if query.cursor is not None:
        cursor_ms, cursor_id = query.cursor
        clauses.append("(timestamp_ms < ? OR (timestamp_ms = ? AND id < ?))")
        params.extend((cursor_ms, cursor_ms, cursor_id))

    where = f" WHERE {' AND '.join(clauses)}" if clauses else ""
    sql = ("SELECT * FROM transactions"
           f"{where} ORDER BY timestamp_ms DESC, id DESC LIMIT ?")
    params.append(query.limit + 1)
    return sql, params


def _tags_by_transaction(db: sqlite3.Connection, ids: list[int]) -> dict[int, list[str]]:
    tags: dict[int, list[str]] = {}
    if not ids:
        return tags
    placeholders = ",".join("?" for _ in ids)
    for row in db.execute(
        f"""SELECT tt.tx_id AS tx_id,t.name AS name
            FROM transaction_tags tt
            JOIN tags t ON t.id=tt.tag_id
            WHERE tt.tx_id IN ({placeholders}) AND t.deleted_at_ms IS NULL
            ORDER BY t.name""",
        ids,
    ):
        tags.setdefault(int(row["tx_id"]), []).append(row["name"])
    return tags


def execute_transaction_query(db: sqlite3.Connection, query: TransactionQuery) -> dict:
    """Run one parsed query and return items plus keyset paging metadata."""
    category_keys = None
    if query.category is not None:
        from ledger_catalog import category_filter_keys
        category_keys = category_filter_keys(db, query.category)
    sql, params = build_transaction_sql(query, category_keys=category_keys)
    rows = db.execute(sql, params).fetchall()
    has_more = len(rows) > query.limit
    page = rows[:query.limit]
    tags_by_tx = _tags_by_transaction(db, [int(row["id"]) for row in page])
    next_cursor = None
    if has_more and page:
        next_cursor = encode_cursor(page[-1]["timestamp_ms"], page[-1]["id"])
    return {
        "items": [{**dict(row),
                   "event_time_needs_confirmation": bool(row["event_time_needs_confirmation"]),
                   "tags": tags_by_tx.get(int(row["id"]), [])}
                  for row in page],
        "has_more": has_more,
        "next_cursor": next_cursor,
    }
