"""Bidirectional transaction sync: append-only revisions, tombstones, optimistic conflicts.

The DB journal is managed by triggers so Wallos/PHP, imports and administrative
edits all publish changes, not only transactions written through this router.
Never sync SMS bodies, local notes or bank credentials.
"""
from __future__ import annotations

import hashlib
import json
import logging
import re
import sqlite3
import time
import uuid
from typing import Literal

from fastapi import APIRouter, HTTPException, Query
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field, field_validator

from ledger_catalog import (
    CatalogError,
    category_row,
    enrich_records,
    ensure_category,
    resolve_ledger_category,
    set_transaction_tags,
    tag_identity,
)
from review_status import ReviewStatusValue

router = APIRouter(prefix="/api/v2/sync")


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


MUTATION_ID_PATTERN = r"^[a-zA-Z0-9_.:-]+$"


class Mutation(BaseModel):
    mutation_id: str = Field(min_length=8,max_length=128,pattern=MUTATION_ID_PATTERN)
    event_id: str = Field(min_length=8,max_length=130,pattern=r"^[a-zA-Z0-9_.:-]+$")
    action: Literal["upsert","delete"]
    base_revision: int = Field(ge=0)
    record: Record | None = None


class RetryCatalogGuard(BaseModel):
    """Keep newer catalog metadata when the original operation never arrived."""
    parent: bool = False
    tag_icons: set[str] = Field(default_factory=set, max_length=20)


class Mutations(BaseModel):
    operations: list[Mutation] = Field(min_length=1,max_length=50)
    protocol_version: Literal[1, 2] = Field(default=1, description="Use 2 for partial failure receipts.")
    retry_catalog_guard: RetryCatalogGuard | None = None


def validation_receipt(body: object, errors: list[dict]) -> dict:
    """Describe a rejected v2 request before any operation was attempted."""
    receipt = {"detail": errors}
    if not isinstance(body, dict) or body.get("protocol_version") != 2:
        return receipt

    operations = body.get("operations")
    count = len(operations) if isinstance(operations, list) else 0
    failed = None
    for error in errors:
        location = error["loc"]
        if (len(location) >= 3 and tuple(location[:2]) == ("body", "operations")
                and isinstance(location[2], int) and 0 <= location[2] < count):
            index = location[2]
            failed = {"index": index}
            operation = operations[index]
            mutation_id = operation.get("mutation_id") if isinstance(operation, dict) else None
            if (isinstance(mutation_id, str) and 8 <= len(mutation_id) <= 128
                    and re.fullmatch(MUTATION_ID_PATTERN, mutation_id)):
                failed["mutation_id"] = mutation_id
            break
    return {**receipt, "results": [], "failed": failed, "not_attempted": count}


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


