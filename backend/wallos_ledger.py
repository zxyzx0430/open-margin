"""Restricted Wallos extension API: day-to-day transaction ledger, not subscriptions.

Authenticated by a separate server-side-only token. This token can list and
manually append/review ledger rows but cannot access normal admin endpoints.
"""
import hmac
import csv
import io
import os
import uuid
from datetime import datetime, timedelta
from typing import Annotated, Literal, get_args
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, Header, HTTPException, Query
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, Field
from config import LOCAL_TIMEZONE
from review_status import ReviewStatusValue

router = APIRouter(prefix="/api/v1/wallos-ledger")
LOCAL = ZoneInfo(LOCAL_TIMEZONE)
ACTUAL_LEDGER_ROW = (
    "review_status NOT IN ('excluded','refund','possible_duplicate','duplicate') "
    "AND (direction='INCOME' OR (category<>'TRANSFER' AND review_status<>'transfer'))"
)

CATEGORIES = {
    "FOOD": "餐饮", "TRANSPORT": "交通", "SHOPPING": "购物",
    "ENTERTAINMENT": "娱乐", "HOUSING": "住房", "UTILITIES": "水电通信",
    "HEALTH": "医疗", "EDUCATION": "学习", "SUBSCRIPTION": "会员订阅",
    "OTHER": "其他", "SALARY": "工资", "TRANSFER": "转账",
    "BONUS": "奖金", "INVESTMENT": "理财", "INSURANCE": "保险", "GIFT": "红包",
}
LedgerDirection = Literal["EXPENSE", "INCOME"]
LedgerCurrency = Literal["CNY", "USD", "HKD", "EUR", "JPY", "GBP"]
ManualTimestamp = Annotated[int, Field(gt=946684800000, lt=4102444800000)]
ManualAmount = Annotated[int, Field(gt=0, lt=100_000_000_000)]
MerchantName = Annotated[str, Field(max_length=140)]
CURRENCIES = set(get_args(LedgerCurrency))
DIRECTIONS = frozenset(get_args(LedgerDirection))

def require_wallos_token(x_wallos_ledger_token: str | None = Header(default=None)) -> None:
    expected=os.getenv("FINANCE_WALLOS_LEDGER_TOKEN","")
    if not expected or not x_wallos_ledger_token or not hmac.compare_digest(expected.encode(),x_wallos_ledger_token.encode()):
        raise HTTPException(status_code=401,detail="Not authorized")

@router.post("/pairing", dependencies=[Depends(require_wallos_token)])
def pairing_payload():
    """Owner-only Wallos bridge for displaying a locally generated pairing QR.

    This is the established v1 protocol used by the Windows installer. Its
    token is long-lived: hiding a QR does NOT revoke a copied credential.
    The browser may receive this only after an explicit authenticated click.
    """
    from fastapi.responses import JSONResponse
    from config import PUBLIC_BASE
    import app as core

    if not core.DEVICE_TOKEN or len(core.DEVICE_TOKEN) < 16:
        raise HTTPException(status_code=503, detail="Device pairing is not configured")
    with core.db_connection() as db:
        row = db.execute(
            "SELECT value FROM ledger_settings WHERE key='sync_v2_server_id'"
        ).fetchone()
        server_id = row["value"] if row else ""
    if not server_id:
        raise HTTPException(status_code=503, detail="Ledger identity is unavailable")
    sync_url = os.getenv("FINANCE_SYNC_PUBLIC_URL", "").strip().rstrip("/") or PUBLIC_BASE
    return JSONResponse(
        {"v": 1, "kind": "open-margin-pair", "url": sync_url,
         "token": core.DEVICE_TOKEN, "server_id": server_id},
        headers={"Cache-Control": "no-store, max-age=0", "Pragma": "no-cache",
                 "Referrer-Policy": "no-referrer", "X-Content-Type-Options": "nosniff"},
    )


class NewEntry(BaseModel):
    idempotency_key: str = Field(pattern=r"^[0-9a-fA-F-]{36}$",max_length=36)
    timestamp_ms: ManualTimestamp
    amount_cents: ManualAmount
    currency: str = Field(default="CNY")
    direction: str = Field(default="EXPENSE")
    category: str = Field(default="OTHER")
    merchant: MerchantName = ""

