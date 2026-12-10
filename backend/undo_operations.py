"""Reversible MCP operations: batch writes, imports and deletions.

Every undoable operation stores the exact record ids it touched and, when a
write replaced existing values, the before/after images of the fields it
changed. Undo reads only those recorded ids; it never guesses from the current
ledger state. One operation is undone in a single SQLite transaction and a
second call with the same operation_id reports "already undone" without
touching the database again.

Ownership
---------
Each row records the OAuth client (or the local administrator) that created
the operation and the ledger identity at that moment. An OAuth client can undo
only its own operations; the local administrator may undo any operation on the
current ledger. Operations created before this table existed carry no owner:
only the local administrator can undo them.

Deleted records are snapshotted before the row is removed, so an undo restores
the same transaction id and the same fields. Re-inserting the row emits a new
``sync_journal`` upsert revision, which is newer than the delete tombstone;
clients that saw the deletion therefore converge back to the restored record.
"""
from __future__ import annotations

import json
import sqlite3
import time
import uuid

import ledger_catalog

KINDS = frozenset({"batch_create", "batch_update", "import", "delete"})
OWNER_PRINCIPALS = frozenset({"admin", "local-stdio"})
UPDATABLE_FIELDS = frozenset({"timestamp_ms", "amount_cents", "merchant",
                              "category", "event_time_needs_confirmation"})


class UndoConflict(ValueError):
    """The recorded operation no longer matches the ledger; nothing is undone."""

    def __init__(self, message: str, conflicts: list[dict] | None = None):
        super().__init__(message)
        self.conflicts = conflicts or []


def schema(db: sqlite3.Connection) -> None:
    db.execute("""CREATE TABLE IF NOT EXISTS undo_operations(
      operation_id TEXT PRIMARY KEY,
      kind TEXT NOT NULL,
      principal TEXT NOT NULL,
      ledger_id TEXT NOT NULL,
      created_at_ms INTEGER NOT NULL,
      undone_at_ms INTEGER,
      state_json TEXT NOT NULL DEFAULT '{}',
      undo_response_json TEXT)""")
    db.execute("""CREATE INDEX IF NOT EXISTS undo_operations_created
      ON undo_operations(created_at_ms)""")


def new_operation_id(prefix: str = "op") -> str:
    return f"{prefix}_{uuid.uuid4().hex}"


def ledger_id(db: sqlite3.Connection) -> str:
    row = db.execute(
        "SELECT value FROM ledger_settings WHERE key='sync_v2_server_id'").fetchone()
    return str(row[0]) if row is not None else ""


def register(db: sqlite3.Connection, *, operation_id: str, kind: str,
             principal: str, created_at_ms: int | None = None,
             state: dict | None = None) -> None:
    """Record an operation in the caller's transaction."""
    db.execute("""INSERT INTO undo_operations
        (operation_id,kind,principal,ledger_id,created_at_ms,state_json)
        VALUES(?,?,?,?,?,?)""",
        (operation_id, kind, principal or "unknown", ledger_id(db),
         int(created_at_ms if created_at_ms is not None else time.time() * 1000),
         json.dumps(state or {}, ensure_ascii=False, separators=(",", ":"))))


def get(db: sqlite3.Connection, operation_id: str) -> dict | None:
    row = db.execute("SELECT * FROM undo_operations WHERE operation_id=?",
                     (operation_id,)).fetchone()
    if row is None:
        return None
    return {
        "operation_id": row["operation_id"],
        "kind": row["kind"],
        "principal": row["principal"],
        "ledger_id": row["ledger_id"],
        "created_at_ms": row["created_at_ms"],
        "undone_at_ms": row["undone_at_ms"],
        "state": json.loads(row["state_json"] or "{}"),
        "undo_response_json": row["undo_response_json"],
        "legacy": False,
    }


