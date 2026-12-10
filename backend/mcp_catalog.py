"""Category and tag tools for the Finance MCP server."""
import sqlite3
from datetime import datetime
from typing import Annotated

from pydantic import Field

from mcp_access import STDIO_ACCESS, current_access
from mcp_batch_schemas import RequestId, TagItem
from catalog_common import CatalogConflict, CatalogNotFound
from mcp_contract import ToolResult, fail
from mcp_runtime import READ_ONLY, MUTATES_LEDGER, MUTATES_IDEMPOTENT, _BATCH_RETRY, _tool, _error_detail
from wallos_ledger import ACTUAL_LEDGER_ROW


def _catalog_failure(exc: Exception) -> dict:
    if isinstance(exc, CatalogNotFound):
        code = "NOT_FOUND"
    elif isinstance(exc, (CatalogConflict, sqlite3.IntegrityError)):
        code = "CONFLICT"
    elif isinstance(exc, sqlite3.Error):
        code = "INTERNAL_ERROR"
    else:
        code = "INVALID_ARGUMENT"
    return fail(code, _error_detail(exc))


# Capability flags an agent can branch on without probing tool by tool. Each
# one is derived from a scope the token actually holds, so it can never promise
# more than the call would be allowed to do.
_CAPABILITY_SCOPES = {
    "read_ledger": "finance:read",
    "write_ledger": "finance:write",
    "delete_ledger": "finance:delete",
    "export_ledger": "finance:export",
    "admin_operations": "finance:admin",
}


def _capabilities(granted) -> dict:
    """Name the things this token may do, plus the fixed behavioural rules.

    The rules are stated once here because they are easy for an agent to get
    wrong and expensive to discover by trial: amounts are integer cents, the
    direction field carries the sign, and currencies are never summed.
    """
    flags = {name: scope in granted for name, scope in _CAPABILITY_SCOPES.items()}
    flags["batch_writes"] = "finance:write" in granted
    flags["refund_linking"] = "finance:write" in granted
    return {
        "permissions": flags,
        "rules": {
            "amounts": "integer cents; never floats, never yuan",
            "sign": "direction EXPENSE/INCOME carries the sign, amount is positive",
            "currency": "totals are per currency and are never added together",
            "time": "timestamp_ms is epoch milliseconds in Asia/Shanghai",
            "writes": "Follow the retry guidance in each tool's description. "
                      "If a write's outcome is unknown, check the result before issuing a new write.",
        },
    }


def _category_catalog(db, include_hidden: bool = False) -> list[dict]:
    """Merge the optional category table with built-ins and observed custom names.

    Hidden built-ins are omitted by default: they are not selectable for new
    bookkeeping, while historical transactions still carry their key and keep
    rendering with the built-in label. Pass include_hidden=True for management
    (restore) views.

    The category table belongs to the category-model migration. It may not
    exist yet on an older database; built-ins and category strings already
    present on transactions still describe everything the ledger can contain.
    """
    from wallos_ledger import CATEGORIES
    entries: dict[str, dict] = {}
    known: set[str] = set()
    try:
        rows = db.execute("""SELECT id,name,parent_id,is_builtin,is_hidden,deleted_at_ms
                             FROM categories""").fetchall()
    except sqlite3.OperationalError:
        rows = []
    for row in rows:
        # Tombstoned rows stay known so the fallbacks below cannot resurrect
        # a deleted category from an old transaction string.
        known.add(row["id"])
        if row["deleted_at_ms"] is not None:
            continue
        if row["is_hidden"] and not include_hidden:
            continue
        entries[row["id"]] = {
            "id": row["id"], "name": row["name"], "parent_id": row["parent_id"],
            "builtin": bool(row["is_builtin"]), "hidden": bool(row["is_hidden"]),
        }
    for key, label in CATEGORIES.items():
        if key in known:
            # A hidden built-in is still known; do not resurrect it through
            # the fallback path.
            continue
        entries.setdefault(key, {"id": key, "name": label, "parent_id": None,
                                 "builtin": True, "hidden": False})
    for row in db.execute("SELECT DISTINCT category FROM transactions WHERE category<>''"):
        key = row[0]
        if key in known:
            continue
        entries.setdefault(key, {"id": key, "name": key, "parent_id": None,
                                 "builtin": False, "hidden": False})
    return sorted(entries.values(), key=lambda item: (item["hidden"], not item["builtin"], item["id"]))