class ReviewEntry(BaseModel):
    status: ReviewStatusValue
    event_id: str | None = Field(default=None, max_length=130)

def check_new(t: NewEntry) -> None:
    if t.currency not in CURRENCIES or t.direction not in DIRECTIONS:
        raise HTTPException(status_code=422,detail="Invalid currency or direction")
    try:
        if str(uuid.UUID(t.idempotency_key)) != t.idempotency_key.lower():
            raise ValueError()
    except ValueError:
        raise HTTPException(status_code=422,detail="Invalid request ID")

def require_writable_category(db, raw: str) -> str:
    """Resolve a category for a ledger write against ledger_catalog.

    Custom categories (and their display names) are accepted exactly when the
    ledger already knows them; unknown names are rejected instead of silently
    creating a definition. Returns the stable key to store in the row.
    """
    from ledger_catalog import CatalogError, writable_category_key
    try:
        return writable_category_key(db, raw)
    except CatalogError as exc:
        raise HTTPException(status_code=422,detail=str(exc)) from exc

@router.get("/month", dependencies=[Depends(require_wallos_token)])
def month_view(
    month: str = Query(...,pattern=r"^\d{4}-(0[1-9]|1[0-2])$"),
    day: str | None = Query(default=None,pattern=r"^\d{4}-\d{2}-\d{2}$"),
    category: str | None = None,
    direction: str | None = None,
    q: str = Query(default="",max_length=80),
    offset: int = Query(default=0,ge=0,le=1000000),
):
    """Live read from the Android-ledger SQLite; no duplicate transaction store.

    Monthly, today's and trailing-seven-day summaries use identical exclusion
    rules. Day/category/search filters affect the list, NOT monthly totals.
    ``category`` accepts built-in keys/labels and live custom categories; a
    top-level selection also matches its children, while a child matches only
    itself. Every ``totals`` row keeps its stored-category group and carries
    ``parent_id`` (null at top level), so clients can roll up parent + children.
    """
    import app as core
    try:
        year, mon = map(int,month.split("-"))
        start = datetime(year,mon,1,tzinfo=LOCAL)
        end = datetime(year+1,1,1,tzinfo=LOCAL) if mon==12 else datetime(year,mon+1,1,tzinfo=LOCAL)
        if day:
            parsed = datetime.strptime(day,"%Y-%m-%d").replace(tzinfo=LOCAL)
            if not (start<=parsed<end):
                raise ValueError("Day outside selected month")
    except ValueError:
        raise HTTPException(status_code=422,detail="Invalid month/day")
    if direction and direction not in {"EXPENSE","INCOME"}:
        raise HTTPException(status_code=422,detail="Invalid direction")
    start_ms=int(start.timestamp()*1000)
    end_ms=int(end.timestamp()*1000)
    now=datetime.now(LOCAL)
    today=datetime(now.year,now.month,now.day,tzinfo=LOCAL)
    today_ms=int(today.timestamp()*1000)
    tomorrow_ms=int((today+timedelta(days=1)).timestamp()*1000)
    trailing_ms=int((today-timedelta(days=6)).timestamp()*1000)
    valid=ACTUAL_LEDGER_ROW
    with core.db_connection() as db:
        db.execute("BEGIN")  # Keep the rows, charts and totals on one WAL snapshot.
        category_keys: tuple[str, ...] = ()
        if category:
            # Same resolution as the write paths: built-in keys/labels and
            # every live custom category are accepted; unknown, tombstoned or
            # malformed names stay 422 instead of silently matching nothing.
            from ledger_catalog import (CatalogError, category_filter_keys,
                                        writable_category_key)
            try:
                category_keys = category_filter_keys(
                    db, writable_category_key(db, category))
            except CatalogError as exc:
                raise HTTPException(status_code=422,detail="Invalid category") from exc
        conditions=["timestamp_ms>=?","timestamp_ms<?"]
        params=[start_ms,end_ms]
        if day:
            parsed=datetime.strptime(day,"%Y-%m-%d").replace(tzinfo=LOCAL)
            conditions+=["timestamp_ms>=?","timestamp_ms<?"]
            params+=[int(parsed.timestamp()*1000),int((parsed+timedelta(days=1)).timestamp()*1000)]
        if category:
            placeholders=",".join("?" for _ in category_keys)
            conditions.append(f"category COLLATE NOCASE IN ({placeholders})")
            params.extend(category_keys)
        if direction:
            conditions.append("direction=?");params.append(direction)
        if q.strip():
            # Escape LIKE operators: user input is a literal substring, not a pattern.
            pattern=q.strip().replace("\\","\\\\").replace("%","\\%").replace("_","\\_")
            conditions.append("merchant LIKE ? ESCAPE '\\'")
            params.append("%"+pattern+"%")
        where=" AND ".join(conditions)
        db.create_function("local_day", 1, lambda ms: datetime.fromtimestamp(ms/1000,LOCAL).date().isoformat(),
                           deterministic=True)
        rows=db.execute(f"""SELECT id,event_id,timestamp_ms,amount_cents,currency,direction,source,category,
                merchant,review_status,event_time_needs_confirmation FROM transactions WHERE {where}
                ORDER BY timestamp_ms DESC,id DESC LIMIT 101 OFFSET ?""",(*params,offset)).fetchall()
        total=db.execute(f"""SELECT currency,direction,category,COUNT(*) AS count,
                SUM(amount_cents) AS total_cents
                FROM transactions WHERE timestamp_ms>=? AND timestamp_ms<? AND {valid}
                GROUP BY currency,direction,category""",(start_ms,end_ms)).fetchall()
        # Grouping stays per stored category: the server never folds a child
        # into its parent. parent_id lets a client roll up parent = parent row
        # + child rows without changing any group's numbers.
        parents={row["id"]:row["parent_id"] for row in db.execute(
            "SELECT id,parent_id FROM categories")}
        daily=db.execute(f"""SELECT local_day(timestamp_ms) AS day,
                currency,direction,SUM(amount_cents) AS total_cents, COUNT(*) AS count
                FROM transactions WHERE timestamp_ms>=? AND timestamp_ms<? AND {valid}
                GROUP BY day,currency,direction ORDER BY day ASC""",(start_ms,end_ms)).fetchall()
        # Reconciliation only: show excluded CNY spending separately.
        # The actual daily totals above already exclude these rows.
        daily_excluded=db.execute("""SELECT local_day(timestamp_ms) AS day,
                currency,direction,SUM(amount_cents) AS total_cents, COUNT(*) AS count
                FROM transactions WHERE timestamp_ms>=? AND timestamp_ms<?
                AND (review_status IN ('excluded','refund') OR (direction='EXPENSE' AND (review_status='transfer' OR category='TRANSFER')))
                GROUP BY day,currency,direction ORDER BY day ASC""",
                (start_ms,end_ms)).fetchall()
        def period_total(a,b):
            return [dict(r) for r in db.execute(f"""SELECT currency,direction,
                SUM(amount_cents) AS total_cents,COUNT(*) AS count
                FROM transactions WHERE timestamp_ms>=? AND timestamp_ms<? AND {valid}
                GROUP BY currency,direction""",(a,b)).fetchall()]
        today_totals=period_total(today_ms,tomorrow_ms)
        last7_totals=period_total(trailing_ms,tomorrow_ms)
        previous_end=start
        previous_start=datetime(year-1,12,1,tzinfo=LOCAL) if mon==1 else datetime(year,mon-1,1,tzinfo=LOCAL)
        previous_month_totals=period_total(int(previous_start.timestamp()*1000),int(previous_end.timestamp()*1000))
        # A month in progress should compare against the SAME number of days
        # in the previous month; historical months compare complete months.
        same_period_end=previous_end
        if month==now.strftime("%Y-%m"):
            same_period_end=min(previous_end,previous_start+timedelta(days=now.day))
        previous_same_period_totals=period_total(int(previous_start.timestamp()*1000),
                                                 int(same_period_end.timestamp()*1000))
        monthly_count=db.execute("SELECT COUNT(*) FROM transactions WHERE timestamp_ms>=? AND timestamp_ms<?",(start_ms,end_ms)).fetchone()[0]
        pending_duplicate_count=db.execute("""SELECT COUNT(*) FROM transactions
            WHERE timestamp_ms>=? AND timestamp_ms<? AND review_status='possible_duplicate'""",(start_ms,end_ms)).fetchone()[0]
        last_synced=db.execute("SELECT MAX(created_at) FROM transactions").fetchone()[0]
        budget=db.execute("SELECT amount_cents FROM expense_budgets WHERE month=?",(month,)).fetchone()
    has_more=len(rows)>100
    return {
        "month":month,
        "items":[{**dict(r),
                   "event_time_needs_confirmation":bool(r["event_time_needs_confirmation"])}
                  for r in rows[:100]],
        "totals":[{**dict(r),"parent_id":parents.get(r["category"])} for r in total],
        "today_totals":today_totals,
        "last7_totals":last7_totals,
        "previous_month_totals":previous_month_totals,
        "previous_same_period_totals":previous_same_period_totals,
        "daily_totals":[dict(r) for r in daily],
        "daily_excluded_totals":[dict(r) for r in daily_excluded],
        "count_in_page":min(len(rows),100),
        "month_count":monthly_count,
        "pending_duplicate_count":pending_duplicate_count,
        "budget_cny_cents":budget[0] if budget else None,
        "offset":offset,"next_offset":offset+100 if has_more else None,
        "filters":{"day":day,"category":category,"direction":direction,"q":q},
        "last_synced_at_utc":last_synced,
        "category_labels":CATEGORIES,
        "note":"Actual, recorded expenses only. 7-day window includes today. No FX assumptions.",
    }


