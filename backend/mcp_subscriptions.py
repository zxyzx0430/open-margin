"""Wallos subscription tools for the Finance MCP server."""
from datetime import date, datetime
from typing import Annotated, Literal

from pydantic import Field

from config import LOCAL_TIMEZONE
from mcp_access import include_read_details
from mcp_contract import ToolResult, fail, http_error_code
from mcp_runtime import READ_ONLY, MUTATES_LEDGER, _tool, _error_detail


@_tool(READ_ONLY)
def get_subscription_list() -> ToolResult:
    """Retrieve current scheduled subscriptions directly from Wallos (not actual confirmed charges)."""
    from wallos_api import get_all, WallosError
    try: return {"items":get_all(),"source":"Wallos"}
    except WallosError as exc:
        return fail("UPSTREAM_UNAVAILABLE", str(exc))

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
    from wallos_api import SubscriptionChanged, WallosError, add, get_all
    attempted = False
    subscription_id = None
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
                    details = {"subscription_id": sub["id"]}
                    if include_read_details.get():
                        details["conflicting_fields"] = conflicts
                    return fail("CONFLICT", "subscription already exists but specified fields differ; use edit_subscription",
                                details=details)
                return {"created":False,"already_exists":True,"subscription_id":sub["id"],"source":"Wallos"}
        attempted = True
        subscription_id = add(name,amount_cents,currency,cadence,next_due_ms,payment_channel,
                              start_date=start_date,auto_renew=True if auto_renew is None else auto_renew,
                              notify=False if notify is None else notify,
                              notify_days_before=notify_days_before)
        created=next((s for s in get_all() if s["id"]==subscription_id),None)
        verified=bool(created and (first is None or
            (created.get("start_ms") is not None and _subscription_due(created["start_ms"])==first)))
        result = {"created":True,"subscription_id":subscription_id,"source":"Wallos","verified":verified}
        if include_read_details.get():
            result["subscription"] = created
        return result
    except SubscriptionChanged as exc:
        return fail("CONFLICT", str(exc))
    except (WallosError, ValueError, OverflowError) as exc:
        if attempted:
            details = {"created": True if subscription_id is not None else None,
                       "verified": False, "outcome_unknown": subscription_id is None,
                       "warning": "Check the subscription list before retrying"}
            if subscription_id is not None:
                details["subscription_id"] = subscription_id
            return fail("UPSTREAM_UNAVAILABLE", str(exc), details=details)
        return fail("UPSTREAM_UNAVAILABLE" if isinstance(exc, WallosError) else "INVALID_ARGUMENT", str(exc))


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
    from wallos_api import SubscriptionChanged, WallosError, edit, get_all, subscription_precondition
    attempted = False
    write_acknowledged = False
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
        if original is None:
            return fail("NOT_FOUND", "Subscription not found")
        first=_subscription_date(start_date) if start_date else (
            _subscription_due(original["start_ms"]) if original.get("start_ms") else None)
        due=_subscription_due(next_due_ms if next_due_ms is not None else original["next_due_ms"])
        if first and first>due:raise ValueError("start_date cannot be later than next due date")
        attempted = True
        edit(subscription_id,**subscription_precondition(original),**changes)
        write_acknowledged = True
        updated=next((s for s in get_all() if s["id"]==subscription_id),None)
        if updated is None:
            return fail("UPSTREAM_UNAVAILABLE", "Wallos edit succeeded but readback missing",
                        details={"updated": True, "verified": False, "subscription_id": subscription_id,
                                 "warning": "Read the subscription again before retrying"})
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
    except SubscriptionChanged as exc:
        return fail("CONFLICT", str(exc))
    except (WallosError, ValueError, OverflowError) as exc:
        if attempted:
            return fail("UPSTREAM_UNAVAILABLE", str(exc),
                        details={"updated": True if write_acknowledged else None,
                                 "subscription_id": subscription_id, "verified": False,
                                 "outcome_unknown": not write_acknowledged,
                                 "warning": "Read the subscription again before retrying"})
        return fail("UPSTREAM_UNAVAILABLE" if isinstance(exc, WallosError) else "INVALID_ARGUMENT", str(exc))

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
        if confirm is not True:
            return fail("CONFIRMATION_REQUIRED", "confirm=true is required for permanent subscription deletion")
        original=next((s for s in get_all() if s["id"]==subscription_id),None)
        if original is None:
            return fail("NOT_FOUND", "Subscription not found")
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
            return fail("UPSTREAM_UNAVAILABLE", "Wallos delete reported success but readback still shows the subscription",
                        details=result)
        return result
    except SubscriptionChanged as exc:
        return fail("CONFLICT", str(exc), details={"deleted": False, "subscription_id": subscription_id})
    except (WallosError,ValueError,OverflowError,HTTPException) as exc:
        if isinstance(exc, HTTPException):
            code = http_error_code(exc.status_code)
        elif isinstance(exc, WallosError) or attempted:
            code = "UPSTREAM_UNAVAILABLE"
        else:
            code = "INVALID_ARGUMENT"
        details = None
        if attempted:
            # A timeout after the POST is indistinguishable from a failed send.
            # Never let the caller assume the subscription still exists.
            details = {"deleted": None, "verified": False, "outcome_unknown": True,
                       "subscription_id": subscription_id,
                       "warning": "Wallos delete request may have been sent; re-read subscriptions before retrying"}
        return fail(code, _error_detail(exc), details=details)
