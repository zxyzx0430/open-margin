"""Wallos <-> actual-payment integration. No synthesized payment transactions.

Wallos remains source of subscription schedules. Finance SQLite owns transaction
edits, merchant rules, per-cycle links, refunds and audit history.
"""
from __future__ import annotations
import calendar
import sqlite3
from collections import defaultdict
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field

from wallos_ledger import require_wallos_token, require_writable_category, CATEGORIES, ACTUAL_LEDGER_ROW as VALID
from wallos_api import get_all, WallosError
from config import LOCAL_TIMEZONE

router=APIRouter(prefix="/api/v1/wallos-ledger",dependencies=[Depends(require_wallos_token)])
TZ=ZoneInfo(LOCAL_TIMEZONE)

def schema(db: sqlite3.Connection):
    db.execute("""CREATE TABLE IF NOT EXISTS tx_subscription_links(
        tx_id INTEGER PRIMARY KEY REFERENCES transactions(id) ON DELETE CASCADE,
        sub_id INTEGER NOT NULL, cycle_key TEXT NOT NULL,
        linked_by TEXT NOT NULL DEFAULT 'user',
        created_at TEXT DEFAULT CURRENT_TIMESTAMP)""")
    db.execute("CREATE UNIQUE INDEX IF NOT EXISTS link_per_cycle ON tx_subscription_links(sub_id,cycle_key)")
    db.execute("""CREATE TABLE IF NOT EXISTS merchant_rules (
        id INTEGER PRIMARY KEY, needle TEXT NOT NULL COLLATE NOCASE UNIQUE,
        category TEXT NOT NULL, sub_id INTEGER,
        created_at TEXT DEFAULT CURRENT_TIMESTAMP)""")
    db.execute("""CREATE TABLE IF NOT EXISTS refund_links(
        refund_tx_id INTEGER PRIMARY KEY REFERENCES transactions(id),
        original_tx_id INTEGER NOT NULL REFERENCES transactions(id),
        amount_cents INTEGER NOT NULL CHECK(amount_cents>0))""")
    db.execute("""CREATE TABLE IF NOT EXISTS transaction_edits(
        id INTEGER PRIMARY KEY,tx_id INTEGER NOT NULL, field TEXT NOT NULL,
        old_value TEXT, new_value TEXT,
        created_at TEXT DEFAULT CURRENT_TIMESTAMP)""")

def resolve_category(db, merchant:str, category:str):
    """User-approved rules override automatic classification only for OTHER."""
    if category!="OTHER" or not merchant:return category
    for r in db.execute("SELECT needle,category FROM merchant_rules ORDER BY LENGTH(needle) DESC"):
        if r["needle"].casefold() in merchant.casefold():
            return r["category"]
    return category

def dt(ms:int):
    return datetime.fromtimestamp(ms/1000,TZ)

def boundaries(month:str):
    try:
        y,m=map(int,month.split("-"))
        if not (2000<=y<=2099 and 1<=m<=12 and month==f"{y:04d}-{m:02d}"): raise ValueError()
    except ValueError: raise HTTPException(422,"Invalid month")
    a=datetime(y,m,1,tzinfo=TZ)
    b=datetime(y+1,1,1,tzinfo=TZ) if m==12 else datetime(y,m+1,1,tzinfo=TZ)
    return int(a.timestamp()*1000),int(b.timestamp()*1000)

def month_shift(d:datetime, months:int)->datetime:
    index=d.year*12+d.month-1+months
    y,m=divmod(index,12);m+=1
    return d.replace(year=y,month=m,day=min(d.day,calendar.monthrange(y,m)[1]))

class Rule(BaseModel):
    needle:str=Field(min_length=3,max_length=90)
    category:str
    subscription_id:int|None=None

GENERIC_MERCHANT_NAMES=frozenset(("微信支付","支付宝","付款成功","unknown","paid"))