@router.get("/export", dependencies=[Depends(require_wallos_token)])
def export_month_csv(month: str = Query(...,pattern=r"^\d{4}-(0[1-9]|1[0-2])$")):
    """Read-only CSV export of all recorded transactions in one local month.

    Export also contains excluded records with explicit review status, so the
    user can reconcile against payment-provider statements.
    """
    import app as core
    try:
        year,mon=map(int,month.split("-"))
        start=datetime(year,mon,1,tzinfo=LOCAL)
        end=datetime(year+1,1,1,tzinfo=LOCAL) if mon==12 else datetime(year,mon+1,1,tzinfo=LOCAL)
    except ValueError:
        raise HTTPException(422,"Invalid month")
    def safe(value):
        text=str(value if value is not None else "")
        # Prevent formulas from running if the user opens the exported CSV.
        if text.lstrip()[:1] in ("=","+","-","@"):
            text="'"+text
        return text
    def stream():
        yield "\ufeff"
        names=["北京时间" if LOCAL_TIMEZONE == "Asia/Shanghai" else f"时间 ({LOCAL_TIMEZONE})",
               "金额","币种","收支","商户","分类","来源","审核状态"]
        buf=io.StringIO()
        writer=csv.writer(buf)
        writer.writerow(names);yield buf.getvalue();buf.seek(0);buf.truncate(0)
        with core.db_connection() as db:
            rows=db.execute("""SELECT timestamp_ms,amount_cents,currency,direction,
                 merchant,category,source,review_status
                 FROM transactions WHERE timestamp_ms>=? AND timestamp_ms<?
                 ORDER BY timestamp_ms DESC,id DESC""",
                 (int(start.timestamp()*1000),int(end.timestamp()*1000)))
            for row in rows:
                stamp=datetime.fromtimestamp(row["timestamp_ms"]/1000,LOCAL).strftime("%Y-%m-%d %H:%M:%S")
                writer.writerow([stamp,f"{row['amount_cents']/100:.2f}",row["currency"],row["direction"],
                      safe(row["merchant"]),safe(row["category"]),safe(row["source"]),safe(row["review_status"])])
                yield buf.getvalue()
                buf.seek(0);buf.truncate(0)
    return StreamingResponse(stream(),media_type="text/csv; charset=utf-8",
         headers={"Content-Disposition":f'attachment; filename="finance-{month}.csv"',"Cache-Control":"no-store"})


