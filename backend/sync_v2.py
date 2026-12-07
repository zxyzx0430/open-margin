"""Bidirectional transaction sync: append-only revisions, tombstones, optimistic conflicts.

The DB journal is managed by triggers so Wallos/PHP, imports and administrative
edits all publish changes, not only transactions written through this router.
Never sync SMS bodies, local notes or bank credentials.
"""
from __future__ import annotations

import hashlib
import json
import sqlite3
import time
import uuid
from contextlib import closing, contextmanager
from datetime import datetime
from threading import Lock
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel, Field, field_validator

from ledger_catalog import (
    CatalogError,
    enrich_records,
    ensure_category,
    resolve_ledger_category,
    set_transaction_tags,
    tag_identity,
)
from review_status import ReviewStatusValue

DEFAULT_FX_RATES: dict[str, float] = {
    "CNY": 1.0,
    "USD": 7.25,
    "HKD": 0.93,
    "EUR": 7.85,
    "JPY": 0.048,
    "GBP": 9.15,
}

router = APIRouter(prefix="/api/v2/sync")
_subscription_lock = Lock()


@contextmanager
def subscription_write_guard():
    import app as core
    gate = core.DB.with_suffix(".subscription-operations.sqlite3")
    gate.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    gate.touch(mode=0o600, exist_ok=True)
    with closing(sqlite3.connect(gate, timeout=20)) as connection:
        try:
            connection.execute("BEGIN IMMEDIATE")
        except sqlite3.OperationalError as exc:
            if exc.sqlite_errorcode not in (sqlite3.SQLITE_BUSY, sqlite3.SQLITE_LOCKED):
                raise
            raise HTTPException(503, "Subscription writer is busy; retry shortly") from exc
        yield


RECORD_JSON = """json_object(
 'event_id',NEW.event_id,'timestamp_ms',NEW.timestamp_ms,
 'amount_cents',NEW.amount_cents,'currency',NEW.currency,
 'direction',NEW.direction,'source',NEW.source,
 'category',NEW.category,'merchant',NEW.merchant,
 'review_status',NEW.review_status,
 'event_time_needs_confirmation',json(CASE WHEN NEW.event_time_needs_confirmation=1
   THEN 'true' ELSE 'false' END))"""


def schema(db: sqlite3.Connection) -> None:
    db.execute("""CREATE TABLE IF NOT EXISTS sync_journal(
      revision INTEGER PRIMARY KEY AUTOINCREMENT,
      event_id TEXT NOT NULL,
      action TEXT NOT NULL CHECK(action IN ('upsert','delete')),
      payload TEXT,
      changed_at_ms INTEGER NOT NULL
    )""")
    db.execute("CREATE INDEX IF NOT EXISTS sync_event_latest ON sync_journal(event_id,revision DESC)")
    db.execute("""CREATE TABLE IF NOT EXISTS sync_mutations(
      mutation_id TEXT PRIMARY KEY,
      event_id TEXT NOT NULL,
      revision INTEGER NOT NULL,
      request_hash TEXT
    )""")
    if not any(col[1]=="request_hash" for col in db.execute("PRAGMA table_info(sync_mutations)")):
        db.execute("ALTER TABLE sync_mutations ADD COLUMN request_hash TEXT")
    # Stable ledger identity. URLs can remain the same even after a local
    # reinstall or replacing Docker volumes; a persisted UUID prevents a
    # device's old download cursor from silently targeting a different DB.
    if db.execute("SELECT 1 FROM ledger_settings WHERE key='sync_v2_server_id'").fetchone() is None:
        db.execute("INSERT OR IGNORE INTO ledger_settings(key,value) VALUES('sync_v2_server_id',?)",
                   (uuid.uuid4().hex,))
    if db.execute("DELETE FROM ledger_settings WHERE key='restore_requires_new_sync_id'").rowcount:
        from oauth_support import rotate_owner_generation
        rotate_owner_generation()
        db.execute("UPDATE ledger_settings SET value=? WHERE key='sync_v2_server_id'", (uuid.uuid4().hex,))
    # Seed pre-existing transactions exactly once. This migration is safe for
    # online SQLite backups and does not change pre-existing ledger rows.
    if db.execute("SELECT 1 FROM ledger_settings WHERE key='sync_v2_seeded'").fetchone() is None:
        for row in db.execute("SELECT * FROM transactions ORDER BY id").fetchall():
            payload={key:row[key] for key in ("event_id","timestamp_ms","amount_cents","currency",
                                              "direction","source","category","merchant","review_status")}
            payload["event_time_needs_confirmation"] = bool(row["event_time_needs_confirmation"])
            db.execute("""INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
              VALUES(?,'upsert',?,?)""", (row["event_id"], json.dumps(payload,ensure_ascii=False),0))
        db.execute("INSERT INTO ledger_settings(key,value) VALUES('sync_v2_seeded','1')")

    _ensure_journal_triggers(db)

    db.execute("""CREATE TABLE IF NOT EXISTS subscription_sync_meta(
      sync_uuid TEXT PRIMARY KEY,
      wallos_id INTEGER UNIQUE,
      payment_channel TEXT NOT NULL DEFAULT '',
      pending_cancel INTEGER NOT NULL DEFAULT 0,
      note TEXT NOT NULL DEFAULT '',
      updated_at_ms INTEGER NOT NULL,
      deleted_at_ms INTEGER,
      last_wallos_hash TEXT NOT NULL DEFAULT ''
    )""")
    if not any(col[1] == "payment_channel" for col in db.execute("PRAGMA table_info(subscription_sync_meta)")):
        db.execute("ALTER TABLE subscription_sync_meta ADD COLUMN payment_channel TEXT NOT NULL DEFAULT ''")
    columns = {col[1] for col in db.execute("PRAGMA table_info(subscription_sync_meta)")}
    if "revision" not in columns:
        db.execute("ALTER TABLE subscription_sync_meta ADD COLUMN revision INTEGER NOT NULL DEFAULT 1")
    if "request_hash" not in columns:
        db.execute("ALTER TABLE subscription_sync_meta ADD COLUMN request_hash TEXT")