def _mark_undone(db: sqlite3.Connection, operation_id: str, response: dict,
                 *, legacy_kind: str | None = None, principal: str = "") -> None:
    payload = json.dumps(response, ensure_ascii=False)
    if legacy_kind is None:
        db.execute("""UPDATE undo_operations SET undone_at_ms=?, undo_response_json=?
                      WHERE operation_id=?""",
                   (int(time.time() * 1000), payload, operation_id))
        return
    # A pre-upgrade operation had no undo row; record the undo now so a replay
    # is answered from the stored result instead of writing a second time.
    db.execute("""INSERT INTO undo_operations
        (operation_id,kind,principal,ledger_id,created_at_ms,undone_at_ms,
         state_json,undo_response_json) VALUES(?,?,?,?,?,?,'{}',?)""",
        (operation_id, legacy_kind, principal or "unknown", ledger_id(db),
         int(time.time() * 1000), int(time.time() * 1000), payload))


def snapshot_delete(db: sqlite3.Connection, tx_id: int) -> dict:
    """Capture everything ``delete_record`` removes, before it removes it."""
    row = db.execute("SELECT * FROM transactions WHERE id=?", (tx_id,)).fetchone()
    if row is None:
        raise ValueError("Transaction not found")
    splits = [dict(item) for item in db.execute(
        "SELECT category,amount_cents FROM transaction_splits WHERE transaction_id=?",
        (tx_id,))]
    links = [dict(item) for item in db.execute(
        """SELECT sub_id,cycle_key,linked_by,created_at FROM tx_subscription_links
           WHERE tx_id=?""", (tx_id,))]
    tags = [item[0] for item in db.execute(
        """SELECT tags.name FROM transaction_tags
           JOIN tags ON tags.id=transaction_tags.tag_id
           WHERE transaction_tags.tx_id=? ORDER BY tags.name""", (tx_id,))]
    return {"transaction": dict(row), "splits": splits, "links": links, "tags": tags}


def _authorize(record: dict, principal: str) -> str | None:
    owner = record.get("principal")
    if not owner:
        if principal not in OWNER_PRINCIPALS:
            return ("this operation predates ownership tracking; only the local "
                    "administrator can undo it")
        return None
    if principal in OWNER_PRINCIPALS:
        return None
    if principal != owner:
        return "operation belongs to a different MCP client"
    return None


def _load(db: sqlite3.Connection, operation_id: str) -> dict | None:
    record = get(db, operation_id)
    if record is not None:
        if record["kind"] == "import":
            # The undo row marks ownership and replay state; the exact record
            # ids live in the existing import operation tables.
            import import_operations
            op = import_operations.get(db, operation_id)
            record["state"] = {"record_ids": [
                item["record_id"] for item in (op["records"] if op else [])
                if item["record_kind"] == "transaction"]}
        return record
    # Imports recorded before undo support: the import row and its record links
    # already exist, so the operation can still be undone by record id.
    import import_operations
    op = import_operations.get(db, operation_id)
    if op is not None:
        if op["kind"] != "transaction_import":
            return {"kind": op["kind"], "principal": None, "ledger_id": None,
                    "state": {}, "undone_at_ms": None,
                    "undo_response_json": None, "legacy": True,
                    "operation_id": operation_id, "unsupported": True}
        return {"operation_id": operation_id, "kind": "import", "principal": None,
                "ledger_id": None, "created_at_ms": op["created_at_ms"],
                "undone_at_ms": None, "undo_response_json": None,
                "state": {"record_ids": [item["record_id"] for item in op["records"]
                                         if item["record_kind"] == "transaction"]},
                "legacy": True}
    # Batch writes recorded before operation ids existed.
    batch = db.execute("SELECT * FROM mcp_batch_operations WHERE operation_id=?",
                       (operation_id,)).fetchone()
    if batch is not None:
        kind = ("batch_create" if batch["tool"] == "create_transactions"
                else "batch_update")
        return {"operation_id": operation_id, "kind": kind, "principal": None,
                "ledger_id": None, "created_at_ms": batch["created_at_ms"],
                "undone_at_ms": None, "undo_response_json": None,
                "state": None, "legacy": True, "batch": dict(batch)}
    return None