@_tool(READ_ONLY)
def get_bookkeeping_context(include_hidden: bool = False) -> ToolResult:
    """Return the read context needed before bookkeeping work.

    Includes the categories available for new records (built-in and custom,
    with parent_id), currencies seen in the ledger plus the supported set,
    this token's scope, the current month's income/expense totals by currency,
    and the tool names this token may call. Hidden built-in categories are
    omitted unless include_hidden=true; historical transactions keep their
    category key and label either way. Currencies are never combined and no FX
    rate is assumed; month totals use the same exclusion rules as /api/v1/summary.
    """
    import app as core
    from wallos_ledger import CURRENCIES, LOCAL
    access = current_access.get() or STDIO_ACCESS
    now = datetime.now(LOCAL)
    start = datetime(now.year, now.month, 1, tzinfo=LOCAL)
    end = (datetime(now.year + 1, 1, 1, tzinfo=LOCAL) if now.month == 12
           else datetime(now.year, now.month + 1, 1, tzinfo=LOCAL))
    start_ms, end_ms = int(start.timestamp() * 1000), int(end.timestamp() * 1000)
    with core.db_connection() as db:
        db.execute("BEGIN")  # One WAL snapshot for categories, currencies and totals.
        categories = _category_catalog(db, include_hidden=include_hidden)
        currencies = [row[0] for row in db.execute(
            "SELECT DISTINCT currency FROM transactions ORDER BY currency")]
        totals = db.execute(f"""SELECT currency,direction,COUNT(*) AS count,
                  SUM(amount_cents) AS total_cents FROM transactions
                  WHERE timestamp_ms>=? AND timestamp_ms<? AND {ACTUAL_LEDGER_ROW}
                  GROUP BY currency,direction ORDER BY currency,direction""",
                  (start_ms, end_ms)).fetchall()
    return {
        "categories": categories,
        "currencies": currencies,
        "supported_currencies": sorted(CURRENCIES),
        "scope": access.scope,
        "granted_scopes": sorted(access.grants),
        "month": now.strftime("%Y-%m"),
        "month_summary": {
            "start_ms": start_ms, "end_ms": end_ms,
            "by_currency": [dict(row) for row in totals],
            "note": ("Same exclusion rules as /api/v1/summary: excluded, transfer, "
                     "refund and possible-duplicate rows are omitted; currencies are "
                     "never added together."),
        },
        "tools": sorted(access.tool_names()),
        "capabilities": _capabilities(access.grants),
    }