def _journal_triggers_need_upgrade(db: sqlite3.Connection) -> bool:
    triggers = {
        row[0]: row[1]
        for row in db.execute("""SELECT name,sql FROM sqlite_master
          WHERE type='trigger' AND name IN
            ('sync_journal_insert','sync_journal_update','sync_journal_delete')""")
    }
    insert_sql = triggers.get("sync_journal_insert") or ""
    update_sql = triggers.get("sync_journal_update") or ""
    # Standalone callers may reach this function before ledger_catalog added
    # tag_revision (tests and older extension code). In that case the trigger
    # cannot reference the column yet; the next schema pass upgrades it.
    has_tag_revision = any(
        column[1] == "tag_revision"
        for column in db.execute("PRAGMA table_info(transactions)")
    )
    return (
        "event_time_needs_confirmation" not in insert_sql
        or "event_time_needs_confirmation" not in update_sql
        or (has_tag_revision and "tag_revision" not in update_sql)
        or triggers.get("sync_journal_delete") is None
    )


def _ensure_journal_triggers(db: sqlite3.Connection) -> None:
    # The trigger bodies only need changing once for databases created before
    # the event-time flag was added. Avoid any trigger DDL on normal requests.
    if not _journal_triggers_need_upgrade(db):
        return

    # Do not commit a transaction owned by the caller. For an idle connection,
    # reserve SQLite's writer lock before rechecking and changing the triggers.
    owns_transaction = not db.in_transaction
    savepoint = f"sync_journal_trigger_upgrade_{uuid.uuid4().hex}"
    if owns_transaction:
        db.execute("BEGIN IMMEDIATE")
    else:
        db.execute(f"SAVEPOINT {savepoint}")

    try:
        if not owns_transaction:
            # A caller can have an explicit deferred transaction that has not
            # reserved the writer lock. This no-op update reserves it before
            # trigger DDL while leaving the caller's transaction open.
            db.execute("UPDATE ledger_settings SET value=value WHERE key='sync_v2_server_id'")

        # Another connection may have completed this one-time migration while
        # this connection waited for the writer lock.
        if _journal_triggers_need_upgrade(db):
            has_tag_revision = any(
                column[1] == "tag_revision"
                for column in db.execute("PRAGMA table_info(transactions)")
            )
            update_columns = (
                "timestamp_ms,amount_cents,currency,direction,source,\n"
                "                category,merchant,review_status,"
                "event_time_needs_confirmation"
            )
            tag_when = ""
            if has_tag_revision:
                update_columns += ",tag_revision"
                tag_when = "\n                OR OLD.tag_revision<>NEW.tag_revision"
            db.execute("DROP TRIGGER IF EXISTS sync_journal_insert")
            db.execute("DROP TRIGGER IF EXISTS sync_journal_update")
            db.execute(f"""CREATE TRIGGER sync_journal_insert
              AFTER INSERT ON transactions BEGIN
               INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
               VALUES(NEW.event_id,'upsert',{RECORD_JSON},(CAST(strftime('%s','now') AS INTEGER)*1000 + CAST(substr(strftime('%f','now'),4,3) AS INTEGER)));
              END""")
            db.execute(f"""CREATE TRIGGER sync_journal_update
              AFTER UPDATE OF {update_columns} ON transactions
              WHEN OLD.timestamp_ms<>NEW.timestamp_ms
                OR OLD.amount_cents<>NEW.amount_cents OR OLD.currency<>NEW.currency
                OR OLD.direction<>NEW.direction OR OLD.source<>NEW.source
                OR OLD.category<>NEW.category OR OLD.merchant<>NEW.merchant
                OR OLD.review_status<>NEW.review_status
                OR OLD.event_time_needs_confirmation<>NEW.event_time_needs_confirmation{tag_when}
              BEGIN
               INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
               VALUES(NEW.event_id,'upsert',{RECORD_JSON},(CAST(strftime('%s','now') AS INTEGER)*1000 + CAST(substr(strftime('%f','now'),4,3) AS INTEGER)));
              END""")
            db.execute("""CREATE TRIGGER IF NOT EXISTS sync_journal_delete
              AFTER DELETE ON transactions BEGIN
               INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
               VALUES(OLD.event_id,'delete',NULL,(CAST(strftime('%s','now') AS INTEGER)*1000 + CAST(substr(strftime('%f','now'),4,3) AS INTEGER)));
              END""")

        if owns_transaction:
            db.commit()
        else:
            db.execute(f"RELEASE SAVEPOINT {savepoint}")
    except BaseException:
        if owns_transaction:
            db.rollback()
        else:
            db.execute(f"ROLLBACK TO SAVEPOINT {savepoint}")
            db.execute(f"RELEASE SAVEPOINT {savepoint}")
        raise


