"""Read-mostly MCP interface for self-hosted transaction/recurring expense data."""
from datetime import datetime, date
from inspect import getdoc
from mcp.server.fastmcp import FastMCP
from mcp.types import Tool, ToolAnnotations
from mcp.server.transport_security import TransportSecuritySettings
from config import PUBLIC_HOST, PUBLIC_ORIGIN, LOCAL_TIMEZONE
from mcp_access import STDIO_ACCESS, current_access, include_read_details
from typing import Annotated, Literal
from pydantic import Field
from mcp_contract import ToolResult, contract
from mcp_batch_schemas import CreateItem, TagItem, UpdateItem, RequestId
from wallos_ledger import ACTUAL_LEDGER_ROW

# Shared by the FastMCP transport and the /mcp/ authentication middleware so
# restoration payloads are not rejected by a smaller inner limit.
MAX_MCP_REQUEST_BYTES = 96 * 1024 * 1024

class FinanceMCP(FastMCP):
    async def list_tools(self) -> list[Tool]:
        tools = await super().list_tools()
        access = current_access.get()
        if access is None:
            return tools
        allowed = access.tool_names()
        return [tool for tool in tools if tool.name in allowed]


mcp = FinanceMCP("Personal Finance", stateless_http=True, json_response=True, streamable_http_path="/",
    # mcp 1.30 caps HTTP request bodies at 4 MiB on the transport itself. A
    # 64 MiB backup archive is about 85 MiB as base64 inside a tools/call
    # request, so raise the transport limit together with the API middleware.
    max_request_body_size=MAX_MCP_REQUEST_BYTES,
    transport_security=TransportSecuritySettings(
        allowed_hosts=[PUBLIC_HOST, f"{PUBLIC_HOST}:*", "127.0.0.1:*", "localhost:*", "finance-api:*"],
        allowed_origins=[PUBLIC_ORIGIN, "http://127.0.0.1:*", "http://localhost:*"]))

# These annotations describe observable behavior to ChatGPT. Authentication
# and authorization are enforced separately by the API middleware.
# All tools operate on this owner's bounded, private Finance / Wallos data.
READ_ONLY = ToolAnnotations(
    readOnlyHint=True,
    destructiveHint=False,
    idempotentHint=True,
    openWorldHint=False,
)
MUTATES_LEDGER = ToolAnnotations(
    readOnlyHint=False,
    destructiveHint=True,  # conservative: durable user financial changes
    idempotentHint=False,
    openWorldHint=False,
)
MUTATES_IDEMPOTENT = ToolAnnotations(
    readOnlyHint=False,
    destructiveHint=True,
    idempotentHint=True,  # safe to retry with the same request ID / same value
    openWorldHint=False,
)

_BATCH_RETRY = (
    "Repeat with the same request_id and identical items to recover the saved result. "
    "A different payload cannot reuse that key."
)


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


def _tool(annotations: ToolAnnotations, *, retry: str = ""):
    """Register a tool behind the response contract.

    Every tool goes through this helper instead of ``@mcp.tool`` directly so the
    envelope cannot be skipped by accident: a new tool that returns a bare dict
    still reaches the client as ``{"ok": true, "data": ...}``.
    """
    if not retry:
        if not annotations.readOnlyHint:
            raise ValueError("MCP write tools require explicit retry guidance")
        retry = "Repeat the same query after a transient failure. Results reflect current data."

    def decorate(fn):
        description = f"{getdoc(fn)}\n\nRetry guidance: {retry}"
        return mcp.tool(annotations=annotations, description=description)(contract(fn))
    return decorate


def _error_detail(exc) -> str:
    detail=getattr(exc,"detail",None)
    return str(detail if detail is not None else exc)[:200]


@_tool(READ_ONLY)
def list_transactions(date_from:str|None=None, date_to:str|None=None,
                      category:str|None=None, merchant:str|None=None,
                      direction:str|None=None, amount_min:int|None=None,
                      amount_max:int|None=None, tags:list[str]|None=None,
                      limit:int|None=None, cursor:str|None=None) -> ToolResult:
    """List recorded payment events, newest first, with optional filters.

    All supplied filters combine with AND (intersection). Values are integer
    cents. date_from/date_to are inclusive calendar dates (YYYY-MM-DD) in the
    ledger timezone. category accepts a category key or display name
    (case-insensitive); selecting a top-level category also matches all of its
    children, while selecting a child matches only that child. merchant is a
    literal case-insensitive substring; direction is EXPENSE or
    INCOME. tags is an array of tag names and requires the row to carry every
    one of them (AND, case-insensitive); a deleted or unknown tag matches
    nothing. limit is 1..500 (default 50). Pass the previous response's
    next_cursor back as cursor to page without duplicates or gaps; has_more
    says whether another page exists. Each item includes its current tags.
    No matches returns {"items": []}, not an error. Invalid arguments return
    {"error": "<reason>"}.
    """
    import app as core
    from transaction_query import (QueryValidationError, execute_transaction_query,
                                   parse_transaction_query)
    try:
        query=parse_transaction_query(date_from=date_from,date_to=date_to,
            category=category,merchant=merchant,direction=direction,
            amount_min=amount_min,amount_max=amount_max,tags=tags,
            limit=limit,cursor=cursor)
    except QueryValidationError as exc:
        return {"error":str(exc)}
    with core.db_connection() as db:
        return execute_transaction_query(db,query)

@_tool(READ_ONLY)
def list_recent_transactions(limit:int=30) -> ToolResult:
    """Deprecated alias for list_transactions. Return up to 100 latest recorded
    payment events. Values are integer cents; unverified events are not
    bank-confirmed.
    """
    import app as core
    from transaction_query import TransactionQuery, execute_transaction_query
    limit=max(1,min(100,limit))
    with core.db_connection() as db:
        return {"items":execute_transaction_query(db,TransactionQuery(limit=limit))["items"]}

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
    import sqlite3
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
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, create_category as _create_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _create_category(db, name, parent_id)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