def _clean_rule_fields(needle:str,category:str) -> str:
    """Shared validation for adding and updating a merchant rule."""
    if not isinstance(needle,str) or not isinstance(category,str):
        raise HTTPException(422,"Merchant rule fields must be text")
    if category not in CATEGORIES:raise HTTPException(422,"Unknown category")
    cleaned=needle.strip()
    if len(cleaned)<3 or cleaned.casefold() in GENERIC_MERCHANT_NAMES:
        raise HTTPException(422,"Merchant name too generic")
    if len(cleaned)>90:raise HTTPException(422,"Merchant name is limited to 90 characters")
    return cleaned

def list_rules(db):
    schema(db)
    return {"items":[dict(x) for x in db.execute("SELECT * FROM merchant_rules ORDER BY id DESC")]}

def update_rule(db, rule_id:int, needle:str|None=None, category:str|None=None):
    """Update one rule in place; omitted fields keep their current value."""
    schema(db)
    if not isinstance(rule_id,int) or rule_id<1:raise HTTPException(422,"Invalid rule ID")
    row=db.execute("SELECT * FROM merchant_rules WHERE id=?",(rule_id,)).fetchone()
    if row is None:raise HTTPException(404,"Rule not found")
    changes={}
    if needle is not None:changes["needle"]=needle
    if category is not None:changes["category"]=category
    if not changes:raise HTTPException(422,"No changes supplied")
    new_needle=_clean_rule_fields(changes.get("needle",row["needle"]),
                                  changes.get("category",row["category"]))
    new_category=changes.get("category",row["category"])
    try:
        db.execute("UPDATE merchant_rules SET needle=?,category=? WHERE id=?",
                   (new_needle,new_category,rule_id))
    except sqlite3.IntegrityError as exc:
        raise HTTPException(409,"A rule for this merchant already exists") from exc
    return {"updated":True,
            "rule":dict(db.execute("SELECT * FROM merchant_rules WHERE id=?",(rule_id,)).fetchone())}

def remove_rule(db, rule_id:int):
    schema(db)
    if not isinstance(rule_id,int) or rule_id<1:raise HTTPException(422,"Invalid rule ID")
    row=db.execute("SELECT * FROM merchant_rules WHERE id=?",(rule_id,)).fetchone()
    if row is None:raise HTTPException(404,"Rule not found")
    db.execute("DELETE FROM merchant_rules WHERE id=?",(rule_id,))
    return {"deleted":True,"rule":dict(row)}

@router.get("/integration/rules")
def rules():
    import app as core
    with core.db_connection() as db:
        return list_rules(db)

@router.post("/integration/rules")
def rule_add(t:Rule):
    import app as core
    needle=_clean_rule_fields(t.needle,t.category)
    if t.subscription_id is not None:
        try:
            if not any(s["id"]==t.subscription_id for s in get_all()):
                raise HTTPException(404,"Subscription not found")
        except WallosError:raise HTTPException(503,"Wallos unavailable")
    with core.db_connection() as db:
        schema(db)
        db.execute("""INSERT INTO merchant_rules(needle,category,sub_id) VALUES (?,?,?)
              ON CONFLICT(needle) DO UPDATE SET category=excluded.category,sub_id=excluded.sub_id""",
              (needle,t.category,t.subscription_id))
    return {"ok":True}

@router.delete("/integration/rules/{rule_id}")
def rule_remove(rule_id:int):
    import app as core
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        remove_rule(db,rule_id)
    return {"ok":True}

class Edit(BaseModel):
    timestamp_ms:int|None=Field(default=None,gt=946684800000,lt=4102444800000)
    amount_cents:int|None=Field(default=None,gt=0,le=100_000_000_000)
    merchant:str|None=Field(default=None,max_length=140)
    category:str|None=None
    event_id:str|None=Field(default=None,max_length=130)