def latest(db: sqlite3.Connection, event_id: str):
    return db.execute("""SELECT revision,action,payload,changed_at_ms FROM sync_journal
      WHERE event_id=? ORDER BY revision DESC LIMIT 1""", (event_id,)).fetchone()


def current_change(row, db=None):
    record = record_from_payload(row["payload"])
    if db is not None and record is not None:
        enrich_records(db, [record])
    return {
        "revision": row["revision"], "action": row["action"],
        "record": record,
        "changed_at_ms": row["changed_at_ms"]
    }


def record_from_payload(payload):
    if not payload:
        return None
    record=json.loads(payload)
    # Historical journal entries predate the flag and represent the false default.
    record["event_time_needs_confirmation"] = bool(
        record.get("event_time_needs_confirmation",False))
    # Fields added in 1.49.4 are optional for old clients and old journals.
    # changes()/current_change() replace them with the current catalog state.
    record.setdefault("tags", [])
    record.setdefault("category_parent_id", None)
    return record


class RecordTagRef(BaseModel):
    """Optional keyed tag entry from a newer client.

    Membership is still decided by ``Record.tags``; this only carries the
    immutable key and the optional icon so the tag definition can be decorated
    without changing what the transaction is tagged with. Old clients and old
    journals never send it.
    """
    key: str | None = Field(default=None, max_length=45)
    name: str = Field(min_length=1, max_length=24)
    icon: str | None = Field(default=None, max_length=64)


class Record(BaseModel):
    timestamp_ms: int = Field(gt=946684800000,lt=4102444800000)
    amount_cents: int = Field(gt=0,le=100_000_000_000)
    currency: str = Field(pattern=r"^[A-Z]{3}$")
    direction: Literal["EXPENSE","INCOME"]
    source: Literal["WECHAT","ALIPAY","BANK_SMS","MANUAL","OTHER"]
    category: str = Field(min_length=1,max_length=45)
    merchant: str = Field(default="",max_length=140)
    event_time_needs_confirmation: bool = False
    # Optional 1.49.4 fields. None/omitted keeps the operation byte-compatible
    # with old clients: an old update must not clear tags or a category parent.
    tags: list[str] | None = Field(default=None, max_length=20)
    tag_refs: list[RecordTagRef] | None = Field(default=None, max_length=20)
    category_parent_id: str | None = Field(default=None, min_length=1, max_length=45)
    # Refund links are managed by the dedicated server workflow, but a captured
    # refund is still a first-class review decision: accept and persist every
    # value from the shared vocabulary instead of rejecting or rewriting it.
    review_status: ReviewStatusValue | None = None

    @field_validator("tags")
    @classmethod
    def _bounded_tag_names(cls, value: list[str] | None):
        if value is None:
            return None
        if len(value) > 20:
            raise ValueError("a transaction is limited to 20 tags")
        for name in value:
            if not isinstance(name, str) or not name.strip():
                raise ValueError("tag names must be non-empty text")
            if len(" ".join(name.strip().split())) > 24:
                raise ValueError("tag names are limited to 24 characters")
        return value


class Mutation(BaseModel):
    mutation_id: str = Field(min_length=8,max_length=128,pattern=r"^[a-zA-Z0-9_.:-]+$")
    event_id: str = Field(min_length=8,max_length=130,pattern=r"^[a-zA-Z0-9_.:-]+$")
    action: Literal["upsert","delete"]
    base_revision: int = Field(ge=0)
    record: Record | None = None


class Mutations(BaseModel):
    operations: list[Mutation] = Field(min_length=1,max_length=50)


def changes(since: int=Query(0,ge=0),limit:int=Query(100,ge=1,le=500)):
    import app as core
    with core.db_connection() as db:
        rows=db.execute("""SELECT * FROM sync_journal WHERE revision>?
          ORDER BY revision LIMIT ?""",(since,limit+1)).fetchall()
        page=rows[:limit]
        identity=db.execute(
            "SELECT value FROM ledger_settings WHERE key='sync_v2_server_id'"
        ).fetchone()[0]
        head=db.execute("SELECT COALESCE(MAX(revision),0) FROM sync_journal").fetchone()[0]
        records=[record_from_payload(row["payload"]) for row in page]
        # Tags and the category's parent are joined at read time. Old clients
        # ignore these extra keys; new clients get the current catalog even for
        # records written before tags existed.
        enrich_records(db, records)
        return {
            "server_id":identity,
            "head_revision":head,
            "items":[{
                "revision":row["revision"],"event_id":row["event_id"],
                "action":row["action"],
                "record":record,
                "changed_at_ms":row["changed_at_ms"]
            } for row,record in zip(page,records)],
            "cursor":page[-1]["revision"] if page else since,
            "has_more":len(rows)>limit
        }