@_tool(MUTATES_LEDGER, retry=(
    "Check the category's label by its stable key before resubmitting a rename."
))
def rename_category(category:str, new_name:str) -> ToolResult:
    """Rename a custom category's display name; its stable key is unchanged.

    Historical transactions keep their category key and pick up the new label
    on the next read. Built-in categories cannot be renamed; hide them instead.
    """
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, rename_category as _rename_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _rename_category(db, category, new_name)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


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
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, delete_category as _delete_category
    if confirm is not True:
        return {"error":"confirm=true is required for category deletion"}
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _delete_category(db, category, reassign_to)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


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
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, hide_category as _hide_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _hide_category(db, category)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


@_tool(MUTATES_LEDGER, retry=(
    "Check whether the category is visible before reapplying the change."
))
def restore_category(category:str) -> ToolResult:
    """Restore a hidden category to the available bookkeeping list."""
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, restore_category as _restore_category
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _restore_category(db, category)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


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
    import sqlite3
    import app as core
    from ledger_catalog import (CatalogError, ensure_category, find_category)
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            row = find_category(db, category)
            if row is None:
                raise CatalogError("category not found")
            key = row["id"]
            target_parent = None
            if parent_id is not None:
                parent = find_category(db, parent_id)
                if parent is None:
                    # ensure_category would create an unknown parent; this
                    # tool only re-parents to a category the ledger knows.
                    raise CatalogError("parent category not found")
                if parent["is_hidden"]:
                    raise CatalogError("a hidden category cannot be a parent")
                if parent["parent_id"] is not None:
                    raise CatalogError("category hierarchy supports at most two levels")
                if parent["id"] == key:
                    raise CatalogError("a category cannot be its own parent")
                target_parent = parent["id"]
            if row["parent_id"] == target_parent:
                return {"category": key, "parent_id": row["parent_id"],
                        "updated": False}
            ensure_category(db, key, target_parent)
            return {"category": key, "parent_id": target_parent, "updated": True}
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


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
    if end_ms<=start_ms or end_ms-start_ms>366*86400000: return {"error":"invalid time range"}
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
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, create_tag as _create_tag
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _create_tag(db, name, color_argb=color_argb)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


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
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, rename_tag as _rename_tag
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _rename_tag(db, tag, new_name)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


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
    import sqlite3
    import app as core
    from ledger_catalog import CatalogError, delete_tag as _delete_tag
    if confirm is not True:
        return {"error":"confirm=true is required for tag deletion"}
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _delete_tag(db, tag)
    except (CatalogError, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}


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
    import sqlite3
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
        return {"error": _error_detail(exc)}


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


@_tool(READ_ONLY)
def spending_summary(start_ms: Annotated[int, Field(description="Window start, epoch ms, inclusive.")],
                     end_ms: Annotated[int, Field(description="Window end, epoch ms, exclusive.")]) -> ToolResult:
    """Summarize spending, by currency and category, within an epoch-ms interval.

    Groups keep the stored category (never folded): each carries currency,
    direction, category, count, amount_cents and parent_id (null for a
    top-level or unknown category). A parent's total is its own group plus
    the groups of its children; the server does not add them together, so
    callers must sum deliberately and never combine currencies.
    """
    import app as core
    if end_ms<=start_ms or end_ms-start_ms>366*86400000: return {"error":"invalid time range"}
    with core.db_connection() as db:
        rows=db.execute(f"""SELECT currency,direction,category,COUNT(*) AS count,
          SUM(amount_cents) AS amount_cents FROM transactions WHERE timestamp_ms >=?
          AND timestamp_ms <? AND {ACTUAL_LEDGER_ROW}
          GROUP BY currency,direction,category ORDER BY currency,category""",(start_ms,end_ms)).fetchall()
        parents={row["id"]:row["parent_id"]
                 for row in db.execute("SELECT id,parent_id FROM categories")}
    return {"start_ms":start_ms,"end_ms":end_ms,
      "groups":[{**dict(r),"parent_id":parents.get(r["category"])} for r in rows],
      "caveat":"Captured transactions may be incomplete or duplicated until verified against exports."}

@_tool(READ_ONLY)
def get_subscription_list() -> ToolResult:
    """Retrieve current scheduled subscriptions directly from Wallos (not actual confirmed charges)."""
    from wallos_api import get_all, WallosError
    try: return {"items":get_all(),"source":"Wallos"}
    except WallosError as exc: return {"error":str(exc)}