class BudgetUpdate(BaseModel):
    amount_cents: int = Field(ge=0,le=100_000_000_000)

@router.put("/budget/{month}", dependencies=[Depends(require_wallos_token)])
def set_monthly_budget(month: str, t:BudgetUpdate):
    """Personal daily-expense CNY budget, kept separate from Wallos subscription budgets."""
    import app as core
    try:
        year,mon=map(int,month.split("-"))
        if not (2000<=year<=2099 and 1<=mon<=12 and month==f"{year:04d}-{mon:02d}"):
            raise ValueError()
    except ValueError:
        raise HTTPException(422,"Invalid month")
    with core.db_connection() as db:
        if t.amount_cents==0:
            db.execute("DELETE FROM expense_budgets WHERE month=?",(month,))
        else:
            db.execute("""INSERT INTO expense_budgets(month,amount_cents) VALUES(?,?)
                      ON CONFLICT(month) DO UPDATE SET amount_cents=excluded.amount_cents""",
                      (month,t.amount_cents))
    return {"ok":True,"month":month,"budget_cny_cents":t.amount_cents or None}


def add_manual_in(db, t: NewEntry, event_id: str | None = None) -> dict:
    """Insert one manual entry on an existing connection.

    Shared by the single-entry HTTP route and the MCP batch writer so both
    apply the same validation and sync-v2 deletion handling. The caller owns
    the transaction boundary.
    """
    check_new(t)
    event_id = event_id or "wallos:manual:"+t.idempotency_key.lower()
    from sync_v2 import latest
    previous = latest(db,event_id)
    if previous is not None and previous["action"] == "delete":
        raise HTTPException(409, "This request refers to a deleted record")
    existing = db.execute(
        "SELECT id,category FROM transactions WHERE event_id=?",(event_id,)).fetchone()
    if existing is not None:
        # A replay wins over current-state validation: the stored response is
        # the contract even if the category was renamed or deleted since the
        # first call. The response reports the category the row stores now.
        return {"ok":True,"created":False,"id":existing["id"],
                "category":existing["category"]}
    category = require_writable_category(db, t.category)
    cur=db.execute("""INSERT OR IGNORE INTO transactions
        (event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant,review_status)
        VALUES (?,?,?,?,?,'MANUAL',?,?, 'unverified')""",
        (event_id,t.timestamp_ms,t.amount_cents,t.currency,t.direction,category,t.merchant))
    row=db.execute("SELECT id FROM transactions WHERE event_id=?",(event_id,)).fetchone()
    return {"ok":True,"created":cur.rowcount==1,"id":row["id"],"category":category}