def mutation_hash(operation:Mutation) -> str:
    """Bind a retry ID to exactly one operation and payload."""
    payload=operation.model_dump()
    if operation.record is not None:
        # Keep omitted-field retries byte-compatible with the pre-field
        # protocol, while distinguishing an explicit false from omission.
        # The same rule applies to the 1.49.4 optional fields: an old client
        # retry must hash exactly like it did before these fields existed.
        for field in ("event_time_needs_confirmation","tags","tag_refs","category_parent_id"):
            if field not in operation.record.model_fields_set:
                payload["record"].pop(field,None)
    canonical=json.dumps(payload,sort_keys=True,separators=(",",":"),
                         ensure_ascii=False)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def push(body:Mutations):
    import app as core
    from integration import resolve_category
    results=[]
    with core.db_connection() as db:
        for operation in body.operations:
            request_hash=mutation_hash(operation)
            with db:
                # Serialize the version check AND mutation. A deferred SQLite
                # transaction does not start when latest() SELECTs. Without a
                # writer reservation, two devices can observe the same revision
                # and both overwrite one another while reporting "applied".
                # BEGIN IMMEDIATE waits for the first writer to commit, then
                # performs the revision comparison against its committed state.
                db.execute("BEGIN IMMEDIATE")
                prior=db.execute("SELECT revision,event_id,request_hash FROM sync_mutations WHERE mutation_id=?",
                                 (operation.mutation_id,)).fetchone()
                if prior is not None:
                    if prior["event_id"] != operation.event_id or (
                        prior["request_hash"] is not None and prior["request_hash"]!=request_hash
                    ):
                        raise HTTPException(409,"Mutation ID was reused with a different operation")
                    results.append({"mutation_id":operation.mutation_id,"status":"applied",
                                    "revision":prior["revision"],"replayed":True})
                    continue
                previous=latest(db,operation.event_id)
                current=previous["revision"] if previous else 0
                if current!=operation.base_revision:
                    results.append({"mutation_id":operation.mutation_id,"status":"conflict",
                                    "current":current_change(previous,db) if previous else None})
                    continue
                if operation.action=="upsert":
                    if operation.record is None:
                        raise HTTPException(422,"Missing transaction record")
                    record=operation.record
                    existing=db.execute("SELECT * FROM transactions WHERE event_id=?",
                                        (operation.event_id,)).fetchone()
                    try:
                        if existing:
                            # A category deleted on another device wins: resolve
                            # the tombstone before any invariant check or write.
                            stored_category=resolve_ledger_category(db,record.category)
                            # Preserve refund accounting constraints: edits to linked
                            # amounts/direction/currency must first unlink the refund.
                            linked=db.execute("""SELECT 1 FROM refund_links
                              WHERE original_tx_id=? OR refund_tx_id=? LIMIT 1""",
                              (existing["id"],existing["id"])).fetchone()
                            requested_status=record.review_status or existing["review_status"]
                            needs_confirmation=bool(existing["event_time_needs_confirmation"])
                            if "event_time_needs_confirmation" in record.model_fields_set:
                                if record.event_time_needs_confirmation:
                                    needs_confirmation=True
                                elif record.timestamp_ms!=existing["timestamp_ms"]:
                                    # An explicit false only clears on an actual
                                    # event-time change, not an unrelated update.
                                    needs_confirmation=False
                            if linked and (existing["amount_cents"]!=record.amount_cents
                                    or existing["currency"]!=record.currency
                                    or existing["direction"]!=record.direction
                                    or (stored_category=="TRANSFER" and existing["category"]!="TRANSFER")
                                    or existing["review_status"]!=requested_status):
                                results.append({"mutation_id":operation.mutation_id,
                                                "status":"linked_refund"})
                                continue
                            # Never erase Wallos review / refund status from a phone edit.
                            db.execute("""UPDATE transactions SET timestamp_ms=?,amount_cents=?,
                              currency=?,direction=?,category=?,merchant=?,review_status=?,
                              event_time_needs_confirmation=?
                              WHERE event_id=?""",
                              (record.timestamp_ms,record.amount_cents,record.currency,
                               record.direction,stored_category,record.merchant,
                               requested_status,int(needs_confirmation),operation.event_id))
                            transaction_id=int(existing["id"])
                        else:
                            resolved=resolve_category(db,record.merchant,record.category)
                            stored_category=resolve_ledger_category(db,resolved)
                            cursor=db.execute("""INSERT INTO transactions(event_id,timestamp_ms,amount_cents,
                              currency,direction,source,category,merchant,review_status,
                              event_time_needs_confirmation)
                              VALUES(?,?,?,?,?,?,?,?,?,?)""",
                              (operation.event_id,record.timestamp_ms,record.amount_cents,
                               record.currency,record.direction,record.source,
                               stored_category,record.merchant,
                               record.review_status or "unverified",
                               int(record.event_time_needs_confirmation)))
                            transaction_id=int(cursor.lastrowid)
                        # The category row is the hierarchy's source of truth.
                        # An omitted category_parent_id leaves an existing parent
                        # alone; an explicit null promotes a child back to top level.
                        # A remapped tombstone skips hierarchy fields: the target
                        # category's own parent is not this transaction's to change.
                        can_set_parent=stored_category==record.category
                        if "category_parent_id" in record.model_fields_set and can_set_parent:
                            ensure_category(
                                db,stored_category,record.category_parent_id
                            )
                        else:
                            ensure_category(db,stored_category)
                        if "tags" in record.model_fields_set:
                            icons = {}
                            for ref in record.tag_refs or []:
                                if ref.icon:
                                    icons[tag_identity(
                                        " ".join(ref.name.strip().split())
                                    )] = ref.icon
                            set_transaction_tags(
                                db,transaction_id,record.tags or [],icons=icons
                            )
                    except (CatalogError,sqlite3.IntegrityError) as exc:
                        raise HTTPException(422,str(exc)) from exc
                else:
                    existing=db.execute("SELECT id FROM transactions WHERE event_id=?",
                                        (operation.event_id,)).fetchone()
                    if existing is not None:
                        if db.execute("SELECT 1 FROM refund_links WHERE original_tx_id=? OR refund_tx_id=?",
                                      (existing["id"],existing["id"])).fetchone():
                            results.append({"mutation_id":operation.mutation_id,
                                            "status":"linked_refund"})
                            continue
                        if db.execute("SELECT 1 FROM statement_rows WHERE matched_tx_id=?", (existing["id"],)).fetchone():
                            results.append({"mutation_id":operation.mutation_id,"status":"linked_statement"})
                            continue
                        db.execute("DELETE FROM tx_subscription_links WHERE tx_id=?",(existing["id"],))
                        db.execute("DELETE FROM transaction_splits WHERE transaction_id=?",(existing["id"],))
                        db.execute("DELETE FROM transactions WHERE id=?",(existing["id"],))
                        # ON DELETE CASCADE normally removes these; keep the
                        # explicit cleanup for databases opened without FKs.
                        db.execute("DELETE FROM transaction_tags WHERE tx_id=?",(existing["id"],))
                    else:
                        # A deleted-before-first-upload item still needs a tombstone
                        # to prevent an old v1 client reintroducing the transaction.
                        db.execute("""INSERT INTO sync_journal(event_id,action,payload,changed_at_ms)
                          VALUES(?,'delete',NULL,?)""",(operation.event_id,int(time.time()*1000)))
                updated=latest(db,operation.event_id)
                assert updated is not None
                db.execute("INSERT INTO sync_mutations(mutation_id,event_id,revision,request_hash) VALUES(?,?,?,?)",
                           (operation.mutation_id,operation.event_id,updated["revision"],request_hash))
                results.append({"mutation_id":operation.mutation_id,"status":"applied",
                                "revision":updated["revision"]})
    return {"results":results}