def _refuse_linked(db: sqlite3.Connection, tx_id: int) -> None:
    if db.execute("""SELECT 1 FROM refund_links
                     WHERE original_tx_id=? OR refund_tx_id=? LIMIT 1""",
                  (tx_id, tx_id)).fetchone():
        raise UndoConflict(f"transaction {tx_id} is linked to a refund; "
                           "unlink it before undoing this operation")
    if db.execute("SELECT 1 FROM statement_rows WHERE matched_tx_id=? LIMIT 1",
                  (tx_id,)).fetchone():
        raise UndoConflict(f"transaction {tx_id} is matched to a bank statement; "
                           "unmatch it before undoing this operation")


def _delete_row(db: sqlite3.Connection, tx_id: int) -> str:
    event_id = db.execute("SELECT event_id FROM transactions WHERE id=?",
                          (tx_id,)).fetchone()[0]
    db.execute("DELETE FROM tx_subscription_links WHERE tx_id=?", (tx_id,))
    db.execute("DELETE FROM transaction_splits WHERE transaction_id=?", (tx_id,))
    db.execute("DELETE FROM transaction_tags WHERE tx_id=?", (tx_id,))
    db.execute("DELETE FROM transactions WHERE id=?", (tx_id,))
    return event_id


def _remove_recorded_ids(db: sqlite3.Connection, record_ids: list[int]) -> dict:
    removed = skipped = 0
    items = []
    for tx_id in record_ids:
        row = db.execute("SELECT id,event_id FROM transactions WHERE id=?",
                         (tx_id,)).fetchone()
        if row is None:
            skipped += 1
            items.append({"id": tx_id, "removed": False, "reason": "already absent"})
            continue
        _refuse_linked(db, tx_id)
        event_id = _delete_row(db, tx_id)
        removed += 1
        items.append({"id": tx_id, "event_id": event_id, "removed": True})
    return {"removed": removed, "skipped": skipped, "items": items}


def _undo_batch_create(db: sqlite3.Connection, record: dict) -> dict:
    if record["state"] is None:
        stored = json.loads(record["batch"]["response_json"])
        ids = [item["id"] for item in stored.get("items", [])
               if item.get("written") and item.get("id") is not None]
    else:
        ids = [item["id"] for item in record["state"].get("items", [])]
    return _remove_recorded_ids(db, ids)