def prepare_edit(db, tx_id:int, t:Edit) -> dict:
    """Validate one edit and return the state needed to apply it.

    Read-only: the caller owns the transaction boundary. Shared by the HTTP
    editor and the MCP batch writer so both enforce identical rules.
    """
    changes=t.model_dump(exclude_unset=True,exclude={"event_id"})
    if not changes:raise HTTPException(422,"No edits supplied")
    if any(v is None for v in changes.values()):raise HTTPException(422,"Null values not permitted")
    if "category" in changes:
        changes["category"]=require_writable_category(db,changes["category"])
    row=db.execute("SELECT * FROM transactions WHERE id=?",(tx_id,)).fetchone()
    if t.event_id is not None and (not row or row["event_id"] != t.event_id):
        raise HTTPException(409,"Transaction changed. Refresh the ledger.")
    if not row:raise HTTPException(404,"Transaction not found")
    if "amount_cents" in changes:
        linked=db.execute("SELECT COALESCE(SUM(amount_cents),0) FROM refund_links WHERE original_tx_id=?",
                          (tx_id,)).fetchone()[0]
        if linked>changes["amount_cents"]:
            raise HTTPException(409,"Corrected amount below existing linked refunds")
        income_refund=db.execute("SELECT amount_cents FROM refund_links WHERE refund_tx_id=?",
                                (tx_id,)).fetchone()
        if income_refund and income_refund[0]!=changes["amount_cents"]:
            raise HTTPException(409,"Unlink refund before editing its income amount")
    if changes.get("category") == "TRANSFER" and db.execute(
        "SELECT 1 FROM refund_links WHERE original_tx_id=? OR refund_tx_id=?", (tx_id,tx_id)
    ).fetchone():
        raise HTTPException(409,"Unlink refunds before reclassifying as a transfer")
    if ("timestamp_ms" in changes and changes["timestamp_ms"]!=row["timestamp_ms"]
            and row["event_time_needs_confirmation"]):
        # This endpoint accepts timestamp only from the existing explicit
        # transaction editor; a real changed value is an actual-time correction.
        changes["event_time_needs_confirmation"]=0
    changed={key:new for key,new in changes.items() if row[key]!=new}
    return {"changes":changes,"row":row,"changed":changed}

def apply_edit(db, tx_id:int, prepared:dict) -> None:
    """Persist one edit produced by prepare_edit on the same connection."""
    changed=prepared["changed"]
    if not changed:return
    row=prepared["row"]
    assignments=",".join(f"{key}=?" for key in changed)
    db.execute(f"UPDATE transactions SET {assignments} WHERE id=?",
               (*changed.values(),tx_id))
    for key,new in changed.items():
        db.execute("INSERT INTO transaction_edits(tx_id,field,old_value,new_value) VALUES (?,?,?,?)",
                   (tx_id,key,str(row[key]),str(new)))

def edit_transaction_in(db, tx_id:int, t:Edit) -> dict:
    """Validate and apply one edit on an existing connection."""
    prepared=prepare_edit(db, tx_id, t)
    apply_edit(db, tx_id, prepared)
    return {"ok":True,"changed_fields":list(prepared["changes"])}

@router.patch("/integration/transaction/{tx_id}")
def edit_transaction(tx_id:int, t:Edit):
    import app as core
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        return edit_transaction_in(db, tx_id, t)

class Refund(BaseModel):
    original_tx_id:int=Field(gt=0)
    refund_tx_id:int=Field(gt=0)
    amount_cents:int=Field(gt=0)

@router.post("/integration/refund")
def refund(t:Refund):
    import app as core
    if t.original_tx_id==t.refund_tx_id:raise HTTPException(422,"Cannot refund itself")
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        original=db.execute("SELECT * FROM transactions WHERE id=?",(t.original_tx_id,)).fetchone()
        received=db.execute("SELECT * FROM transactions WHERE id=?",(t.refund_tx_id,)).fetchone()
        if not original or not received:raise HTTPException(404,"Transaction not found")
        if original["direction"]!="EXPENSE" or received["direction"]!="INCOME":
            raise HTTPException(422,"Refund must link income to expense")
        if original["currency"]!=received["currency"]:raise HTTPException(422,"Currency mismatch")
        if (original["category"]=="TRANSFER" or received["category"]=="TRANSFER"
                or original["review_status"] in ("excluded","transfer","refund")
                or received["review_status"] in ("excluded","transfer")):
            raise HTTPException(422,"Excluded or transferred records cannot be linked as a refund")
        # Each observed refund event has one linked purchase in the current
        # schema. A partial allocation silently drops the unmatched income.
        if t.amount_cents!=received["amount_cents"]:
            raise HTTPException(422,"Refund allocation must equal the full income event")
        used=db.execute("SELECT COALESCE(SUM(amount_cents),0) FROM refund_links WHERE original_tx_id=?",
                        (t.original_tx_id,)).fetchone()[0]
        if used+t.amount_cents>original["amount_cents"]:raise HTTPException(422,"Refund exceeds original expense")
        try:db.execute("INSERT INTO refund_links VALUES(?,?,?)",
                       (t.refund_tx_id,t.original_tx_id,t.amount_cents))
        except sqlite3.IntegrityError:raise HTTPException(409,"Refund already linked")
        db.execute("UPDATE transactions SET review_status='refund' WHERE id=?",(t.refund_tx_id,))
    return {"ok":True,"net_spend_reduced_by_cents":t.amount_cents}