class SubscriptionPushItem(BaseModel):
    sync_uuid: str = Field(min_length=8, max_length=128, pattern=r"^[a-zA-Z0-9_.:-]+$")
    wallos_id: int | None = None
    name: str = Field(min_length=1, max_length=140)
    amount_cents: int = Field(ge=0, le=100_000_000_000)
    currency: str = Field(default="CNY", pattern=r"^[A-Z]{3}$")
    cadence: Literal["weekly", "monthly", "quarterly", "yearly"]
    next_due_ms: int = Field(gt=946684800000, lt=4102444800000)
    start_ms: int | None = Field(default=None,gt=946684800000,lt=4102444800000)
    payment_channel: str = Field(default="", max_length=90)
    auto_renew: bool = True
    pending_cancel: bool = False
    notify_enabled: bool = True
    notify_days_before: int = Field(default=3, ge=0, le=365)
    active: bool = True
    note: str = Field(default="", max_length=500)
    updated_at_ms: int = Field(gt=0)
    deleted_at_ms: int | None = None
    base_revision: int | None = Field(default=None,ge=0)
    restore: bool = False


class SubscriptionPushRequest(BaseModel):
    items: list[SubscriptionPushItem] = Field(default_factory=list, max_length=200)
    protocol_version: Literal[1, 2] = 1


def _fx_rates(db: sqlite3.Connection) -> dict[str, float]:
    rates = dict(DEFAULT_FX_RATES)
    row = db.execute("SELECT value FROM ledger_settings WHERE key='fx_rates_json'").fetchone()
    if row and row[0]:
        try:
            loaded = json.loads(row[0])
            if isinstance(loaded, dict):
                for code, val in loaded.items():
                    if isinstance(code, str) and isinstance(val, (int, float)) and val > 0:
                        rates[code.upper()] = float(val)
        except ValueError:
            pass
    return rates