def _upsert_record(db: sqlite3.Connection, event_id: str, record: Record,
                   guard: RetryCatalogGuard | None) -> Literal["linked_refund"] | None:
    from integration import resolve_category

    existing=db.execute("SELECT * FROM transactions WHERE event_id=?",
                        (event_id,)).fetchone()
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
                return "linked_refund"
            # Never erase Wallos review / refund status from a phone edit.
            db.execute("""UPDATE transactions SET timestamp_ms=?,amount_cents=?,
              currency=?,direction=?,category=?,merchant=?,review_status=?,
              event_time_needs_confirmation=?
              WHERE event_id=?""",
              (record.timestamp_ms,record.amount_cents,record.currency,
               record.direction,stored_category,record.merchant,
               requested_status,int(needs_confirmation),event_id))
            transaction_id=int(existing["id"])
        else:
            resolved=resolve_category(db,record.merchant,record.category)
            stored_category=resolve_ledger_category(db,resolved)
            cursor=db.execute("""INSERT INTO transactions(event_id,timestamp_ms,amount_cents,
              currency,direction,source,category,merchant,review_status,
              event_time_needs_confirmation)
              VALUES(?,?,?,?,?,?,?,?,?,?)""",
              (event_id,record.timestamp_ms,record.amount_cents,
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
        if guard is not None and guard.parent and can_set_parent:
            can_set_parent = category_row(db, stored_category) is None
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
                db, transaction_id, record.tags or [], icons=icons,
                preserve_icons={tag_identity(name) for name in guard.tag_icons} if guard else None,
            )
    except (CatalogError,sqlite3.IntegrityError) as exc:
        raise HTTPException(422,str(exc)) from exc
    return None


def _delete_record(db: sqlite3.Connection, event_id: str) -> Literal["linked_refund", "linked_statement"] | None:
    existing=db.execute("SELECT id FROM transactions WHERE event_id=?",
                        (event_id,)).fetchone()
    if existing is not None:
        if db.execute("SELECT 1 FROM refund_links WHERE original_tx_id=? OR refund_tx_id=?",
                      (existing["id"],existing["id"])).fetchone():
            return "linked_refund"
        if db.execute("SELECT 1 FROM statement_rows WHERE matched_tx_id=?", (existing["id"],)).fetchone():
            return "linked_statement"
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
          VALUES(?,'delete',NULL,?)""",(event_id,int(time.time()*1000)))
    return None


class MutationIdConflict(HTTPException):
    def __init__(self, *, same_event: bool = False):
        super().__init__(409, "Mutation ID was reused with a different operation")
        self.same_event = same_event


def _apply_mutation(db: sqlite3.Connection, operation: Mutation, request_hash: str,
                    guard: RetryCatalogGuard | None = None) -> dict:
    prior = db.execute(
        "SELECT revision,event_id,request_hash FROM sync_mutations WHERE mutation_id=?",
        (operation.mutation_id,),
    ).fetchone()
    if prior is not None:
        if prior["event_id"] != operation.event_id:
            raise MutationIdConflict()
        if prior["request_hash"] is not None and prior["request_hash"] != request_hash:
            raise MutationIdConflict(same_event=True)
        return {"mutation_id": operation.mutation_id, "status": "applied",
                "revision": prior["revision"], "replayed": True}

    previous = latest(db, operation.event_id)
    current = previous["revision"] if previous else 0
    if current != operation.base_revision:
        return {"mutation_id": operation.mutation_id, "status": "conflict",
                "current": current_change(previous, db) if previous else None}

    if operation.action == "upsert":
        if operation.record is None:
            raise HTTPException(422, "Missing transaction record")
        blocked = _upsert_record(db, operation.event_id, operation.record, guard)
    else:
        blocked = _delete_record(db, operation.event_id)
    if blocked is not None:
        return {"mutation_id": operation.mutation_id, "status": blocked}

    updated = latest(db, operation.event_id)
    assert updated is not None
    db.execute(
        "INSERT INTO sync_mutations(mutation_id,event_id,revision,request_hash) VALUES(?,?,?,?)",
        (operation.mutation_id, operation.event_id, updated["revision"], request_hash),
    )
    return {"mutation_id": operation.mutation_id, "status": "applied", "revision": updated["revision"]}


def push(body: Mutations):
    """Apply operations in order. Each mutation and its receipt commit together."""
    import app as core

    results = []
    guard = body.retry_catalog_guard if body.protocol_version == 2 else None
    with core.db_connection() as db:
        for index, operation in enumerate(body.operations):
            failed = {"index": index, "mutation_id": operation.mutation_id}
            try:
                request_hash = mutation_hash(operation)
                with db:
                    # Reserve the writer before looking up a replay or current
                    # revision, so concurrent writers cannot both accept it.
                    db.execute("BEGIN IMMEDIATE")
                    result = _apply_mutation(db, operation, request_hash, guard)
            except HTTPException as exc:
                if body.protocol_version == 1:
                    raise
                status, detail = exc.status_code, exc.detail
                if isinstance(exc, MutationIdConflict) and exc.same_event:
                    previous = latest(db, operation.event_id)
                    if previous is not None:
                        failed["current"] = current_change(previous, db)
            except Exception:
                if body.protocol_version == 1:
                    raise
                logging.getLogger(__name__).exception("Transaction sync failed at operation %d", index)
                status, detail = 500, "Transaction sync failed"
            else:
                # Emit a receipt only after SQLite commits the transaction.
                results.append(result)
                continue

            return JSONResponse(status_code=status, content={
                "detail": detail,
                "results": results,
                "failed": failed,
                "not_attempted": len(body.operations) - index - 1,
            })
    return {"results": results}