@_tool(MUTATES_LEDGER, retry=(
    "If the outcome is unknown, check the category list, including hidden entries. A duplicate "
    "name is rejected."
))
def create_category(name:str, parent_id:str|None=None) -> ToolResult:
    """Create a custom category; parent_id makes it a second-level child.

    The name becomes the category key. Duplicate names, built-in keys and
    third-level hierarchies are rejected. parent_id must name an existing,
    visible top-level category.
    """
    import app as core
    from ledger_catalog import CatalogError, create_category as _create_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _create_category(db, name, parent_id)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "Check the category's label by its stable key before resubmitting a rename."
))
def rename_category(category:str, new_name:str) -> ToolResult:
    """Rename a custom category's display name; its stable key is unchanged.

    Historical transactions keep their category key and pick up the new label
    on the next read. Built-in categories cannot be renamed; hide them instead.
    """
    import app as core
    from ledger_catalog import CatalogError, rename_category as _rename_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _rename_category(db, category, new_name)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "Verify the category is gone and its records were reassigned before considering another "
    "deletion."
))
def delete_category(category:str, reassign_to:str="OTHER", confirm:bool=False) -> ToolResult:
    """Permanently delete a custom category after moving its ledger rows.

    Requires confirm=true. Existing transactions, split breakdowns and merchant
    rules that reference the category are reassigned to reassign_to (default
    OTHER), matching the Android delete dialog. A category with children must
    have them moved or deleted first. Built-in categories cannot be deleted;
    hide them instead.
    """
    import app as core
    from ledger_catalog import CatalogError, delete_category as _delete_category
    if confirm is not True:
        return fail("CONFIRMATION_REQUIRED", "confirm=true is required for category deletion")
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _delete_category(db, category, reassign_to)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "Check the category's hidden state with include_hidden=true before reapplying the change."
))
def hide_category(category:str) -> ToolResult:
    """Hide a category from new bookkeeping without deleting history.

    Hidden categories disappear from get_bookkeeping_context's available list,
    while transactions already recorded with that category keep their key and
    label. Built-in categories cannot be deleted, so this is their removal
    path. A category with children must have them moved or deleted first.
    OTHER and TRANSFER cannot be hidden.
    """
    import app as core
    from ledger_catalog import CatalogError, hide_category as _hide_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _hide_category(db, category)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "Check whether the category is visible before reapplying the change."
))
def restore_category(category:str) -> ToolResult:
    """Restore a hidden category to the available bookkeeping list."""
    import app as core
    from ledger_catalog import CatalogError, restore_category as _restore_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _restore_category(db, category)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_IDEMPOTENT, retry=(
    "The same parent assignment is a no-op once applied. Check the current hierarchy if it may "
    "have changed."
))
def set_category_parent(category:str, parent_id:str|None=None) -> ToolResult:
    """Move a category under a top-level parent, or promote it to top level.

    parent_id accepts a category key or display name; parent_id=None promotes
    the category back to top level. The parent must be an existing, visible
    top-level category. A category cannot be its own parent, cannot move under
    a child (that would create a third level), and a category with active
    children cannot become a child. Built-in categories must stay top-level.
    Repeating the current hierarchy returns {"updated": false} instead of an
    error. Returns the stable category key and the resulting parent_id.
    """
    import app as core
    from ledger_catalog import (CatalogError, ensure_category, find_category)
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            row = find_category(db, category)
            if row is None:
                raise CatalogNotFound("category not found")
            key = row["id"]
            target_parent = None
            if parent_id is not None:
                parent = find_category(db, parent_id)
                if parent is None:
                    # ensure_category would create an unknown parent; this
                    # tool only re-parents to a category the ledger knows.
                    raise CatalogNotFound("parent category not found")
                if parent["is_hidden"]:
                    raise CatalogConflict("a hidden category cannot be a parent")
                if parent["parent_id"] is not None:
                    raise CatalogConflict("category hierarchy supports at most two levels")
                if parent["id"] == key:
                    raise CatalogConflict("a category cannot be its own parent")
                target_parent = parent["id"]
            if row["parent_id"] == target_parent:
                return {"category": key, "parent_id": row["parent_id"],
                        "updated": False}
            ensure_category(db, key, target_parent)
            return {"category": key, "parent_id": target_parent, "updated": True}
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


# --- Tags ------------------------------------------------------------------

def _tag_argument(value, field: str) -> list[str]:
    if value is None:
        return []
    if not isinstance(value, list):
        raise ValueError(f"{field} must be an array of tag names")
    return value


