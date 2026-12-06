"""Personal Finance Sync API. No raw SMS, card numbers or secrets in database."""
from __future__ import annotations
import hashlib
import hmac
import json
import logging
import os
import sqlite3
import threading
import time
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path
from typing import Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request, UploadFile, File
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel, Field, field_validator

from config import DB, PUBLIC_BASE
from device_status import DEVICE_SYNC_PATHS, is_device_user_agent, read_device_seen, record_device_seen
from review_status import ReviewStatusValue
from wallos_ledger import ACTUAL_LEDGER_ROW
DEVICE_TOKEN = os.getenv("FINANCE_DEVICE_TOKEN", "")
ADMIN_TOKEN = os.getenv("FINANCE_ADMIN_TOKEN", "")
app = FastAPI(title="Personal Finance API", version="1.5.0", docs_url=None, redoc_url=None)


@app.exception_handler(RequestValidationError)
async def validation_error(_request: Request, exc: RequestValidationError):
    return JSONResponse({"detail": [
        {"loc": error["loc"], "type": error["type"], "msg": "Invalid input"}
        for error in exc.errors()
    ]}, status_code=422, headers={"Cache-Control": "no-store"})

class Event(BaseModel):
    event_id: str = Field(min_length=8, max_length=130, pattern=r"^[a-zA-Z0-9_.:-]+$")
    timestamp_ms: int = Field(gt=946684800000, lt=4102444800000)
    amount_cents: int = Field(ge=0, le=100_000_000_000)
    currency: str = Field(default="CNY", pattern=r"^[A-Z]{3}$")
    direction: Literal["EXPENSE","INCOME"]
    source: Literal["WECHAT","ALIPAY","BANK_SMS","MANUAL","OTHER"]
    category: str = Field(default="OTHER", max_length=45)
    merchant: str = Field(default="", max_length=140)
    # Newer clients send an explicit review decision. Omitted (old clients)
    # keeps the server-side possible-duplicate detection below; an unknown
    # value is rejected by the shared vocabulary instead of being rewritten.
    review_status: ReviewStatusValue | None = None
    event_time_needs_confirmation: bool = False
    # transaction account fields, SMS contents, card digits, OTP and notes intentionally omitted

class Batch(BaseModel):
    events: list[Event] = Field(min_length=1, max_length=100)

def auth(expected: str, supplied: str | None) -> None:
    if not expected or not supplied or not hmac.compare_digest(expected.encode(), supplied.encode()):
        raise HTTPException(status_code=401, detail="Unauthorized")

def device_auth(x_device_token: str | None = Header(default=None)):
    auth(DEVICE_TOKEN, x_device_token)

def admin_auth(request: Request, x_admin_token: str | None = Header(default=None)):
    if x_admin_token is not None:
        auth(ADMIN_TOKEN, x_admin_token)
        return
    from web_login import valid_session, origin_ok, COOKIE_NAME
    if not valid_session(request.cookies.get(COOKIE_NAME)):
        raise HTTPException(status_code=401, detail="Wallos sign-in required")
    if request.method in ("POST", "PUT", "PATCH", "DELETE") and not origin_ok(request):
        raise HTTPException(status_code=403, detail="Origin verification failed")

from web_login import router as dashboard_auth_router
app.include_router(dashboard_auth_router)

_DB_INITIALIZED: set[str] = set()
_DB_INIT_LOCK = threading.Lock()