@router.delete("/integration/refund/{refund_tx_id}")
def unlink_refund(refund_tx_id:int):
    import app as core
    with core.db_connection() as db:
        schema(db)
        n=db.execute("DELETE FROM refund_links WHERE refund_tx_id=?",(refund_tx_id,)).rowcount
        if n:
            db.execute("UPDATE transactions SET review_status='unverified' WHERE id=? AND review_status='refund'",
                       (refund_tx_id,))
    if not n:raise HTTPException(404,"Refund link not found")
    return {"ok":True}

class TransactionIdentity(BaseModel):
    event_id: str = Field(min_length=1,max_length=130)


@router.post("/integration/duplicate/{tx_id}")
def mark_duplicate(tx_id:int, identity: TransactionIdentity | None = None):
    import app as core
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        row=db.execute("SELECT id,event_id FROM transactions WHERE id=?",(tx_id,)).fetchone()
        if identity is not None and (not row or row["event_id"] != identity.event_id):
            raise HTTPException(409,"Transaction changed. Refresh the ledger.")
        if not row:raise HTTPException(404,"Transaction not found")
        if db.execute("SELECT 1 FROM refund_links WHERE original_tx_id=? OR refund_tx_id=?",
                      (tx_id,tx_id)).fetchone():
            raise HTTPException(409,"Unlink refund before excluding this transaction")
        db.execute("UPDATE transactions SET review_status='excluded' WHERE id=?",(tx_id,))
        db.execute("DELETE FROM tx_subscription_links WHERE tx_id=?",(tx_id,))
    return {"ok":True,"excluded":True}

# Used by the historical-spending MCP tool.
def trends(months: int = 12):
    import app as core
    now=datetime.now(TZ)
    start=month_shift(now.replace(day=1,hour=0,minute=0,second=0,microsecond=0),-(months-1))
    with core.db_connection() as db:
        schema(db)
        rows=db.execute(f"""SELECT timestamp_ms,amount_cents,currency,direction,category
             FROM transactions WHERE timestamp_ms>=? AND timestamp_ms<? AND {VALID}""",
             (int(start.timestamp()*1000),int((now+timedelta(days=1)).timestamp()*1000))).fetchall()
        refunds=db.execute("""SELECT t.timestamp_ms, o.currency, r.amount_cents
            FROM refund_links r JOIN transactions o ON o.id=r.original_tx_id
            JOIN transactions t ON t.id=r.refund_tx_id
            WHERE t.timestamp_ms>=? AND t.timestamp_ms<?
            AND o.review_status NOT IN ('excluded','transfer','refund') AND o.category<>'TRANSFER'""",
            (int(start.timestamp()*1000),int((now+timedelta(days=1)).timestamp()*1000))).fetchall()
    totals=defaultdict(int)
    for r in rows:totals[(dt(r["timestamp_ms"]).strftime("%Y-%m"),r["currency"],r["direction"])]+=r["amount_cents"]
    for r in refunds:totals[(dt(r["timestamp_ms"]).strftime("%Y-%m"),r["currency"],"REFUND")]+=r["amount_cents"]
    return {"months":months,"series":[{"month":m,"currency":c,"direction":d,"amount_cents":v}
             for (m,c,d),v in sorted(totals.items())],
            "note":"Refunds are separate deductions and are attributed to the month the money was received (cash-flow basis)."}