@_tool(READ_ONLY)
def list_tags() -> ToolResult:
    """List the tag catalog with each tag's current transaction count.

    Only live tags are returned, ordered by name (case-insensitive). A tag
    deleted through delete_tag is a tombstone: it disappears from this list and
    from every transaction's tags. transaction_count is the number of ledger
    rows currently linked to the tag; tag names are the sync identity.
    """
    import app as core
    with core.db_connection() as db:
        rows = db.execute(
            """SELECT t.id AS id,t.name AS name,t.color_argb AS color_argb,
                      t.created_at_ms AS created_at_ms,
                      t.updated_at_ms AS updated_at_ms,
                      (SELECT COUNT(*) FROM transaction_tags tt
                       WHERE tt.tag_id=t.id) AS transaction_count
               FROM tags t
               WHERE t.deleted_at_ms IS NULL
               ORDER BY t.name COLLATE NOCASE"""
        ).fetchall()
    return {"items": [dict(row) for row in rows], "count": len(rows)}


@_tool(READ_ONLY)
def tag_summary(start_ms: Annotated[int, Field(description="Window start, epoch ms, inclusive.")],
                end_ms: Annotated[int, Field(description="Window end, epoch ms, exclusive.")]) -> ToolResult:
    """Summarize tagged spending/income per tag and currency in an epoch-ms range.

    Groups carry tag, currency, direction, count and total_cents. The exclusion
    rules are the same as /api/v1/summary and spending_summary (excluded,
    transfer, refund and possible-duplicate rows are omitted). Currencies are
    never combined and no FX rate is assumed. untagged reports the rows with no
    live tag. A transaction carrying several tags appears in each of its tag
    groups, so totals must not be added across tags; combine groups only after
    selecting one tag.
    """
    import app as core
    if end_ms<=start_ms or end_ms-start_ms>366*86400000: return fail("INVALID_ARGUMENT", "invalid time range")
    with core.db_connection() as db:
        groups=db.execute(f"""SELECT t.name AS tag,x.currency AS currency,
                  x.direction AS direction,COUNT(*) AS count,
                  SUM(x.amount_cents) AS total_cents
                  FROM transactions x
                  JOIN transaction_tags tt ON tt.tx_id=x.id
                  JOIN tags t ON t.id=tt.tag_id
                  WHERE x.timestamp_ms>=? AND x.timestamp_ms<? AND {ACTUAL_LEDGER_ROW}
                    AND t.deleted_at_ms IS NULL
                  GROUP BY t.name,x.currency,x.direction
                  ORDER BY t.name,x.currency,x.direction""",(start_ms,end_ms)).fetchall()
        untagged=db.execute(f"""SELECT x.currency AS currency,x.direction AS direction,
                  COUNT(*) AS count,SUM(x.amount_cents) AS total_cents
                  FROM transactions x
                  WHERE x.timestamp_ms>=? AND x.timestamp_ms<?
                    AND {ACTUAL_LEDGER_ROW}
                    AND NOT EXISTS (
                      SELECT 1 FROM transaction_tags tt
                      JOIN tags t ON t.id=tt.tag_id
                      WHERE tt.tx_id=x.id AND t.deleted_at_ms IS NULL)
                  GROUP BY x.currency,x.direction
                  ORDER BY x.currency,x.direction""",(start_ms,end_ms)).fetchall()
    return {"start_ms":start_ms,"end_ms":end_ms,
            "groups":[dict(row) for row in groups],
            "untagged":[dict(row) for row in untagged],
            "note":("Currencies are never added together. Tagged rows with several "
                    "tags appear in several groups; pick one tag before summing. "
                    "untagged never overlaps the tag groups.")}