def _initialize_database(db: sqlite3.Connection) -> None:
    try:
        db.execute("PRAGMA journal_mode=WAL")
    except sqlite3.OperationalError:
        # Another process may be switching the same database to WAL.
        mode = db.execute("PRAGMA journal_mode").fetchone()
        if not mode or str(mode[0]).lower() != "wal":
            raise
    # Catalog revision triggers update the row they fired on. With recursive
    # triggers off (the SQLite default, stated explicitly for older callers)
    # that inner UPDATE cannot re-enter the trigger.
    db.execute("PRAGMA recursive_triggers=OFF")
    import catalog_migration
    migration_backup = None
    if catalog_migration.migration_pending(db):
        try:
            migration_backup = catalog_migration.make_pre_migration_backup(db)
        except Exception as exc:
            raise RuntimeError(
                "Catalog identity migration is pending but the pre-migration "
                "snapshot failed; refusing to change the ledger"
            ) from exc
        logging.getLogger("catalog_migration").info(
            "catalog identity migration pending; pre-migration snapshot: %s",
            migration_backup,
        )
    db.execute("BEGIN IMMEDIATE")
    transaction_schema = """(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        event_id TEXT NOT NULL UNIQUE,
        timestamp_ms INTEGER NOT NULL,
        amount_cents INTEGER NOT NULL,
        currency TEXT NOT NULL,
        direction TEXT NOT NULL,
        source TEXT NOT NULL,
        category TEXT NOT NULL,
        merchant TEXT NOT NULL,
        event_time_needs_confirmation INTEGER NOT NULL DEFAULT 0
          CHECK(event_time_needs_confirmation IN (0,1)),
        review_status TEXT NOT NULL DEFAULT 'unverified',
        created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP)"""
    db.execute("CREATE TABLE IF NOT EXISTS transactions " + transaction_schema)
    if not any(row["name"]=="event_time_needs_confirmation"
               for row in db.execute("PRAGMA table_info(transactions)")):
        db.execute("""ALTER TABLE transactions ADD COLUMN event_time_needs_confirmation
          INTEGER NOT NULL DEFAULT 0 CHECK(event_time_needs_confirmation IN (0,1))""")
    original_schema = db.execute("SELECT sql FROM sqlite_master WHERE name='transactions'").fetchone()[0]
    if "AUTOINCREMENT" not in original_schema.upper():
        columns = ("id,event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant,"
                   "event_time_needs_confirmation,review_status,created_at")
        triggers = db.execute("SELECT sql FROM sqlite_master WHERE type='trigger' AND tbl_name='transactions' "
                              "AND name<>'transactions_start_date_guard'").fetchall()
        indexes = db.execute("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name='transactions' "
                             "AND sql IS NOT NULL").fetchall()
        db.execute("CREATE TABLE transactions_upgrade " + transaction_schema)
        db.execute(f"INSERT INTO transactions_upgrade({columns}) SELECT {columns} FROM transactions")
        db.execute("DROP TABLE transactions")
        db.execute("ALTER TABLE transactions_upgrade RENAME TO transactions")
        for row in [*indexes, *triggers]:
            db.execute(row["sql"])
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='sync_journal'").fetchone():
            head = db.execute("SELECT COALESCE(MAX(revision),0) FROM sync_journal").fetchone()[0]
            if not db.execute("UPDATE sqlite_sequence SET seq=MAX(seq,?) WHERE name='transactions'", (head,)).rowcount:
                db.execute("INSERT INTO sqlite_sequence VALUES('transactions',?)", (head,))
    db.execute("CREATE INDEX IF NOT EXISTS tx_timestamp ON transactions(timestamp_ms)")
    # Upload de-duplication filters by amount/currency/direction and a
    # +/-90s timestamp window. Without this composite index every event
    # scans the whole ledger, so ingest latency grows with history size.
    db.execute("""CREATE INDEX IF NOT EXISTS tx_dedup_lookup
        ON transactions(amount_cents,currency,direction,timestamp_ms)""")
    # ledger_settings 里的账本起始日只作为订阅预测的边界，不再是写入闸门：
    # 历史账单必须完整入库，起始日不能决定一条记录是否存在。
    db.execute("""CREATE TABLE IF NOT EXISTS ledger_settings (
        key TEXT PRIMARY KEY, value TEXT NOT NULL)""")
    # 曾经这里有个 transactions_start_date_guard 触发器，会把早于账本起始日的
    # 插入静默丢掉（RAISE(IGNORE)），导致导入的历史账本永远进不了库。
    # 账本要的是完整性：起始日只作为统计默认范围，不再拦截写入。
    db.execute("DROP TRIGGER IF EXISTS transactions_start_date_guard")
    db.execute("""CREATE TABLE IF NOT EXISTS expense_budgets (
        month TEXT PRIMARY KEY, amount_cents INTEGER NOT NULL
        CHECK(amount_cents>0))""")
    db.execute("""CREATE TABLE IF NOT EXISTS browser_sessions (
        token_hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL, owner_version TEXT)""")
    if not any(column["name"] == "owner_version" for column in db.execute("PRAGMA table_info(browser_sessions)")):
        db.execute("ALTER TABLE browser_sessions ADD COLUMN owner_version TEXT")
    from integration import schema as integration_schema
    from v15_reconciliation import schema as v15_schema
    from ledger_catalog import schema as catalog_schema
    integration_schema(db)
    v15_schema(db)
    # Categories/tags are additive and stay inside this transaction. Running
    # them before sync_schema lets the journal trigger upgrade see tag_revision.
    catalog_schema(db)
    from sync_v2 import schema as sync_schema
    sync_schema(db)
    # Normalization must run after the journal triggers exist so devices pull
    # the rewritten category on their next sync. The whole initializer is one
    # transaction; a migration failure rolls everything back.
    try:
        catalog_migration.migrate(db)
    except Exception as exc:
        logging.getLogger("catalog_migration").error(
            "catalog identity migration failed; rolled back. Pre-migration snapshot: %s",
            migration_backup,
        )
        raise RuntimeError(
            "Catalog identity migration failed; no changes were committed. "
            "Pre-migration snapshot: %s" % (migration_backup,)
        ) from exc
    from mcp_batch import schema as mcp_batch_schema
    mcp_batch_schema(db)
    from mcp_audit import schema as mcp_audit_schema
    mcp_audit_schema(db)
    from import_operations import schema as import_operations_schema
    import_operations_schema(db)
    from undo_operations import schema as undo_operations_schema
    undo_operations_schema(db)
    db.commit()