def _undo_batch_update(db: sqlite3.Connection, record: dict) -> dict:
    state = record["state"]
    if not state or not state.get("items"):
        raise UndoConflict(
            "this update batch predates undo support; its pre-operation values "
            "were not recorded, so it cannot be undone without guessing")
    conflicts = []
    for item in state["items"]:
        tx_id = item["id"]
        row = db.execute("SELECT * FROM transactions WHERE id=?", (tx_id,)).fetchone()
        if row is None:
            conflicts.append({"id": tx_id, "reason": "transaction no longer exists"})
            continue
        for field, expected in item["new"].items():
            if field not in UPDATABLE_FIELDS:
                conflicts.append({"id": tx_id, "field": field, "reason": "unsupported field"})
            elif row[field] != expected:
                conflicts.append({"id": tx_id, "field": field,
                                  "current": row[field], "expected": expected})
        old = item["old"]
        if ("category" in old
                and ledger_catalog.find_category(db, old["category"]) is None):
            # prepare_edit only stores live category keys; restoring a key that
            # was deleted after the batch would resurrect an unresolvable one.
            conflicts.append({"id": tx_id, "field": "category",
                              "reason": "the pre-operation category no longer exists"})
        if old.get("category") == "TRANSFER" and db.execute(
                """SELECT 1 FROM refund_links
                   WHERE original_tx_id=? OR refund_tx_id=? LIMIT 1""",
                (tx_id, tx_id)).fetchone():
            # prepare_edit rejects reclassifying a refund-linked transaction as
            # TRANSFER; restoring the old category must obey the same rule.
            conflicts.append({"id": tx_id, "field": "category",
                              "reason": "a refund is linked; cannot restore TRANSFER"})
        if "amount_cents" in old:
            # The same refund invariants prepare_edit enforces must hold for
            # the restored amount: a refund linked after the batch must not
            # end up larger than the expense it belongs to.
            linked = db.execute(
                """SELECT COALESCE(SUM(amount_cents),0) FROM refund_links
                   WHERE original_tx_id=?""", (tx_id,)).fetchone()[0]
            if linked > old["amount_cents"]:
                conflicts.append({"id": tx_id, "field": "amount_cents",
                                  "reason": "linked refunds exceed the pre-operation amount"})
            refund = db.execute(
                "SELECT amount_cents FROM refund_links WHERE refund_tx_id=?",
                (tx_id,)).fetchone()
            if refund is not None and refund[0] != old["amount_cents"]:
                conflicts.append({"id": tx_id, "field": "amount_cents",
                                  "reason": "linked refund amount differs from the "
                                            "pre-operation income amount"})
    if conflicts:
        raise UndoConflict(
            "the ledger changed after this batch update; nothing was undone",
            conflicts[:50])
    restored = 0
    for item in state["items"]:
        tx_id = item["id"]
        old = {field: value for field, value in item["old"].items()
               if field in UPDATABLE_FIELDS}
        if not old:
            continue
        assignments = ",".join(f"{field}=?" for field in old)
        db.execute(f"UPDATE transactions SET {assignments} WHERE id=?",
                   (*old.values(), tx_id))
        for field, value in old.items():
            db.execute("""INSERT INTO transaction_edits(tx_id,field,old_value,new_value)
                          VALUES(?,?,?,?)""",
                       (tx_id, field, str(item["new"][field]), str(value)))
        restored += 1
    return {"restored": restored, "items": state["items"]}


def _undo_import(db: sqlite3.Connection, record: dict) -> dict:
    return _remove_recorded_ids(db, record["state"].get("record_ids", []))


def _undo_delete(db: sqlite3.Connection, record: dict) -> dict:
    state = record["state"]
    tx = state["transaction"]
    event_id = tx["event_id"]
    if db.execute("SELECT 1 FROM transactions WHERE event_id=?", (event_id,)).fetchone():
        raise UndoConflict(
            "an active transaction already uses this event_id; the deleted "
            "record cannot be restored without overwriting it")
    if db.execute("SELECT 1 FROM transactions WHERE id=?", (tx["id"],)).fetchone():
        raise UndoConflict("the recorded transaction id is already in use")
    columns = [column["name"] for column in db.execute("PRAGMA table_info(transactions)")
               if column["name"] in tx]
    placeholders = ",".join("?" for _ in columns)
    db.execute(f"INSERT INTO transactions({','.join(columns)}) VALUES({placeholders})",
               tuple(tx[column] for column in columns))
    for split in state.get("splits", []):
        db.execute("""INSERT INTO transaction_splits(transaction_id,category,amount_cents)
                      VALUES(?,?,?)""",
                   (tx["id"], split["category"], split["amount_cents"]))
    for link in state.get("links", []):
        if db.execute("""SELECT 1 FROM tx_subscription_links
                         WHERE sub_id=? AND cycle_key=?""",
                      (link["sub_id"], link["cycle_key"])).fetchone():
            raise UndoConflict(
                "a subscription link now uses the recorded billing cycle; "
                "undoing this deletion would overwrite it")
    for link in state.get("links", []):
        db.execute("""INSERT INTO tx_subscription_links
                      (tx_id,sub_id,cycle_key,linked_by,created_at)
                      VALUES(?,?,?,?,?)""",
                   (tx["id"], link["sub_id"], link["cycle_key"],
                    link.get("linked_by", "user"), link.get("created_at")))
    restored_tags, skipped_tags = [], []
    for name in state.get("tags", []):
        tag = ledger_catalog.find_tag(db, name)
        if tag is None:
            skipped_tags.append(name)
        else:
            db.execute("INSERT OR IGNORE INTO transaction_tags(tx_id,tag_id) VALUES(?,?)",
                       (tx["id"], tag["id"]))
            restored_tags.append(tag["name"])
    latest = db.execute("""SELECT revision,action FROM sync_journal
                           WHERE event_id=? ORDER BY revision DESC LIMIT 1""",
                        (event_id,)).fetchone()
    return {"restored": True, "tx_id": tx["id"], "event_id": event_id,
            "sync": {"revision": latest["revision"], "action": latest["action"]},
            "tags_restored": restored_tags, "tags_skipped": skipped_tags}