def _wallos_sub_hash(sub: dict) -> str:
    payload = {
        "name": sub.get("name", ""),
        "amount_cents": int(sub.get("amount_cents", 0)),
        "currency": sub.get("currency", ""),
        "cadence": sub.get("cadence", ""),
        "next_due_ms": sub.get("next_due_ms"),
        "start_ms": sub.get("start_ms"),
        "payment_channel": sub.get("payment_channel", ""),
        "auto_renew": bool(sub.get("auto_renew", True)),
        "notify": bool(sub.get("notify", False)),
        "notify_days_before": sub.get("notify_days_before"),
        "active": bool(sub.get("active", True)),
        "note": _clean_wallos_note(sub.get("note") or ""),
    }
    canonical = json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _clean_wallos_note(raw_note: str) -> str:
    if not raw_note:
        return ""
    lines = [
        line for line in raw_note.splitlines()
        if not line.strip().startswith("Payment channel:")
    ]
    return "\n".join(lines).strip()


def _channel_matches_preserved(preserved: str, wallos_channel: str) -> bool:
    if not preserved.strip():
        return False
    if not wallos_channel.strip():
        return True
    import wallos_api
    candidates = {c.strip().casefold() for c in wallos_api._fallback_candidates_for(preserved)}
    return wallos_channel.strip().casefold() in candidates


def _reconcile_wallos(db: sqlite3.Connection, wallos_subs, now_ms: int | None = None) -> dict[int, dict]:
    if now_ms is None:
        now_ms = int(time.time() * 1000)
    wallos_by_id = {sub["id"]: sub for sub in wallos_subs if sub.get("id") is not None}
    meta_rows = db.execute("SELECT * FROM subscription_sync_meta").fetchall()
    meta_by_wallos_id = {
        row["wallos_id"]: row for row in meta_rows if row["wallos_id"] is not None
    }

    for wid, sub in wallos_by_id.items():
        w_hash = _wallos_sub_hash(sub)
        meta = meta_by_wallos_id.get(wid)
        native_identity = sub.get("sync_uuid")
        if meta is not None and native_identity and native_identity != meta["sync_uuid"]:
            db.execute("""UPDATE subscription_sync_meta SET wallos_id=NULL,
                deleted_at_ms=COALESCE(deleted_at_ms, MAX(updated_at_ms+1,?)),
                updated_at_ms=MAX(updated_at_ms+1,?), revision=revision+1 WHERE sync_uuid=?""",
                (now_ms, now_ms, meta["sync_uuid"]))
            meta = None
        if meta is None:
            sync_uuid = native_identity or str(uuid.uuid4())
            if db.execute("SELECT 1 FROM subscription_sync_meta WHERE sync_uuid=?", (sync_uuid,)).fetchone():
                continue
            db.execute(
                """INSERT INTO subscription_sync_meta(
                     sync_uuid, wallos_id, payment_channel, pending_cancel, note,
                     updated_at_ms, deleted_at_ms, last_wallos_hash
                   ) VALUES(?,?,?,?,?,?,NULL,?)""",
                (
                    sync_uuid,
                    wid,
                    sub.get("payment_channel") or "",
                    0,
                    _clean_wallos_note(sub.get("note") or ""),
                    now_ms,
                    w_hash,
                ),
            )
        elif meta["deleted_at_ms"] is None and meta["last_wallos_hash"] != w_hash:
            new_channel = sub.get("payment_channel") or ""
            preserved_channel = meta["payment_channel"] or ""
            if preserved_channel and _channel_matches_preserved(preserved_channel, new_channel):
                effective_channel = preserved_channel
            else:
                effective_channel = new_channel
            web_note = _clean_wallos_note(sub.get("note") or "")
            effective_note = web_note
            db.execute(
                """UPDATE subscription_sync_meta
                   SET payment_channel=?, note=?, updated_at_ms=MAX(updated_at_ms+1,?), last_wallos_hash=?,
                       revision=revision+1
                   WHERE sync_uuid=?""",
                (effective_channel, effective_note, now_ms, w_hash, meta["sync_uuid"]),
            )

    for meta in meta_rows:
        wid = meta["wallos_id"]
        if wid is not None and wid not in wallos_by_id and meta["deleted_at_ms"] is None:
            db.execute(
                """UPDATE subscription_sync_meta
                   SET deleted_at_ms=MAX(updated_at_ms+1,?), updated_at_ms=MAX(updated_at_ms+1,?),
                       revision=revision+1
                   WHERE sync_uuid=?""",
                (now_ms, now_ms, meta["sync_uuid"]),
            )

    return wallos_by_id