@contextmanager
def db_connection():
    DB.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    key = str(DB.resolve())
    db = sqlite3.connect(str(DB), timeout=10)
    try:
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA busy_timeout=10000")
        db.execute("PRAGMA recursive_triggers=OFF")
        # WAL switching needs an exclusive lock and must not run on every
        # request: concurrent connections would race and return SQLITE_BUSY.
        if key not in _DB_INITIALIZED:
            with _DB_INIT_LOCK:
                if key not in _DB_INITIALIZED:
                    _initialize_database(db)
                    _DB_INITIALIZED.add(key)
        db.execute("PRAGMA foreign_keys=ON")
        yield db
        db.commit()
    finally:
        db.close()

def ledger_start_ms(db: sqlite3.Connection) -> int:
    """账本起始日：只用于订阅预测/展示的默认边界，不再拦截任何写入。"""
    row = db.execute(
        "SELECT value FROM ledger_settings WHERE key='start_timestamp_ms'"
    ).fetchone()
    return int(row[0]) if row is not None else 0


@app.get("/api/v1/reconciliation/status", dependencies=[Depends(admin_auth)])
def reconciliation_status():
    from v15_reconciliation import schema
    with db_connection() as db:
        return {"ok":True,
                "statements":db.execute("select count(*) from imported_statements").fetchone()[0],
                "statement_rows":db.execute("select count(*) from statement_rows").fetchone()[0],
                "aliases":db.execute("select count(*) from merchant_aliases").fetchone()[0],
                "splits":db.execute("select count(*) from transaction_splits").fetchone()[0]}

from v15_reconciliation import import_standard_csv, reconcile

@app.post("/api/v1/reconciliation/import-csv", dependencies=[Depends(admin_auth)])
async def reconciliation_import(file: UploadFile = File(...)):
    data = await file.read(3_000_001)
    if len(data) > 3_000_000:
        raise HTTPException(413, "CSV too large")
    try:
        content = data.decode("utf-8-sig")
        with db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            sid,count=import_standard_csv(db,content,"CSV",file.filename or "statement.csv")
    except ValueError as exc:
        raise HTTPException(422, "Invalid statement CSV") from exc
    return {"statement_id":sid,"imported_rows":count}