@_tool(MUTATES_LEDGER, retry=(
    "Check the live tag list first. A duplicate name is rejected, and creating a deleted name "
    "revives it."
))
def create_tag(name:str, color_argb:int|None=None) -> ToolResult:
    """Create a tag; the name is its sync identity (case-insensitive).

    A live tag with the same name is rejected. Re-creating a previously
    deleted tag name revives the tombstone (revived=true) so the ledger never
    keeps two definitions of one name. color_argb is an optional 32-bit ARGB
    value shown by clients. Creating a tag touches no transaction.
    """
    import app as core
    from ledger_catalog import CatalogError, create_tag as _create_tag
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _create_tag(db, name, color_argb=color_argb)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "Check both the old and new names in the tag list before retrying a rename."
))
def rename_tag(tag:str, new_name:str) -> ToolResult:
    """Rename a tag's display name; existing transaction links are kept.

    Tag identity is the case-insensitive name, so a rename looks like a new
    name to devices; linked ledger rows get a sync revision so they pull the
    new name. Money, category and timestamp columns are never touched. The new
    name must not collide with another live tag.
    """
    import app as core
    from ledger_catalog import CatalogError, rename_tag as _rename_tag
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _rename_tag(db, tag, new_name)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "Check the tag list before retrying. A name recreated since the deletion identifies a live "
    "tag again."
))
def delete_tag(tag:str, confirm:bool=False) -> ToolResult:
    """Permanently delete a tag and detach it from every tagged ledger row.

    Requires confirm=true. The tag row becomes a tombstone and all of its
    transaction links are removed, matching the Android delete-tag behavior;
    detached_transactions and links_removed report the impact. Money, category
    and timestamp columns are never touched, so category totals do not change.
    Re-creating the same name later revives the tag with no old links.
    """
    import app as core
    from ledger_catalog import CatalogError, delete_tag as _delete_tag
    if confirm is not True:
        return fail("CONFIRMATION_REQUIRED", "confirm=true is required for tag deletion")
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _delete_tag(db, tag)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_IDEMPOTENT, retry=(
    "An identical replay has no delta while the tag links stay as applied. Reread the record "
    "if they may have changed."
))
def tag_record(tx_id:int, add_tags:list[str]|None=None,
               remove_tags:list[str]|None=None) -> ToolResult:
    """Attach and/or detach tags on one ledger record.

    Only the tag links change: amount, currency, direction, category, merchant
    and timestamp are untouched, so category totals are unaffected. Tag names
    are normalized and deduplicated case-insensitively; a name cannot appear in
    both lists. Repeating the same call is a no-op (added/removed report the
    real delta) and a transaction is limited to 20 tags.
    """
    import app as core
    from ledger_catalog import CatalogError, update_transaction_tags
    try:
        if not isinstance(tx_id,int) or isinstance(tx_id,bool) or tx_id<1:
            raise ValueError("bad transaction ID")
        additions=_tag_argument(add_tags,"add_tags")
        removals=_tag_argument(remove_tags,"remove_tags")
        if not additions and not removals:
            raise ValueError("add_tags or remove_tags is required")
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            outcome=update_transaction_tags(db,tx_id,
                add_tags=additions,remove_tags=removals)
        return {"ok":True,"tx_id":tx_id,**outcome}
    except (CatalogError,ValueError,sqlite3.Error) as exc:
        return _catalog_failure(exc)


@_tool(MUTATES_IDEMPOTENT, retry=_BATCH_RETRY)
def tag_transactions(request_id: RequestId,
                     items: Annotated[list[TagItem], Field(min_length=1, max_length=100)]) -> ToolResult:
    """Attach/detach tags on 1..100 ledger records in one all-or-nothing batch.

    Each item requires id (ledger row id) and add_tags and/or remove_tags, both
    arrays of tag names; at least one must be non-empty and a name cannot be in
    both. If any item fails validation or writing, nothing is written; per-item
    results carry ok/written, the resulting tags and the real added/removed
    deltas.

    Idempotent by request_id with the same replay rules as
    create_transactions. Tag-only writes never change money, category or
    timestamp columns, so category totals are unaffected.
    """
    from mcp_batch import tag_transactions as run_batch
    from mcp_batch_schemas import to_payloads
    return run_batch(request_id, to_payloads(items))
