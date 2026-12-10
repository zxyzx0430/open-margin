"""Register Finance MCP tools in catalog order and implement ledger tools."""
from typing import Annotated

from pydantic import Field

from mcp_access import include_read_details
from mcp_batch_schemas import CreateItem, UpdateItem, RequestId
from mcp_contract import ToolError, ToolResult, fail
from mcp_runtime import (MAX_MCP_REQUEST_BYTES, READ_ONLY, MUTATES_LEDGER, MUTATES_IDEMPOTENT,
                         _BATCH_RETRY, _tool, _error_detail, mcp)
from wallos_ledger import ACTUAL_LEDGER_ROW, LedgerCurrency, LedgerDirection, ManualTimestamp, MerchantName

__all__ = [
    "list_transactions",
    "list_recent_transactions",
    "spending_summary",
    "personal_finance_long_term_trends",
    "edit_record",
    "add_record",
    "create_transactions",
    "update_transactions",
    "exclude_record",
    "delete_record",
    "undo_operation",
    "list_merchant_rules",
    "update_merchant_rule",
    "delete_merchant_rule",
    "register_merchant_rule",
    "link_refund",
    "finance_reconciliation_queue",
    "finance_duplicate_review",
    "get_monthly_budget",
    "set_monthly_budget",
    "mcp",
    "MAX_MCP_REQUEST_BYTES",
    "get_bookkeeping_context",
    "create_category",
    "rename_category",
    "delete_category",
    "hide_category",
    "restore_category",
    "set_category_parent",
    "list_tags",
    "tag_summary",
    "create_tag",
    "rename_tag",
    "delete_tag",
    "tag_record",
    "tag_transactions",
    "get_subscription_list",
    "get_recurring_expense_candidates",
    "add_subscription",
    "edit_subscription",
    "delete_subscription",
    "preview_import",
    "execute_import",
    "export_transactions_csv",
    "export_backup",
    "restore_backup",
    "webdav_list_backups",
    "webdav_upload_backup",
    "webdav_download_backup",
]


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
        return fail("INVALID_ARGUMENT", str(exc))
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

# Domain imports register tools in the existing discovery order.
from mcp_catalog import (
    get_bookkeeping_context,
    create_category,
    rename_category,
    delete_category,
    hide_category,
    restore_category,
    set_category_parent,
    list_tags,
    tag_summary,
    create_tag,
    rename_tag,
    delete_tag,
    tag_record,
    tag_transactions,
)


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
    if end_ms<=start_ms or end_ms-start_ms>366*86400000: return fail("INVALID_ARGUMENT", "invalid time range")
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

from mcp_subscriptions import (
    get_subscription_list,
    get_recurring_expense_candidates,
    add_subscription,
    edit_subscription,
    delete_subscription,
)


@_tool(READ_ONLY)
def personal_finance_long_term_trends(
        months: Annotated[int, Field(ge=2, le=36, description="How many months back to include.")] = 12) -> ToolResult:
    """Historical monthly spending by currency, including linked refund deductions."""
    from integration import trends
    if not 2<=months<=36:return fail("INVALID_ARGUMENT", "months must be 2..36")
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
               timestamp_ms: ManualTimestamp,
               amount_cents: Annotated[int, Field(gt=0, le=100_000_000_000)],
               direction: LedgerDirection = "EXPENSE",
               currency: LedgerCurrency = "CNY",
               category: Annotated[str, Field(max_length=64)] = "OTHER",
               merchant: MerchantName = "") -> ToolResult:
    """Append one real manual income or expense to the ledger.
    request_id must be a UUID; a retry with the same request_id returns the same row
    and sets current_record_differs if that row was later edited. Values are integer cents.
    """
    import app as core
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
    except ValueError as exc:
        return fail("INVALID_ARGUMENT", _error_detail(exc))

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
    from wallos_ledger import ReviewEntry,review
    try:
        if not isinstance(tx_id,int) or tx_id<1:raise ValueError("bad transaction ID")
        result=review(tx_id,ReviewEntry(status="excluded"))
        return {**result,"tx_id":tx_id,"review_status":"excluded"}
    except ValueError as exc:
        return fail("INVALID_ARGUMENT", _error_detail(exc))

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
    from sync_v2 import latest
    import undo_operations
    from mcp_access import token_identity
    try:
        if not isinstance(tx_id,int) or tx_id<1:raise ValueError("bad transaction ID")
        if confirm is not True:raise ToolError("CONFIRMATION_REQUIRED", "confirm=true is required for permanent record deletion")
        operation_id = undo_operations.new_operation_id("del")
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            row=db.execute("SELECT event_id FROM transactions WHERE id=?",(tx_id,)).fetchone()
            if row is None:raise ToolError("NOT_FOUND", "Transaction not found")
            if db.execute("SELECT 1 FROM refund_links WHERE original_tx_id=? OR refund_tx_id=? LIMIT 1",
                          (tx_id,tx_id)).fetchone():
                raise ToolError("CONFLICT", "Unlink refunds before deleting this transaction")
            if db.execute("SELECT 1 FROM statement_rows WHERE matched_tx_id=? LIMIT 1",(tx_id,)).fetchone():
                raise ToolError("CONFLICT", "Transaction is matched to a bank statement row; unmatch it first")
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
    except ValueError as exc:
        return fail("INVALID_ARGUMENT", _error_detail(exc))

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
    from integration import update_rule
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return update_rule(db, rule_id, needle=needle, category=category)
    except sqlite3.IntegrityError as exc:
        return fail("CONFLICT", _error_detail(exc))

@_tool(MUTATES_LEDGER, retry=(
    "Check whether the rule still exists before retrying a deletion."
))
def delete_merchant_rule(rule_id:int) -> ToolResult:
    """Delete one merchant rule by ID. Existing transactions are not changed."""
    import app as core
    from integration import remove_rule
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        return remove_rule(db, rule_id)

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
        return fail("INVALID_ARGUMENT", _error_detail(exc))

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
    from wallos_ledger import BudgetUpdate,set_monthly_budget as _set_monthly_budget
    try:
        month=_month_key(month)
        if isinstance(amount_cents,bool) or not isinstance(amount_cents,int):
            raise ValueError("amount_cents must be an integer")
        return _set_monthly_budget(month,BudgetUpdate(amount_cents=amount_cents))
    except ValueError as exc:
        return fail("INVALID_ARGUMENT", _error_detail(exc))

from mcp_files import (
    preview_import,
    execute_import,
    export_transactions_csv,
    export_backup,
    restore_backup,
    webdav_list_backups,
    webdav_upload_backup,
    webdav_download_backup,
)