@app.get("/api/v1/reconciliation/review", dependencies=[Depends(admin_auth)])
def reconciliation_review(after_id: int = Query(0, ge=0), limit: int = Query(100,ge=1,le=500)):
    with db_connection() as db:
        items = reconcile(db, after_id, limit + 1)
        return {"items": items[:limit], "next_after_id": items[limit - 1]["statement_row_id"] if len(items) > limit else None}


class StatementMatch(BaseModel):
    transaction_id: int = Field(gt=0)


@app.put("/api/v1/reconciliation/{statement_row_id}/match", dependencies=[Depends(admin_auth)])
def reconciliation_match(statement_row_id: int, match: StatementMatch):
    with db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        statement = db.execute("SELECT * FROM statement_rows WHERE id=?", (statement_row_id,)).fetchone()
        if not statement:
            raise HTTPException(404, "Statement row not found")
        if statement["matched_tx_id"] == match.transaction_id:
            return {"ok": True}
        if statement["matched_tx_id"] is not None or db.execute(
            "SELECT 1 FROM statement_rows WHERE matched_tx_id=?", (match.transaction_id,)
        ).fetchone():
            raise HTTPException(409, "Transaction or statement row already matched")
        event = db.execute("""SELECT id FROM transactions WHERE id=? AND amount_cents=? AND currency=?
            AND direction=? AND timestamp_ms BETWEEN ? AND ?
            AND review_status NOT IN ('excluded','transfer','refund','duplicate') AND category<>'TRANSFER'""",
            (match.transaction_id,statement["amount_cents"],statement["currency"],statement["direction"],
             statement["timestamp_ms"]-86400000,statement["timestamp_ms"]+86400000)).fetchone()
        if not event:
            raise HTTPException(409, "Candidate changed. Refresh reconciliation.")
        db.execute("UPDATE statement_rows SET matched_tx_id=? WHERE id=?",
                   (match.transaction_id,statement_row_id))
    return {"ok": True}


@app.delete("/api/v1/reconciliation/{statement_row_id}/match", dependencies=[Depends(admin_auth)])
def reconciliation_unmatch(statement_row_id: int):
    with db_connection() as db:
        db.execute("UPDATE statement_rows SET matched_tx_id=NULL WHERE id=?", (statement_row_id,))
    return {"ok": True}

@app.post("/api/v1/merchant-alias", dependencies=[Depends(admin_auth)])
def merchant_alias(item: dict):
    canonical=str(item.get("canonical","")).strip()
    alias=str(item.get("alias","")).strip()
    if not canonical or not alias: raise HTTPException(422,"canonical and alias required")
    with db_connection() as db:
        db.execute("INSERT OR REPLACE INTO merchant_aliases(canonical,alias) VALUES(?,?)",(canonical,alias))
    return {"ok":True}

@app.post("/api/v1/transactions/{tx_id}/split", dependencies=[Depends(admin_auth)])
def transaction_split(tx_id:int, item:dict):
    splits=item.get("splits",[])
    with db_connection() as db:
        tx=db.execute("SELECT amount_cents FROM transactions WHERE id=?",(tx_id,)).fetchone()
        if not tx: raise HTTPException(404,"transaction not found")
        if sum(int(x["amount_cents"]) for x in splits)!=tx["amount_cents"]: raise HTTPException(422,"split total mismatch")
        db.execute("DELETE FROM transaction_splits WHERE transaction_id=?",(tx_id,))
        for x in splits: db.execute("INSERT INTO transaction_splits(transaction_id,category,amount_cents) VALUES(?,?,?)",(tx_id,x["category"],x["amount_cents"]))
    return {"ok":True,"count":len(splits)}