_HANDLERS = {
    "batch_create": _undo_batch_create,
    "batch_update": _undo_batch_update,
    "import": _undo_import,
    "delete": _undo_delete,
}


_PUBLIC_ITEM_KEYS = ("id", "removed", "skipped", "reason")
_PUBLIC_CONFLICT_KEYS = ("id", "field", "reason")


def _redact(response: dict) -> dict:
    """Drop stored/current field values for tokens without finance:read."""
    from mcp_access import include_read_details

    if include_read_details.get():
        return response
    public = dict(response)
    if "items" in public:
        items = []
        for item in public["items"] or []:
            if "old" in item or "new" in item:
                items.append({"id": item.get("id"),
                              "changed_fields": sorted((item.get("old") or {}).keys())})
            else:
                items.append({key: item[key] for key in _PUBLIC_ITEM_KEYS
                              if key in item})
        public["items"] = items
    if "conflicts" in public:
        public["conflicts"] = [
            {key: item[key] for key in _PUBLIC_CONFLICT_KEYS if key in item}
            for item in public["conflicts"] or []]
    public.pop("tags_restored", None)
    public.pop("tags_skipped", None)
    return public


def _undo_in(db: sqlite3.Connection, operation_id: str, principal: str) -> dict:
    from mcp_contract import fail

    record = _load(db, operation_id)
    if record is None:
        return fail("NOT_FOUND", "operation not found",
                    details={"undone": False, "operation_id": operation_id})
    details = {"undone": False, "operation_id": operation_id, "kind": record["kind"]}
    if record.get("unsupported") or record["kind"] not in KINDS:
        return fail("INVALID_ARGUMENT", f"{record['kind']} operations cannot be undone", details=details)
    denied = _authorize(record, principal)
    if denied:
        return fail("PERMISSION_DENIED", denied, details=details)
    if record.get("undone_at_ms"):
        response = json.loads(record.get("undo_response_json") or "{}")
        response.update({"undone": False, "already_undone": True})
        return response
    if record.get("ledger_id") and record["ledger_id"] != ledger_id(db):
        return fail("CONFLICT", "operation belongs to a different ledger", details=details)
    result = _HANDLERS[record["kind"]](db, record)
    response = {"ok": True, "undone": True, "already_undone": False,
                "operation_id": operation_id, "kind": record["kind"], **result}
    _mark_undone(db, operation_id, response,
                 legacy_kind=(record["kind"] if record["legacy"] else None),
                 principal=principal)
    return response


def undo(operation_id: str) -> dict:
    """Undo one recorded operation in a single all-or-nothing transaction."""
    from fastapi import HTTPException

    import app as core
    from mcp_access import token_identity
    from mcp_contract import fail, http_error_code

    if not isinstance(operation_id, str) or not operation_id.strip():
        return fail("INVALID_ARGUMENT", "operation_id is required", details={"undone": False})
    try:
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return _redact(_undo_in(db, operation_id.strip(), token_identity.get()))
    except UndoConflict as exc:
        return fail("CONFLICT", str(exc),
                    details=_redact({"undone": False, "conflicts": exc.conflicts}))
    except (HTTPException, sqlite3.Error, ValueError) as exc:
        detail = getattr(exc, "detail", None)
        if isinstance(exc, HTTPException):
            code = http_error_code(exc.status_code)
        else:
            code = "INTERNAL_ERROR" if isinstance(exc, sqlite3.Error) else "INVALID_ARGUMENT"
        return fail(code, str(detail if detail is not None else exc)[:300],
                    details={"undone": False})