def _build_subscription_snapshot(db: sqlite3.Connection, wallos_subs: list[dict]) -> dict:
    identity_row = db.execute(
        "SELECT value FROM ledger_settings WHERE key='sync_v2_server_id'"
    ).fetchone()
    server_id = identity_row[0] if identity_row else ""
    meta_rows = db.execute("SELECT * FROM subscription_sync_meta").fetchall()
    meta_by_wallos_id = {
        row["wallos_id"]: row for row in meta_rows if row["wallos_id"] is not None
    }

    items = []
    for sub in wallos_subs:
        wid = sub["id"]
        meta = meta_by_wallos_id.get(wid)
        if meta is None or meta["deleted_at_ms"] is not None:
            continue
        channel = (meta["payment_channel"] or sub.get("payment_channel") or "")
        note = meta["note"]
        notify_days = sub.get("notify_days_before")
        items.append({
            "sync_uuid": meta["sync_uuid"],
            "wallos_id": wid,
            "name": sub["name"],
            "amount_cents": int(sub["amount_cents"]),
            "currency": sub["currency"],
            "cadence": sub["cadence"],
            "next_due_ms": sub["next_due_ms"],
            "start_ms": sub.get("start_ms"),
            "payment_channel": channel,
            "auto_renew": bool(sub.get("auto_renew", True)),
            "pending_cancel": bool(meta["pending_cancel"]),
            "notify_enabled": bool(sub.get("notify", False)),
            "notify_days_before": int(notify_days) if notify_days is not None else 3,
            "active": bool(sub.get("active", True)),
            "note": note,
            "updated_at_ms": int(meta["updated_at_ms"]),
            "revision": meta["revision"],
            "deleted_at_ms": None,
        })

    tombstones = [
        {
            "sync_uuid": row["sync_uuid"],
            "wallos_id": row["wallos_id"],
            "updated_at_ms": int(row["updated_at_ms"]),
            "revision": row["revision"],
            "deleted_at_ms": int(row["deleted_at_ms"]),
        }
        for row in meta_rows
        if row["deleted_at_ms"] is not None
    ]

    return {
        "server_id": server_id,
        "fx_rates": _fx_rates(db),
        "items": items,
        "tombstones": tombstones,
    }


def _read_wallos():
    import wallos_api
    try:
        return wallos_api.get_all()
    except wallos_api.WallosError as exc:
        raise HTTPException(503, "Wallos subscriptions are temporarily unavailable") from exc


def subscriptions_pull():
    import app as core

    with _subscription_lock:
        wallos_subs = _read_wallos()
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            _reconcile_wallos(db, wallos_subs)
            return _build_subscription_snapshot(db, wallos_subs)


def _subscription_fields(item, wallos):
    from wallos_api import LOCAL_TZ

    def local_date(value):
        return datetime.fromtimestamp(value / 1000, LOCAL_TZ).date() if value else None

    return (
        item.name == wallos["name"] and item.amount_cents == wallos["amount_cents"]
        and item.currency == wallos["currency"] and item.cadence == wallos["cadence"]
        and local_date(item.next_due_ms) == local_date(wallos["next_due_ms"])
        and (item.start_ms is None or local_date(item.start_ms) == local_date(wallos.get("start_ms")))
        and (item.payment_channel == wallos["payment_channel"]
             or _channel_matches_preserved(item.payment_channel, wallos["payment_channel"]))
        and item.auto_renew == wallos["auto_renew"] and item.active == wallos["active"]
        and item.notify_enabled == wallos["notify"]
        and item.notify_days_before == int(wallos.get("notify_days_before") if wallos.get("notify_days_before") is not None else 3)
        and item.note.strip() == _clean_wallos_note(wallos.get("note") or "")
    )


def _record_subscription(db, item, wallos_id, request_hash, *, deleted=False, wallos_hash=""):
    now = int(time.time() * 1000)
    db.execute("""INSERT INTO subscription_sync_meta(
        sync_uuid,wallos_id,payment_channel,pending_cancel,note,updated_at_ms,deleted_at_ms,last_wallos_hash,revision,request_hash
        ) VALUES(?,?,?,?,?,?,?,?,1,?)
        ON CONFLICT(sync_uuid) DO UPDATE SET wallos_id=excluded.wallos_id,
          payment_channel=excluded.payment_channel,pending_cancel=excluded.pending_cancel,note=excluded.note,
          updated_at_ms=MAX(subscription_sync_meta.updated_at_ms+1,excluded.updated_at_ms),
          deleted_at_ms=CASE WHEN excluded.deleted_at_ms IS NULL THEN NULL
                        ELSE MAX(subscription_sync_meta.updated_at_ms+1,excluded.updated_at_ms) END,
          last_wallos_hash=excluded.last_wallos_hash,revision=subscription_sync_meta.revision+1,
          request_hash=excluded.request_hash""",
        (item.sync_uuid,wallos_id,item.payment_channel,int(item.pending_cancel),item.note,
         now,now if deleted else None,wallos_hash,request_hash))