@app.get("/health")
def health():
    return {"ok": True, "service": "finance-api", "version": "1.5.0"}

@app.get("/api/v1/device-status", dependencies=[Depends(admin_auth)])
def device_status():
    data = read_device_seen()
    return {"ok": True, "seen": data is not None, "at": data["at"] if data else None}

@app.post("/api/v1/transactions/batch", dependencies=[Depends(device_auth)])
def ingest(batch: Batch):
    inserted, existed = 0, 0
    with db_connection() as db:
        # Reserve the writer lock before the tombstone/duplicate SELECTs.
        # Upgrading a read transaction to a write transaction can return
        # SQLITE_BUSY immediately in WAL mode, bypassing busy_timeout.
        db.execute("BEGIN IMMEDIATE")
        # 收录即完整：早于账本起始日的交易同样入库，起始日只影响统计默认范围，
        # 不再作为写入闸门。
        for e in batch.events:
            # Deletion tombstones must defeat retries from pre-v2 Android apps.
            tombstone=db.execute("""SELECT action FROM sync_journal WHERE event_id=?
                    ORDER BY revision DESC LIMIT 1""",(e.event_id,)).fetchone()
            if tombstone is not None and tombstone["action"]=="delete":
                existed+=1
                continue
            # An explicit decision from a newer client always wins and must not
            # trigger the legacy auto-flagging (a refund is not a duplicate of
            # the purchase it reverses). Only the omitted field means "the user
            # has not decided yet", which is exactly what this detection is for.
            possible = None
            if e.review_status is None:
                possible = db.execute("""SELECT id FROM transactions WHERE amount_cents=? AND currency=?
                      AND direction=? AND source<>? AND ABS(timestamp_ms-?)<=90000
                      AND review_status NOT IN ('excluded','transfer','refund','duplicate') LIMIT 1""",
                      (e.amount_cents,e.currency,e.direction,e.source,e.timestamp_ms)).fetchone()
            status = e.review_status or ("possible_duplicate" if possible else "unverified")
            from integration import resolve_category
            classified=resolve_category(db,e.merchant,e.category)
            cur = db.execute("""INSERT OR IGNORE INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant,
                 review_status,event_time_needs_confirmation)
                VALUES (?,?,?,?,?,?,?,?,?,?)""",
                (e.event_id,e.timestamp_ms,e.amount_cents,e.currency,e.direction,e.source,
                 classified,e.merchant,status,int(e.event_time_needs_confirmation)))
            if cur.rowcount == 1:
                inserted += 1
                if possible:
                    db.execute("UPDATE transactions SET review_status='possible_duplicate' WHERE id=? AND review_status='unverified'",(possible['id'],))
            else:
                existed += 1
    # ignored_before_start 保留字段只为兼容旧客户端（它们会在 >0 时阻断同步），
    # 现在服务端不再丢弃任何记录，恒为 0。
    return {"accepted": len(batch.events), "inserted": inserted,
            "already_present": existed, "ignored_before_start": 0}

class AmountCorrection(BaseModel):
    event_id: str = Field(min_length=8, max_length=130, pattern=r"^android:[a-zA-Z0-9_.:-]+$")
    old_cents: int = Field(gt=0, le=100_000_000_000)
    corrected_cents: int = Field(gt=0, le=100_000_000_000)

@app.post("/api/v1/transactions/correct-rounding", dependencies=[Depends(device_auth)])
def correct_rounding(item: AmountCorrection):
    # A narrowly scoped legacy repair for amounts formerly truncated from
    # floating point: only one-cent discrepancies from auto-captured sources.
    # A retry is idempotent. Never silently modify manually reviewed records.
    if item.corrected_cents != item.old_cents + 1:
        raise HTTPException(status_code=422, detail="Only one-cent rounding repairs allowed")
    with db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT id,amount_cents,source,review_status FROM transactions WHERE event_id=?",
                         (item.event_id,)).fetchone()
        if row is None:
            return {"ok": True, "not_found": True}
        if row["source"] not in ("WECHAT", "ALIPAY", "BANK_SMS") or row["review_status"] not in ("unverified", "possible_duplicate"):
            raise HTTPException(status_code=409, detail="Transaction not eligible for automatic repair")
        if row["amount_cents"] == item.corrected_cents:
            return {"ok": True, "already_correct": True}
        if row["amount_cents"] != item.old_cents:
            raise HTTPException(status_code=409, detail="Amount changed since capture")
        db.execute("UPDATE transactions SET amount_cents=? WHERE id=?", (item.corrected_cents,row["id"]))
    return {"ok": True, "corrected": True}