@_tool(READ_ONLY)
def get_recurring_expense_candidates() -> ToolResult:
    """Find likely recurring expenses; candidates require user confirmation."""
    from collections import defaultdict
    import app as core
    with core.db_connection() as db:
        rows=db.execute("SELECT * FROM transactions WHERE direction='EXPENSE' AND category<>'TRANSFER' AND review_status NOT IN ('excluded','transfer','refund') ORDER BY timestamp_ms").fetchall()
    groups=defaultdict(list)
    for row in rows:
        if row["merchant"]:groups[(row["merchant"].strip().lower(),row["amount_cents"],row["currency"])].append(row)
    out=[]
    for (name,cents,currency),events in groups.items():
        stamps=sorted({int(e["timestamp_ms"])//86400000 for e in events})
        hits=sum(1 for a,b in zip(stamps,stamps[1:]) if 25<=b-a<=35)
        if hits:out.append({"merchant":name,"amount_cents":cents,"currency":currency,"monthly_intervals":hits,"requires_confirmation":True})
    return {"items":out}

SUBSCRIPTION_CURRENCIES=frozenset(("CNY","USD","EUR","HKD","JPY","GBP"))
SUBSCRIPTION_CADENCES=frozenset(("weekly","monthly","quarterly","yearly"))

def _subscription_date(value:str|None) -> date|None:
    if value is None:return None
    if len(value)!=10:raise ValueError("start_date must be YYYY-MM-DD")
    parsed=date.fromisoformat(value)
    if parsed.isoformat()!=value:raise ValueError("start_date must be YYYY-MM-DD")
    if not 2000<=parsed.year<=2099:raise ValueError("start_date year out of range")
    return parsed

def _subscription_due(ms:int) -> date:
    from zoneinfo import ZoneInfo
    if not isinstance(ms,int) or not 946684800000<ms<4102444800000:
        raise ValueError("bad next due date")
    return datetime.fromtimestamp(ms/1000,ZoneInfo(LOCAL_TIMEZONE)).date()

def _subscription_fields(name=None,amount_cents=None,currency=None,cadence=None,
                         next_due_ms=None,start_date=None,notify_days_before=None):
    if name is not None and (not name.strip() or len(name)>140):raise ValueError("bad subscription name")
    if amount_cents is not None and (not isinstance(amount_cents,int) or not 0<=amount_cents<=100000000000):
        raise ValueError("bad amount")
    if currency is not None and currency not in SUBSCRIPTION_CURRENCIES:raise ValueError("unsupported currency")
    if cadence is not None and cadence not in SUBSCRIPTION_CADENCES:
        raise ValueError("unsupported cadence; Wallos does not support one_time")
    if next_due_ms is not None:_subscription_due(next_due_ms)
    _subscription_date(start_date)
    if notify_days_before is not None and not 0<=notify_days_before<=365:
        raise ValueError("notify_days_before must be 0..365")


@_tool(MUTATES_LEDGER, retry=(
    "If the outcome is unknown, check the subscription list before retrying. Matching "
    "schedules may be recognized, but there is no stored replay receipt."
))
def add_subscription(name: Annotated[str, Field(min_length=1, max_length=140)],
                     amount_cents: Annotated[int, Field(gt=0, le=100_000_000_000)],
                     currency: Literal["CNY","USD","HKD","EUR","JPY","GBP"],
                     cadence: Literal["weekly","monthly","quarterly","yearly"],
                     next_due_ms: int,
                     payment_channel:str="",start_date:str|None=None,
                     auto_renew:bool|None=None,notify:bool|None=None,
                     notify_days_before:int|None=None) -> ToolResult:
    """Schedule a Wallos subscription. start_date is optional YYYY-MM-DD (Asia/Shanghai).
    Payment schedules are not evidence of real payment. Does not initiate charges.
    """
    from wallos_api import add,get_all,WallosError
    try:
        _subscription_fields(name,amount_cents,currency,cadence,next_due_ms,start_date,notify_days_before)
        due=_subscription_due(next_due_ms)
        first=_subscription_date(start_date)
        if first and first>due:raise ValueError("start_date cannot be later than next due date")
        for sub in get_all():
            if (sub["name"]==name and sub["amount_cents"]==amount_cents
                    and sub["currency"]==currency and sub["cadence"]==cadence
                    and sub["next_due_ms"] is not None and _subscription_due(sub["next_due_ms"])==due):
                conflicts=[]
                if first and (sub.get("start_ms") is None or _subscription_due(sub["start_ms"])!=first):conflicts.append("start_date")
                if payment_channel and sub.get("payment_channel","").casefold()!=payment_channel.casefold():conflicts.append("payment_channel")
                if auto_renew is not None and sub.get("auto_renew",True)!=auto_renew:conflicts.append("auto_renew")
                if notify is not None and sub.get("notify",False)!=notify:conflicts.append("notify")
                if notify_days_before is not None and sub.get("notify_days_before")!=notify_days_before:conflicts.append("notify_days_before")
                if conflicts:
                    result = {"error":"subscription already exists but specified fields differ; use edit_subscription",
                              "subscription_id":sub["id"]}
                    if include_read_details.get():
                        result["conflicting_fields"] = conflicts
                    return result
                return {"created":False,"already_exists":True,"subscription_id":sub["id"],"source":"Wallos"}
        sid=add(name,amount_cents,currency,cadence,next_due_ms,payment_channel,
                start_date=start_date,auto_renew=True if auto_renew is None else auto_renew,
                notify=False if notify is None else notify,
                notify_days_before=notify_days_before)
        created=next((s for s in get_all() if s["id"]==sid),None)
        verified=bool(created and (first is None or
            (created.get("start_ms") is not None and _subscription_due(created["start_ms"])==first)))
        result = {"created":True,"subscription_id":sid,"source":"Wallos","verified":verified}
        if include_read_details.get():
            result["subscription"] = created
        return result
    except (WallosError,ValueError,OverflowError) as exc:
        return {"error":str(exc)}


@_tool(MUTATES_LEDGER, retry=(
    "Read the subscription again after an unknown outcome. Resubmit only if the intended "
    "fields still need changing."
))
def edit_subscription(subscription_id:int,name:str|None=None,amount_cents:int|None=None,
                      currency:str|None=None,cadence:str|None=None,next_due_ms:int|None=None,
                      start_date:str|None=None,payment_channel:str|None=None,
                      auto_renew:bool|None=None,notify:bool|None=None,
                      notify_days_before:int|None=None,active:bool|None=None) -> ToolResult:
    """Edit an existing Wallos subscription by ID; only supplied fields change.
    start_date is YYYY-MM-DD in the configured Finance timezone.
    """
    from wallos_api import edit,get_all,subscription_precondition,WallosError
    try:
        if not isinstance(subscription_id,int) or subscription_id<1:raise ValueError("bad subscription ID")
        changes={k:v for k,v in locals().items()
                 if k not in ("subscription_id","edit","get_all","WallosError") and v is not None}
        # Only API-editable fields may reach the Wallos adapter.
        allowed={"name","amount_cents","currency","cadence","next_due_ms",
                 "start_date","payment_channel","auto_renew","notify","notify_days_before","active"}
        changes={k:v for k,v in changes.items() if k in allowed}
        if not changes:raise ValueError("No changes supplied")
        _subscription_fields(name,amount_cents,currency,cadence,next_due_ms,start_date,notify_days_before)
        original=next((s for s in get_all() if s["id"]==subscription_id),None)
        if original is None:raise ValueError("Subscription not found")
        first=_subscription_date(start_date) if start_date else (
            _subscription_due(original["start_ms"]) if original.get("start_ms") else None)
        due=_subscription_due(next_due_ms if next_due_ms is not None else original["next_due_ms"])
        if first and first>due:raise ValueError("start_date cannot be later than next due date")
        edit(subscription_id,**subscription_precondition(original),**changes)
        updated=next((s for s in get_all() if s["id"]==subscription_id),None)
        if updated is None:return {"updated":True,"verified":False,"error":"Wallos edit succeeded but readback missing"}
        expected={"name":"name","amount_cents":"amount_cents","currency":"currency",
                  "cadence":"cadence","next_due_ms":"next_due_ms","payment_channel":"payment_channel",
                  "auto_renew":"auto_renew","notify":"notify","notify_days_before":"notify_days_before",
                  "active":"active"}
        mismatches=[]
        for key,value in changes.items():
            if key=="start_date":
                if updated.get("start_ms") is None or _subscription_due(updated["start_ms"])!=_subscription_date(value):
                    mismatches.append(key)
            elif key=="next_due_ms":
                if updated.get(key) is None or _subscription_due(updated[key])!=_subscription_due(value):mismatches.append(key)
            elif key in expected and updated.get(expected[key])!=value:
                mismatches.append(key)
        result = {"updated":True,"subscription_id":subscription_id,"verified":not mismatches,
                  "mismatches":mismatches,"source":"Wallos"}
        if include_read_details.get():
            result["subscription"] = updated
        return result
    except (WallosError,ValueError,OverflowError) as exc:
        return {"error":str(exc)}

@_tool(MUTATES_LEDGER, retry=(
    "Check the subscription list after an unknown outcome. If the subscription is gone, do not "
    "retry the deletion."
))
def delete_subscription(subscription_id:int,confirm:bool=False) -> ToolResult:
    """Permanently DELETE a Wallos subscription by ID and detach its finance payment links.
    This is not the same as edit_subscription(active=false), which keeps history and only
    stops renewal. Requires confirm=true. Does not initiate or refund any payment.
    """
    from wallos_api import delete,get_all,subscription_precondition,WallosError,SubscriptionChanged
    from subscription_sync import subscription_write_guard
    from fastapi import HTTPException
    attempted=False
    try:
        if not isinstance(subscription_id,int) or subscription_id<1:raise ValueError("bad subscription ID")
        if confirm is not True:raise ValueError("confirm=true is required for permanent subscription deletion")
        original=next((s for s in get_all() if s["id"]==subscription_id),None)
        if original is None:raise ValueError("Subscription not found")
        links_removed=None;cleanup_error=None
        with subscription_write_guard():
            attempted=True
            delete(subscription_id,**subscription_precondition(original))
            try:
                import app as core
                with core.db_connection() as db:
                    links_removed=db.execute("DELETE FROM tx_subscription_links WHERE sub_id=?",
                                             (subscription_id,)).rowcount
            except Exception:
                cleanup_error="Wallos deleted the subscription, but its Finance links could not be removed"
        remaining=next((s for s in get_all() if s["id"]==subscription_id),None)
        result={"deleted":remaining is None,"verified":remaining is None,
                "subscription_id":subscription_id,
                "finance_links_removed":links_removed,"cleanup_error":cleanup_error,
                "source":"Wallos"}
        if include_read_details.get():
            result["deleted_subscription"] = original
        if remaining is not None:
            result["error"]="Wallos delete reported success but readback still shows the subscription"
        return result
    except SubscriptionChanged as exc:
        return {"error":str(exc),"deleted":False,"subscription_id":subscription_id}
    except (WallosError,ValueError,OverflowError,HTTPException) as exc:
        result={"error":_error_detail(exc)}
        if attempted:
            # A timeout after the POST is indistinguishable from a failed send.
            # Never let the caller assume the subscription still exists.
            result.update({"deleted":None,"verified":False,"subscription_id":subscription_id,
                           "warning":"Wallos delete request may have been sent; re-read subscriptions before retrying"})
        return result

@_tool(READ_ONLY)
def personal_finance_long_term_trends(
        months: Annotated[int, Field(ge=2, le=36, description="How many months back to include.")] = 12) -> ToolResult:
    """Historical monthly spending by currency, including linked refund deductions."""
    from integration import trends
    if not 2<=months<=36:return {"error":"months must be 2..36"}
    return trends(months)

@_tool(MUTATES_LEDGER, retry=(
    "Read the current record and compare the requested fields before resubmitting an edit."
))
def edit_record(tx_id: Annotated[int, Field(gt=0)],
                amount_cents: Annotated[int, Field(gt=0, le=100_000_000_000)] | None = None,
                merchant: Annotated[str, Field(max_length=140)] | None = None,
                category: Annotated[str, Field(max_length=64)] | None = None,
                timestamp_ms: Annotated[int, Field(gt=946684800000, lt=4102444800000)] | None = None) -> ToolResult:
    """Correct an existing ledger entry; timestamp_ms is the actual event time."""
    from integration import edit_transaction, Edit
    values={k:v for k,v in {"amount_cents":amount_cents,"merchant":merchant,
                            "category":category,"timestamp_ms":timestamp_ms}.items()
            if v is not None}
    return edit_transaction(tx_id,Edit(**values))

@_tool(MUTATES_IDEMPOTENT, retry=(
    "Reuse the same UUID request_id and the original fields. The key identifies the original "
    "record even after edits, and a deleted record is not recreated."
))
def add_record(request_id: RequestId,
               timestamp_ms: Annotated[int, Field(gt=946684800000, lt=4102444800000)],
               amount_cents: Annotated[int, Field(gt=0, le=100_000_000_000)],
               direction: Literal["EXPENSE", "INCOME"] = "EXPENSE",
               currency: Literal["CNY","USD","HKD","EUR","JPY","GBP"] = "CNY",
               category: Annotated[str, Field(max_length=64)] = "OTHER",
               merchant: Annotated[str, Field(max_length=140)] = "") -> ToolResult:
    """Append one real manual income or expense to the ledger.
    request_id must be a UUID; a retry with the same request_id returns the same row
    and sets current_record_differs if that row was later edited. Values are integer cents.
    """
    import app as core
    from fastapi import HTTPException
    from pydantic import ValidationError
    from wallos_ledger import NewEntry,add_manual
    try:
        entry=NewEntry(idempotency_key=request_id,timestamp_ms=timestamp_ms,
                       amount_cents=amount_cents,currency=currency,direction=direction,
                       category=category,merchant=merchant)
        event_id="wallos:manual:"+request_id.lower()
        result=add_manual(entry)
        if result.get("created"):
            return {**result,"request_id":request_id.lower()}
        with core.db_connection() as db:
            row=db.execute("""SELECT timestamp_ms,amount_cents,currency,direction,category,merchant
                              FROM transactions WHERE event_id=?""",(event_id,)).fetchone()
        # A later edit is legitimate; never turn a replay into a spurious conflict.
        same=bool(row) and (row["timestamp_ms"]==entry.timestamp_ms
                and row["amount_cents"]==entry.amount_cents and row["currency"]==entry.currency
                and row["direction"]==entry.direction
                and row["category"]==result.get("category",entry.category)
                and row["merchant"]==entry.merchant)
        reply = {**result,"request_id":request_id.lower(),"idempotent_replay":True}
        if include_read_details.get():
            reply["current_record_differs"] = not same
        return reply
    except (ValidationError,HTTPException,ValueError) as exc:
        return {"error":_error_detail(exc)}

@_tool(MUTATES_IDEMPOTENT, retry=_BATCH_RETRY)
def create_transactions(request_id: RequestId,
                        items: Annotated[list[CreateItem], Field(min_length=1, max_length=100)]) -> ToolResult:
    """Create 1..100 manual entries in one all-or-nothing batch.

    Each item is a typed object: timestamp_ms, amount_cents, direction,
    currency, category and merchant. The schema rejects out-of-range timestamps,
    non-positive amounts and unknown currencies before anything is written.

    If any item fails validation or writing, nothing is written; per-item
    results carry ok/written plus id or error.

    Idempotent: replaying the same request_id with the same items returns the
    stored response (idempotent_replay=true) and never creates a second copy.
    The same request_id with different items is rejected.
    """
    from mcp_batch import create_transactions as run_batch
    from mcp_batch_schemas import to_payloads
    return run_batch(request_id, to_payloads(items))

@_tool(MUTATES_IDEMPOTENT, retry=_BATCH_RETRY)
def update_transactions(request_id: RequestId,
                        items: Annotated[list[UpdateItem], Field(min_length=1, max_length=100)]) -> ToolResult:
    """Update 1..100 existing entries in one all-or-nothing batch.

    Each item requires id (the ledger row id) and at least one of amount_cents,
    merchant, category or timestamp_ms. Include the optional event_id returned by
    list_transactions to verify the row's identity before editing. If any item
    fails validation or writing, nothing is written; per-item results carry
    ok/written plus changed_fields or error.

    Idempotent by request_id with the same replay rules as create_transactions.
    """
    from mcp_batch import update_transactions as run_batch
    from mcp_batch_schemas import to_payloads
    return run_batch(request_id, to_payloads(items))

@_tool(MUTATES_IDEMPOTENT, retry=(
    "Repeating the same exclusion keeps the record excluded. Check its review status first if "
    "it may have been changed since."
))
def exclude_record(tx_id:int) -> ToolResult:
    """Exclude one ledger record from spending/income totals without deleting it.
    The row stays visible for reconciliation. Refund-linked records must be unlinked first.
    """
    from fastapi import HTTPException
    from pydantic import ValidationError
    from wallos_ledger import ReviewEntry,review
    try:
        if not isinstance(tx_id,int) or tx_id<1:raise ValueError("bad transaction ID")
        result=review(tx_id,ReviewEntry(status="excluded"))
        return {**result,"tx_id":tx_id,"review_status":"excluded"}
    except (HTTPException,ValidationError,ValueError) as exc:
        return {"error":_error_detail(exc)}

@_tool(MUTATES_LEDGER, retry=(
    "Check whether the record still exists after an unknown outcome. Repeating a successful "
    "deletion cannot recover its undo receipt."
))
def delete_record(tx_id:int,confirm:bool=False) -> ToolResult:
    """Delete one ordinary ledger record and publish a sync_v2 tombstone.

    Requires confirm=true. Refuses refund-linked or bank-statement-matched
    records. Split breakdowns and subscription links are removed with the
    record. The removal is reversible: the response carries operation_id, and
    undo_operation restores the same transaction id and fields with a newer
    sync revision. Undo of a deletion only works until a new record reuses the
    event_id; the restore then refuses rather than overwrite it.
    """
    import app as core
    from fastapi import HTTPException
    from sync_v2 import latest
    import undo_operations
    from mcp_access import token_identity
    try:
        if not isinstance(tx_id,int) or tx_id<1:raise ValueError("bad transaction ID")
        if confirm is not True:raise ValueError("confirm=true is required for permanent record deletion")
        operation_id = undo_operations.new_operation_id("del")
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            row=db.execute("SELECT event_id FROM transactions WHERE id=?",(tx_id,)).fetchone()
            if row is None:raise ValueError("Transaction not found")
            if db.execute("SELECT 1 FROM refund_links WHERE original_tx_id=? OR refund_tx_id=? LIMIT 1",
                          (tx_id,tx_id)).fetchone():
                raise ValueError("Unlink refunds before deleting this transaction")
            if db.execute("SELECT 1 FROM statement_rows WHERE matched_tx_id=? LIMIT 1",(tx_id,)).fetchone():
                raise ValueError("Transaction is matched to a bank statement row; unmatch it first")
            event_id=row["event_id"]
            snapshot=undo_operations.snapshot_delete(db,tx_id)
            undo_operations.register(db, operation_id=operation_id, kind="delete",
                                     principal=token_identity.get(), state=snapshot)
            links=db.execute("DELETE FROM tx_subscription_links WHERE tx_id=?",(tx_id,)).rowcount
            splits=db.execute("DELETE FROM transaction_splits WHERE transaction_id=?",(tx_id,)).rowcount
            # A deleted row must stop counting in tag totals; undo re-links the
            # tag names captured in the snapshot above.
            db.execute("DELETE FROM transaction_tags WHERE tx_id=?",(tx_id,))
            db.execute("DELETE FROM transactions WHERE id=?",(tx_id,))
            tombstone=latest(db,event_id)
            if tombstone is None or tombstone["action"]!="delete":
                # The DB trigger normally writes this; fall back so an upgraded
                # database without the trigger cannot drop a deletion silently.
                import time as _time
                db.execute("""INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
                              VALUES(?,'delete',NULL,?)""",(event_id,int(_time.time()*1000)))
                tombstone=latest(db,event_id)
        return {"deleted":True,"tx_id":tx_id,"event_id":event_id,
                "operation_id":operation_id,
                "tombstone_revision":tombstone["revision"],
                "tombstone_action":tombstone["action"],
                "subscription_links_removed":links,"splits_removed":splits,
                "verified":tombstone["action"]=="delete"}
    except (HTTPException,ValueError) as exc:
        return {"error":_error_detail(exc)}

@_tool(MUTATES_IDEMPOTENT, retry=(
    "Repeat the same operation_id. A completed undo reports already_undone=true without "
    "applying it again."
))
def undo_operation(operation_id:str) -> ToolResult:
    """Undo one recorded batch write, import or record deletion.

    operation_id comes from create_transactions, update_transactions,
    execute_import or delete_record. Undo reads only the record ids and field
    values stored with that operation; it never infers targets from the
    current ledger. A batch update is refused if any recorded record changed
    after the operation, so a later edit is not overwritten. Deleting an
    imported or batch-created record that is now refund-linked or matched to a
    bank statement is refused until that link is removed. Everything runs in
    one transaction; a failure changes nothing. Calling undo twice reports
    already_undone=true without writing again. An OAuth client can undo only
    its own operations; the local administrator can undo any operation on the
    current ledger. A delete undo restores the same transaction id and fields
    with a newer sync revision than the tombstone, so clients converge to the
    restored record.
    """
    from undo_operations import undo
    return undo(operation_id)


@_tool(READ_ONLY)
def list_merchant_rules() -> ToolResult:
    """List the owner's merchant-to-category rules, newest first.

    Each item has id, needle, category, sub_id and created_at. Rules only
    classify future transactions recorded as OTHER; they never rewrite
    existing ledger rows.
    """
    import app as core
    from integration import list_rules
    with core.db_connection() as db:
        return list_rules(db)

@_tool(MUTATES_LEDGER, retry=(
    "Read the rule by ID and compare its current values before resubmitting an update."
))
def update_merchant_rule(rule_id:int, needle:str|None=None, category:str|None=None) -> ToolResult:
    """Change an existing merchant rule's needle and/or category.

    Only supplied fields change. needle is the case-insensitive merchant
    substring; category must be a built-in category name. Duplicate needles and
    unknown categories are rejected. Existing transactions are not rewritten.
    """
    import sqlite3
    import app as core
    from fastapi import HTTPException
    from integration import update_rule
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return update_rule(db, rule_id, needle=needle, category=category)
    except (HTTPException, sqlite3.IntegrityError) as exc:
        return {"error": _error_detail(exc)}

@_tool(MUTATES_LEDGER, retry=(
    "Check whether the rule still exists before retrying a deletion."
))
def delete_merchant_rule(rule_id:int) -> ToolResult:
    """Delete one merchant rule by ID. Existing transactions are not changed."""
    import app as core
    from fastapi import HTTPException
    from integration import remove_rule
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return remove_rule(db, rule_id)
    except HTTPException as exc:
        return {"error": _error_detail(exc)}

@_tool(MUTATES_LEDGER, retry=(
    "Check the merchant rule list first. A matching merchant needle may already be registered."
))
def register_merchant_rule(needle: Annotated[str, Field(min_length=3, max_length=120)],
                           category: Annotated[str, Field(max_length=64)]) -> ToolResult:
    """After owner confirmation, classify future OTHER transactions from this merchant."""
    from integration import rule_add, Rule
    return rule_add(Rule(needle=needle,category=category))

@_tool(MUTATES_LEDGER, retry=(
    "Verify the refund's existing link and amount before retrying. A second call can be "
    "rejected if the refund is already linked."
))
def link_refund(original_tx_id:int,refund_tx_id:int,amount_cents:int) -> ToolResult:
    """Associate an existing income record with a previous expense as a refund.
    Never invent a payment or refund transaction.
    """
    from integration import refund, Refund
    return refund(Refund(original_tx_id=original_tx_id,refund_tx_id=refund_tx_id,amount_cents=amount_cents))

@_tool(READ_ONLY)
def finance_reconciliation_queue() -> ToolResult:
    """Return unresolved statement reconciliation items requiring review."""
    import app as core
    with core.db_connection() as db:
        rows=db.execute("SELECT * FROM statement_rows WHERE matched_tx_id IS NULL ORDER BY id DESC LIMIT 100").fetchall()
    return {"items":[dict(r) for r in rows]}

@_tool(READ_ONLY)
def finance_duplicate_review(limit:int=50) -> ToolResult:
    """Return transactions flagged as possible duplicates."""
    import app as core
    limit=max(1,min(100,limit))
    with core.db_connection() as db:
        rows=db.execute("SELECT * FROM transactions WHERE review_status='possible_duplicate' ORDER BY timestamp_ms DESC LIMIT ?",(limit,)).fetchall()
    return {"items":[{**dict(r),
                       "event_time_needs_confirmation":bool(r["event_time_needs_confirmation"])}
                     for r in rows]}

def _month_key(value:str) -> str:
    if not isinstance(value,str) or len(value)!=7:raise ValueError("month must be YYYY-MM")
    try:
        year,month=map(int,value.split("-"))
    except ValueError:
        raise ValueError("month must be YYYY-MM")
    if not (2000<=year<=2099 and 1<=month<=12) or value!=f"{year:04d}-{month:02d}":
        raise ValueError("month must be YYYY-MM")
    return value

@_tool(READ_ONLY)
def get_monthly_budget(month: Annotated[str, Field(pattern=r"^\d{4}-(0?[1-9]|1[0-2])$",
                                                   description="Calendar month, YYYY-MM.")]) -> ToolResult:
    """Return the personal CNY daily-expense budget for YYYY-MM in integer cents.
    null means no budget is set. This is separate from Wallos subscription budgets
    and from any Android-local budget.
    """
    import app as core
    try:
        month=_month_key(month)
        with core.db_connection() as db:
            row=db.execute("SELECT amount_cents FROM expense_budgets WHERE month=?",(month,)).fetchone()
        return {"month":month,"budget_cny_cents":row[0] if row else None}
    except ValueError as exc:
        return {"error":_error_detail(exc)}

@_tool(MUTATES_IDEMPOTENT, retry=(
    "Repeat the same month and value only if still intended. Zero clears the budget, and a "
    "replay can replace an intervening change."
))
def set_monthly_budget(month: Annotated[str, Field(pattern=r"^\d{4}-(0?[1-9]|1[0-2])$")],
                       amount_cents: Annotated[int, Field(ge=0, le=100_000_000_000)]) -> ToolResult:
    """Set the personal CNY daily-expense budget for YYYY-MM in integer cents.
    amount_cents=0 clears the month. This is separate from Wallos subscription budgets
    and from any Android-local budget.
    """
    from pydantic import ValidationError
    from wallos_ledger import BudgetUpdate,set_monthly_budget as _set_monthly_budget
    try:
        month=_month_key(month)
        if isinstance(amount_cents,bool) or not isinstance(amount_cents,int):
            raise ValueError("amount_cents must be an integer")
        return _set_monthly_budget(month,BudgetUpdate(amount_cents=amount_cents))
    except (ValidationError,ValueError) as exc:
        return {"error":_error_detail(exc)}

# --- Import / export / backup / WebDAV -------------------------------------

_MAX_IMPORT_BYTES = 3_000_000
_MAX_ARCHIVE_BYTES = 64 * 1024 * 1024


def _decode_base64(value: str, max_bytes: int) -> bytes:
    import base64, binascii
    if not isinstance(value, str) or not value.strip():
        raise ValueError("content_base64 is required")
    compact = "".join(value.split())
    if len(compact) > (max_bytes * 4) // 3 + 8:
        raise ValueError("content_base64 is larger than the allowed size")
    try:
        data = base64.b64decode(compact, validate=True)
    except (binascii.Error, ValueError):
        raise ValueError("content_base64 is not valid base64") from None
    if len(data) > max_bytes:
        raise ValueError("decoded content is larger than the allowed size")
    return data


def _backup_sources() -> dict:
    import app as core
    import config as deployment
    import oauth_support
    return {"transactions": core.DB, "wallos": deployment.WALLOS_DB,
            "oauth": oauth_support.OAUTH_DB}


def _create_backup_archive(path) -> dict:
    import backup_snapshot
    return backup_snapshot.create_archive(path, _backup_sources())


@_tool(READ_ONLY)
def preview_import(content_base64:str, filename:str="import.csv") -> ToolResult:
    """Classify a normalized ledger CSV/XLSX without writing the database.

    The file uses the same required columns as POST /api/v1/import/standard-csv:
    timestamp_ms, amount_cents, currency, direction, source, merchant, plus
    optional category and external_id. Each row is returned as valid,
    duplicate or error with a reason. valid rows would be inserted by
    execute_import; duplicate rows already exist (or were deleted and are
    protected by a tombstone); error rows are invalid and are never written.
    XLSX is read without an external dependency. The preview never writes.
    """
    import app as core
    import transaction_import
    try:
        data = _decode_base64(content_base64, _MAX_IMPORT_BYTES)
        with core.db_connection() as db:
            return transaction_import.preview(db, data, filename)
    except (ValueError, OSError) as exc:
        return {"error": _error_detail(exc)}


@_tool(MUTATES_LEDGER, retry=(
    "The same file is deduplicated by event ID, including deleted records. A new call "
    "classifies the current ledger and cannot recover the first undo receipt."
))
def execute_import(content_base64:str, filename:str="import.csv") -> ToolResult:
    """Write the valid rows of a normalized ledger CSV/XLSX in one transaction.

    Row classification is exactly the preview_import classification: when the
    ledger has not changed between the two calls, the valid/duplicate/error
    groups match. Every inserted row is linked to the returned operation_id so
    a later undo can restore the pre-import state. Retrying the same file is
    safe for the ledger: identical event ids are ignored as duplicates.
    """
    import app as core
    import transaction_import
    from mcp_access import token_identity
    try:
        data = _decode_base64(content_base64, _MAX_IMPORT_BYTES)
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return transaction_import.execute(db, data, filename,
                                              principal=token_identity.get())
    except (ValueError, OSError) as exc:
        return {"error": _error_detail(exc)}


@_tool(READ_ONLY)
def export_transactions_csv(include_optional_columns: bool = True) -> ToolResult:
    """Export the whole ledger as the App-compatible bill CSV.

    The first eight columns are the frozen v1 contract: 时间, 类型, 金额（元）,
    分类, 商户, 账户, 来源, 备注. With ``include_optional_columns`` (default
    on, matching the App default) four columns are appended: 标签, 父分类,
    审核状态, 币种, and ``csv_contract_version`` is 2. Pass false to get the
    exact v1 bytes. The backend does not receive account or note fields from
    the sync protocol, so those two columns are empty. Rows are newest first.

    Review status is not a parameter and never filters rows: every status
    (unverified, confirmed, excluded, transfer, refund, possible_duplicate and
    duplicate) is returned. This is also the default of
    GET /api/v1/export/standard-csv when its optional review_status parameter
    is omitted; that parameter remains only for existing callers. The response
    includes row_count and the SHA-256 of the exact CSV bytes.
    """
    import app as core
    import app_csv_export
    try:
        with core.db_connection() as db:
            return app_csv_export.export_csv(
                db, include_optional_columns=include_optional_columns)
    except ValueError as exc:
        return {"error": _error_detail(exc)}


@_tool(READ_ONLY)
def export_backup() -> ToolResult:
    """Export a verified SQLite backup archive as base64.

    The archive is the deploy backup layout: transactions.sqlite3, optional
    wallos.sqlite3 / oauth.sqlite3, and manifest.json. Snapshots use SQLite's
    online backup API and are integrity-checked before being packed. The
    response contains the archive SHA-256, size, manifest and the per-database
    ledger digest. No live database content is modified.
    """
    import base64, tempfile
    try:
        with tempfile.TemporaryDirectory(prefix="openmargin-export-") as tmp:
            from pathlib import Path
            path = Path(tmp) / "backup.zip"
            info = _create_backup_archive(path)
            data = path.read_bytes()
        if len(data) > _MAX_ARCHIVE_BYTES:
            raise ValueError("Backup archive is larger than the MCP transfer limit")
        return {**info, "size_bytes": len(data),
                "archive_base64": base64.b64encode(data).decode("ascii")}
    except (ValueError, OSError, RuntimeError) as exc:
        return {"error": _error_detail(exc)}


@_tool(MUTATES_LEDGER, retry=(
    "Verify the current ledger and what changed after the restore attempt. Reapplying an "
    "archive can overwrite subsequent ledger changes."
))
def restore_backup(archive_base64:str, confirm:bool=False,
                   archive_sha256:str|None=None) -> ToolResult:
    """Restore the finance ledger from a backup archive. Requires confirm=true.

    Without confirm=true this returns an error and changes nothing. The
    archive is fully verified (zip bounds, manifest, per-database SHA-256,
    SQLite integrity_check, required columns) before any write. Restore then
    replaces table data inside one BEGIN IMMEDIATE transaction; any failure
    rolls back to the exact prior state. A pre-restore safety archive is
    written first. Only the finance ledger is restored; Wallos and OAuth
    databases in the archive are not applied. Restart the backend afterwards
    so the sync identity is rotated.
    """
    import hashlib, time
    import app as core
    import backup_snapshot
    import import_operations
    if confirm is not True:
        return {"error": "confirm=true is required for backup restore",
                "restored": False}
    try:
        data = _decode_base64(archive_base64, _MAX_ARCHIVE_BYTES)
        if archive_sha256 and hashlib.sha256(data).hexdigest() != archive_sha256:
            raise ValueError("archive_sha256 does not match the supplied archive")
        manifest, entries = backup_snapshot.read_archive(data)
        entry = next((item for item in manifest["databases"]
                      if item.get("name") == "transactions"), None)
        if entry is None:
            raise ValueError("Backup archive does not contain the finance ledger")
        snapshot_bytes = entries[entry["file"]]
        backup_snapshot.BACKUP_DIR.mkdir(parents=True, exist_ok=True, mode=0o700)
        safety = backup_snapshot.BACKUP_DIR / (
            "pre-restore-" + time.strftime("%Y%m%d-%H%M%S") + "-"
            + import_operations.new_operation_id("safety") + ".zip")
        _create_backup_archive(safety)
        result = backup_snapshot.restore_finance(core.DB, snapshot_bytes)
        operation_id = import_operations.new_operation_id("rst")
        record_error = None
        try:
            with core.db_connection() as db:
                db.execute("BEGIN IMMEDIATE")
                import_operations.create(
                    db, operation_id=operation_id, kind="backup_restore",
                    created_at_ms=int(time.time() * 1000),
                    source_name=entry.get("file", "transactions.sqlite3"),
                    total_rows=result["before"]["transactions"],
                    written_rows=result["after"]["transactions"],
                    details={"backup_created_at": manifest.get("created_at"),
                             "before_sha256": result["before"]["sha256"],
                             "after_sha256": result["after"]["sha256"]})
        except Exception as exc:  # restore already committed; never report it as failed
            operation_id = None
            record_error = _error_detail(exc)
        response = {"restored": True, "operation_id": operation_id,
                    "backup_created_at": manifest.get("created_at"),
                    "backup_ledger": entry.get("ledger"),
                    "before": result["before"], "after": result["after"],
                    "tables": result["tables"],
                    "pruned_tag_links": result.get("pruned_tag_links", 0),
                    "safety_archive": str(safety),
                    "warning": "Restart the backend to rotate the sync identity; "
                               "clients must resync after a restore."}
        if record_error:
            response["operation_record_error"] = record_error
        return response
    except (ValueError, OSError, RuntimeError) as exc:
        return {"error": _error_detail(exc), "restored": False}


@_tool(READ_ONLY)
def webdav_list_backups() -> ToolResult:
    """List backup archives on the configured WebDAV server.

    Credentials come only from FINANCE_WEBDAV_URL / FINANCE_WEBDAV_USERNAME /
    FINANCE_WEBDAV_PASSWORD and are never returned. Only files named
    open-margin-backup-YYYYMMDD-HHMMSS.zip are listed, newest first.
    """
    from webdav_client import WebDavError, config_from_env, list_backups
    try:
        items = list_backups(config_from_env())
        return {"items": items, "count": len(items)}
    except WebDavError as exc:
        return {"error": _error_detail(exc)}


@_tool(MUTATES_LEDGER, retry=(
    "After an unknown outcome, check WebDAV for the expected archive before retrying. A new "
    "upload can create another backup and run retention again."
))
def webdav_upload_backup() -> ToolResult:
    """Create a verified backup archive and upload it to WebDAV.

    The upload uses a temporary PUT followed by MOVE when the server supports
    it, then keeps at most 10 remote backup files. Credentials are read from
    the environment only and are never included in the response.
    """
    import tempfile
    from pathlib import Path
    from webdav_client import (WebDavError, backup_name, config_from_env,
                               prune_backups, upload_backup)
    try:
        config = config_from_env()
        with tempfile.TemporaryDirectory(prefix="openmargin-upload-") as tmp:
            path = Path(tmp) / "backup.zip"
            info = _create_backup_archive(path)
            data = path.read_bytes()
        name = backup_name()
        upload_backup(config, name, data)
        try:
            pruned = prune_backups(config, keep=10)
        except WebDavError as exc:
            return {"uploaded": True, "name": name, "size_bytes": len(data),
                    "sha256": info["sha256"], "manifest": info["manifest"],
                    "pruned": 0, "prune_error": _error_detail(exc)}
        return {"uploaded": True, "name": name, "size_bytes": len(data),
                "sha256": info["sha256"], "manifest": info["manifest"],
                "pruned": pruned}
    except (WebDavError, ValueError, OSError, RuntimeError) as exc:
        return {"uploaded": False, "error": _error_detail(exc)}


@_tool(READ_ONLY)
def webdav_download_backup(name:str) -> ToolResult:
    """Download one backup archive from WebDAV by its exact file name.

    Returns the archive as base64 together with its SHA-256, size and verified
    manifest. Credentials are read from the environment only and never
    returned. Files larger than 64 MiB are rejected for MCP transport.
    """
    import base64, hashlib
    import backup_snapshot
    from webdav_client import WebDavError, config_from_env, download_backup
    try:
        data = download_backup(config_from_env(), name)
        if len(data) > _MAX_ARCHIVE_BYTES:
            raise ValueError("Backup archive is larger than the MCP transfer limit")
        manifest, _entries = backup_snapshot.read_archive(data)
        return {"name": name, "size_bytes": len(data),
                "sha256": hashlib.sha256(data).hexdigest(),
                "manifest": manifest,
                "archive_base64": base64.b64encode(data).decode("ascii")}
    except (WebDavError, ValueError, OSError) as exc:
        return {"error": _error_detail(exc)}