def subscriptions_push(body: SubscriptionPushRequest):
    import app as core
    import wallos_api

    results = []
    id_map = {}
    if len({item.sync_uuid for item in body.items}) != len(body.items):
        raise HTTPException(422, "Duplicate subscription identity in batch")
    with _subscription_lock, subscription_write_guard():
        wallos_subs = _read_wallos()
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            wallos_by_id = _reconcile_wallos(db, wallos_subs)
        refresh_needed = False

        for item in body.items:
            item_hash = hashlib.sha256(item.model_dump_json().encode()).hexdigest()
            with core.db_connection() as db:
                meta = db.execute("SELECT * FROM subscription_sync_meta WHERE sync_uuid=?", (item.sync_uuid,)).fetchone()
                other = (db.execute("SELECT sync_uuid FROM subscription_sync_meta WHERE wallos_id=?", (item.wallos_id,)).fetchone()
                         if meta is None and item.wallos_id is not None else None)

            wid = meta["wallos_id"] if meta else None
            remote = wallos_by_id.get(wid)
            deleted = item.deleted_at_ms is not None
            tombstoned = meta is not None and meta["deleted_at_ms"] is not None
            revision = meta["revision"] if meta else 0
            result = {"sync_uuid":item.sync_uuid,"wallos_id":wid,"status":"conflict"}
            results.append(result)

            same_fields = not deleted and not tombstoned and remote is not None and _subscription_fields(item, remote)
            if other is not None or (meta is None and item.wallos_id is not None):
                pass  # A numeric ID cannot claim or replace another subscription identity.
            elif tombstoned and deleted:
                result["status"] = "deleted"
            elif not tombstoned and meta is not None and meta["request_hash"] == item_hash and remote is not None:
                result["status"] = "updated"
            elif same_fields and (bool(meta["pending_cancel"]) == item.pending_cancel
                                  or (item.base_revision == 0 and remote.get("sync_uuid") == item.sync_uuid
                                      and remote.get("wallos_version") == 0)):
                if bool(meta["pending_cancel"]) != item.pending_cancel:
                    with core.db_connection() as db:
                        _record_subscription(db,item,wid,item_hash,wallos_hash=_wallos_sub_hash(remote))
                result["status"] = "updated"
            elif ((meta is None and item.base_revision in (None,0)) or item.base_revision == revision) and (
                not tombstoned or item.restore
            ):
                try:
                    if deleted:
                        if remote is not None:
                            wallos_api.delete(wid, **wallos_api.subscription_precondition(remote))
                            wallos_by_id.pop(wid,None)
                            refresh_needed = True
                        with core.db_connection() as db:
                            _record_subscription(db,item,wid,item_hash,deleted=True)
                        result["status"] = "deleted"
                    elif meta is None or tombstoned:
                        creation_key = hashlib.sha256(f"{item.sync_uuid}:{revision}".encode()).hexdigest()
                        start_date = (datetime.fromtimestamp(item.start_ms/1000,wallos_api.LOCAL_TZ).date().isoformat()
                                      if item.start_ms else None)
                        wid = wallos_api.add(item.name,item.amount_cents,item.currency,item.cadence,item.next_due_ms,
                            payment_channel=item.payment_channel,start_date=start_date,auto_renew=item.auto_renew,
                            notify=item.notify_enabled,notify_days_before=item.notify_days_before,note=item.note,
                            active=item.active,sync_uuid=item.sync_uuid,creation_key=creation_key)
                        with core.db_connection() as db:
                            _record_subscription(db,item,wid,item_hash)
                        result.update(status="created",wallos_id=wid)
                        refresh_needed = True
                    elif remote is not None:
                        changes = {
                            "name":item.name,"amount_cents":item.amount_cents,"currency":item.currency,
                            "cadence":item.cadence,"next_due_ms":item.next_due_ms,"payment_channel":item.payment_channel,
                            "auto_renew":item.auto_renew,"notify":item.notify_enabled,
                            "notify_days_before":item.notify_days_before,"active":item.active,
                            "note":wallos_api.format_wallos_notes(item.payment_channel,item.note),
                        }
                        if item.start_ms is not None:
                            changes["start_date"] = datetime.fromtimestamp(item.start_ms/1000,wallos_api.LOCAL_TZ).date().isoformat()
                        wallos_api.edit(wid, **wallos_api.subscription_precondition(remote), **changes)
                        with core.db_connection() as db:
                            _record_subscription(db,item,wid,item_hash)
                        result["status"] = "updated"
                        refresh_needed = True
                except wallos_api.SubscriptionChanged:
                    refresh_needed = True
                except wallos_api.WallosError as exc:
                    raise HTTPException(503, "Wallos could not confirm the subscription operation") from exc

            if result["status"] == "conflict" and body.protocol_version == 1:
                # Legacy Android acknowledges every status except server_wins.
                # An HTTP failure keeps the local pending edit intact.
                raise HTTPException(409, "Subscription changed. Update the app to resolve the conflict.")
            if result["status"] in {"created","updated"} and wid is not None:
                id_map[item.sync_uuid] = wid

        if refresh_needed:
            wallos_subs = _read_wallos()
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            _reconcile_wallos(db, wallos_subs)
            snapshot = _build_subscription_snapshot(db,wallos_subs)
        by_uuid = {item["sync_uuid"]:item for item in snapshot["items"] + snapshot["tombstones"]}
        for result in results:
            current = by_uuid.get(result["sync_uuid"])
            if current is not None:
                result["revision"] = current["revision"]
                if result["status"] == "conflict":
                    result["current"] = current
        return {**snapshot,"id_map":id_map,"results":results}