from sync_v2 import (
    router as sync_router,
    changes as sync_changes,
    push as sync_push,
    subscriptions_pull as sync_subscriptions_pull,
    subscriptions_push as sync_subscriptions_push,
)
sync_router.add_api_route("/changes",sync_changes,methods=["GET"],dependencies=[Depends(device_auth)])
sync_router.add_api_route("/push",sync_push,methods=["POST"],dependencies=[Depends(device_auth)])
sync_router.add_api_route("/subscriptions",sync_subscriptions_pull,methods=["GET"],dependencies=[Depends(device_auth)])
sync_router.add_api_route("/subscriptions/push",sync_subscriptions_push,methods=["POST"],dependencies=[Depends(device_auth)])
app.include_router(sync_router)

from catalog_sync import (
    router as catalog_router,
    catalog_pull,
    catalog_push,
)
catalog_router.add_api_route("/catalog", catalog_pull, methods=["GET"], dependencies=[Depends(device_auth)])
catalog_router.add_api_route("/catalog/push", catalog_push, methods=["POST"], dependencies=[Depends(device_auth)])
app.include_router(catalog_router)

@app.get("/api/v1/transactions", dependencies=[Depends(admin_auth)])
def transactions(date_from: str | None = None, date_to: str | None = None,
                 category: str | None = None, merchant: str | None = None,
                 direction: str | None = None, amount_min: str | None = None,
                 amount_max: str | None = None,
                 tags: list[str] | None = Query(None), limit: str | None = None,
                 cursor: str | None = None, before_ms: str | None = None):
    """List ledger records. Parameters and semantics match the MCP
    ``list_transactions`` tool; both call transaction_query. ``tags`` is a
    repeated query parameter (``?tags=旅行&tags=出差``) and requires the row
    to carry every supplied tag (AND)."""
    from transaction_query import QueryValidationError, execute_transaction_query, parse_transaction_query
    try:
        query = parse_transaction_query(
            date_from=date_from, date_to=date_to, category=category,
            merchant=merchant, direction=direction, amount_min=amount_min,
            amount_max=amount_max, tags=tags, limit=limit, cursor=cursor,
            before_ms=before_ms)
    except QueryValidationError as exc:
        raise HTTPException(422, str(exc))
    with db_connection() as db:
        return execute_transaction_query(db, query)

@app.get("/api/v1/summary", dependencies=[Depends(admin_auth)])
def summary(start_ms: int = Query(...), end_ms: int = Query(...)):
    """Per-category totals for one interval, grouped by stored category.

    Each group keeps its own numbers and gains ``parent_id`` (null at top
    level), so a client can roll up a parent as parent row + child rows. The
    server never folds children into the parent, matching the Android stats
    and leaving existing reconciliation callers unchanged.
    """
    if end_ms <= start_ms:
        raise HTTPException(422, "End must be later than start")
    with db_connection() as db:
        rows = db.execute(f"""SELECT currency,direction,category,COUNT(*) AS tx_count,
                  SUM(amount_cents) AS total_cents FROM transactions
                  WHERE timestamp_ms>=? AND timestamp_ms<?
                  AND {ACTUAL_LEDGER_ROW}
                  GROUP BY currency,direction,category ORDER BY currency,direction,category""",
                  (start_ms,end_ms)).fetchall()
        parents = {row["id"]: row["parent_id"]
                   for row in db.execute("SELECT id,parent_id FROM categories")}
    # Different currencies must never be added together without an FX rate.
    return {"start_ms":start_ms,"end_ms":end_ms,
            "groups":[{**dict(r), "parent_id":parents.get(r["category"])}
                      for r in rows]}