@router.post("/manual", dependencies=[Depends(require_wallos_token)])
def add_manual(t: NewEntry):
    import app as core
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        return add_manual_in(db, t)

@router.patch("/review/{entry_id}", dependencies=[Depends(require_wallos_token)])
def review(entry_id:int,t:ReviewEntry):
    import app as core
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        if t.event_id is not None:
            row = db.execute("SELECT event_id FROM transactions WHERE id=?", (entry_id,)).fetchone()
            if not row or row["event_id"] != t.event_id:
                raise HTTPException(409,"Transaction changed. Refresh the ledger.")
        if t.status=="refund" and not db.execute(
            "SELECT 1 FROM refund_links WHERE refund_tx_id=?",(entry_id,)).fetchone():
            raise HTTPException(status_code=422,detail="Link refund to a purchase first")
        if t.status!="refund" and db.execute(
            "SELECT 1 FROM refund_links WHERE refund_tx_id=?",(entry_id,)).fetchone():
            raise HTTPException(status_code=409,detail="Unlink refund first")
        if t.status in ("excluded","transfer","refund"):
            if db.execute("SELECT 1 FROM refund_links WHERE original_tx_id=?",(entry_id,)).fetchone():
                raise HTTPException(status_code=409,detail="Unlink related refunds first")
            db.execute("DELETE FROM tx_subscription_links WHERE tx_id=?",(entry_id,))
        cur=db.execute("UPDATE transactions SET review_status=? WHERE id=?",(t.status,entry_id))
        if cur.rowcount!=1:raise HTTPException(status_code=404,detail="Transaction not found")
    return {"ok":True}