# Extensions registered after core data API.
from features import attach as attach_features
attach_features(app, __import__(__name__))

from wallos_ledger import router as wallos_ledger_router
app.include_router(wallos_ledger_router)
from integration import router as integration_router
app.include_router(integration_router)

# The MCP surface requires the same administrator token and runs a read-only-by-default toolset.
from contextlib import asynccontextmanager
from fastapi import Request
from mcp_service import MAX_MCP_REQUEST_BYTES, mcp
# Same limit as the FastMCP transport; the middleware must not be stricter.
MCP_MAX_BODY_BYTES = MAX_MCP_REQUEST_BYTES
from mcp_access import (
    InvalidMCPCall, required_scope, include_read_details, current_scope,
    token_identity,
)
from oauth_support import router as oauth_router, access_identity
from config import PUBLIC_HOST
from starlette.concurrency import run_in_threadpool
from request_limits import read_bounded_body, replay_body, LimitOAuthRequests
app.include_router(oauth_router)
app.add_middleware(LimitOAuthRequests)

@asynccontextmanager
async def finance_lifespan(application):
    with db_connection():
        pass
    # The backup worker uses this independent lock to wait for a full
    # subscription operation without blocking writes to the Finance ledger.
    DB.with_suffix(".subscription-operations.sqlite3").touch(mode=0o600, exist_ok=True)
    async with mcp.session_manager.run():
        yield

app.router.lifespan_context = finance_lifespan

@app.middleware("http")
async def record_device_sync(request: Request, call_next):
    response = await call_next(request)
    if (
        response.status_code in (200, 201)
        and request.url.path in DEVICE_SYNC_PATHS
        and request.headers.get("x-device-token")
        and is_device_user_agent(request.headers.get("user-agent"))
    ):
        record_device_seen(request.headers.get("user-agent"))
    return response

_mcp_app = mcp.streamable_http_app()


def _mcp_token_id(token: str, admin_ok: bool) -> str:
    """Opaque, stable identifier for the audit trail; never the token itself."""
    kind = "admin" if admin_ok else "oauth"
    return kind + ":" + hashlib.sha256(token.encode("utf-8")).hexdigest()[:16]


def _mcp_call_succeeded(status: int, body: bytes) -> bool:
    """Read the JSON-RPC envelope just far enough to classify one tool call."""
    if status >= 400:
        return False
    try:
        payload = json.loads(body)
    except (ValueError, TypeError):
        return True
    if not isinstance(payload, dict):
        return True
    if payload.get("error"):
        return False
    result = payload.get("result")
    if not isinstance(result, dict):
        return True
    if result.get("isError"):
        return False
    content = result.get("content")
    if isinstance(content, list) and content and isinstance(content[0], dict):
        text = content[0].get("text")
        if isinstance(text, str):
            try:
                tool_body = json.loads(text)
            except ValueError:
                tool_body = None
            if isinstance(tool_body, dict) and tool_body.get("error"):
                return False
    return True


def _audit_mcp_call(tool: str, request_scope: str, success: bool,
                    duration_ms: int, token_id: str) -> None:
    """Best-effort audit write; a failure here must not affect the tool call."""
    import mcp_audit
    try:
        with db_connection() as db:
            mcp_audit.record(db, tool=tool, scope=request_scope, success=success,
                             duration_ms=duration_ms, token_id=token_id)
    except Exception:
        logging.getLogger(__name__).warning(
            "MCP audit write failed; the tool call is unaffected", exc_info=True)


async def mcp_authentication(scope, receive, send):
    """Authorize and audit every HTTP request that reaches the MCP mount."""
    started = time.monotonic()
    request = Request(scope, receive)
    hosts = request.headers.getlist("host")
    host, separator, port = (hosts[0].lower() if len(hosts) == 1 else "").partition(":")
    if host not in {PUBLIC_HOST, "localhost", "127.0.0.1", "finance-api"} or (
        separator and (not port.isascii() or not port.isdecimal() or len(port) > 5 or not 0 < int(port) < 65536)
    ):
        return await JSONResponse({"detail": "Invalid Host"}, status_code=421)(scope, receive, send)
    header = request.headers.get("authorization", "")
    scheme, _, token = header.partition(" ")
    if scheme.lower() != "bearer":
        token = ""
    admin_ok = bool(ADMIN_TOKEN and token and hmac.compare_digest(ADMIN_TOKEN.encode(), token.encode()))
    identity = (await run_in_threadpool(access_identity, token)
                if token and not admin_ok else None)
    scopes = identity[0] if identity is not None else None
    if not admin_ok and identity is None:
        return await JSONResponse(
            {"detail": "OAuth authorization required"}, status_code=401,
            headers={"WWW-Authenticate": f'Bearer resource_metadata="{PUBLIC_BASE}/.well-known/oauth-protected-resource"'},
        )(scope, receive, send)

    # Tools such as get_bookkeeping_context report the scope this request was
    # authorized under ("admin" for the local administrator token).
    request_scope = "admin" if admin_ok else " ".join(sorted(scopes or ()))
    token_id = _mcp_token_id(token, admin_ok)
    tool_name = None

    if request.method == "POST":
        try:
            body = await read_bounded_body(request, MCP_MAX_BODY_BYTES)
        except HTTPException as exc:
            return await JSONResponse({"detail": exc.detail}, status_code=exc.status_code)(scope, receive, send)
        try:
            payload = json.loads(body)
        except (ValueError, TypeError):
            payload = None
        if isinstance(payload, dict) and payload.get("method") == "tools/call":
            params = payload.get("params")
            if isinstance(params, dict) and isinstance(params.get("name"), str):
                tool_name = params["name"]
        if not admin_ok:
            try:
                tool_scope = required_scope(payload)
            except (ValueError, TypeError):
                return await JSONResponse({"detail": "Invalid MCP request"}, status_code=400)(scope, receive, send)
            if tool_scope is not None and tool_scope not in scopes:
                return await JSONResponse(
                    {"detail": f"{tool_scope} scope required"}, status_code=403,
                )(scope, receive, send)
        receive = replay_body(body, receive)

    context = include_read_details.set(admin_ok or bool(scopes and "finance:read" in scopes))
    scope_context = current_scope.set(request_scope)
    identity_context = token_identity.set(
        "admin" if admin_ok else (identity[1] if identity is not None else ""))
    captured = bytearray()
    status = {"code": 200}

    async def capture(message):
        if message["type"] == "http.response.start":
            status["code"] = message["status"]
        elif message["type"] == "http.response.body" and len(captured) < 262144:
            captured.extend(message.get("body", b"")[:262144 - len(captured)])
        await send(message)

    success = False
    try:
        await _mcp_app(scope, receive, capture)
        if tool_name is not None:
            success = _mcp_call_succeeded(status["code"], bytes(captured))
    finally:
        current_scope.reset(scope_context)
        include_read_details.reset(context)
        token_identity.reset(identity_context)
        if tool_name is not None:
            _audit_mcp_call(tool_name, request_scope, success,
                            int((time.monotonic() - started) * 1000), token_id)


app.mount("/mcp", mcp_authentication)

from fastapi.responses import RedirectResponse
@app.get("/", include_in_schema=False)
def finance_dashboard():
    # One portal: Wallos native subscription pages plus the integrated
    # daily transaction page under the same Wallos login.
    return RedirectResponse("/finance/wallos/expenses.php",status_code=302)


@app.get("/ledger-tools", include_in_schema=False)
def ledger_tools():
    return FileResponse(Path(__file__).with_name("dashboard.html"), headers={
        "Cache-Control":"no-store",
        "Content-Security-Policy":"default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'",
    })
