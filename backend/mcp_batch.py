"""Atomic, idempotent MCP batch writes.

``create_transactions`` and ``update_transactions`` accept an array of items
and a caller-supplied ``request_id``. The whole batch runs in one SQLite
transaction: if any item fails validation or writing, nothing is persisted.
Replaying the same ``request_id`` returns the stored response instead of
writing a second copy.

Validation is not reimplemented here. Creates go through the same ``NewEntry``
+ ``check_new`` rules as ``POST /api/v1/wallos-ledger/manual``; updates go
through the same ``Edit`` + ``prepare_edit`` rules as
``PATCH /api/v1/wallos-ledger/integration/transaction/{id}``.
"""
from __future__ import annotations

import hashlib
import json
import re
import sqlite3
import time
import uuid

from fastapi import HTTPException
from pydantic import ValidationError

from integration import Edit, apply_edit, prepare_edit
from ledger_catalog import (CatalogError, normalize_tag_names,
                            tag_identity, update_transaction_tags)
from mcp_contract import ErrorCode, fail, http_error_code
from wallos_ledger import NewEntry, add_manual_in, check_new, require_writable_category

MAX_BATCH_ITEMS = 100
_REQUEST_ID = re.compile(r"^[A-Za-z0-9._:-]{8,128}$")
_BATCH_NAMESPACE = uuid.uuid5(uuid.NAMESPACE_URL, "open-margin/mcp-batch")


class BatchValidationError(ValueError):
    """The batch envelope (request_id or items array) cannot be honored."""


def schema(db: sqlite3.Connection) -> None:
    db.execute("""CREATE TABLE IF NOT EXISTS mcp_batch_operations (
        request_id TEXT PRIMARY KEY,
        tool TEXT NOT NULL,
        request_fingerprint TEXT NOT NULL,
        response_json TEXT NOT NULL,
        created_at_ms INTEGER NOT NULL)""")
    # AC-20261206-13 adds undo metadata without rewriting stored responses.
    columns = {row[1] for row in db.execute("PRAGMA table_info(mcp_batch_operations)")}
    if "operation_id" not in columns:
        db.execute("ALTER TABLE mcp_batch_operations ADD COLUMN operation_id TEXT")
    # Pre-upgrade rows get the same deterministic id a new call would receive,
    # so an operation id returned by an old response stays resolvable.
    for row in db.execute("""SELECT request_id, tool FROM mcp_batch_operations
                             WHERE operation_id IS NULL OR operation_id=''""").fetchall():
        db.execute("UPDATE mcp_batch_operations SET operation_id=? WHERE request_id=?",
                   (operation_id_for(row[1], row[0]), row[0]))
    db.execute("""CREATE UNIQUE INDEX IF NOT EXISTS mcp_batch_operation_id
                  ON mcp_batch_operations(operation_id)""")


def _detail(exc: Exception) -> str:
    if isinstance(exc, HTTPException):
        return str(exc.detail)[:300]
    if isinstance(exc, ValidationError):
        first = exc.errors()[0]
        field = ".".join(str(part) for part in first["loc"])
        return f"{field}: {first['msg']}" if field else str(first["msg"])
    return str(exc)[:300]


def _item_uuid(request_id: str, index: int) -> uuid.UUID:
    return uuid.uuid5(_BATCH_NAMESPACE, f"{request_id}:{index}")


def operation_id_for(tool: str, request_id: str) -> str:
    """Stable operation id shared by new and pre-upgrade batch rows."""
    canonical = f"{tool}\n{request_id}".encode("utf-8")
    return "bop_" + hashlib.sha256(canonical).hexdigest()[:32]


def _principal() -> str:
    from mcp_access import token_identity
    return token_identity.get()


def _merge_undo_items(items: list[dict]) -> list[dict]:
    """One row updated twice in a batch keeps its first old and last new value."""
    merged: dict[int, dict] = {}
    order: list[int] = []
    for item in items:
        tx_id = item["id"]
        if tx_id not in merged:
            merged[tx_id] = {"id": tx_id, "old": dict(item["old"]),
                             "new": dict(item["new"])}
            order.append(tx_id)
        else:
            for field, value in item["old"].items():
                merged[tx_id]["old"].setdefault(field, value)
            merged[tx_id]["new"].update(item["new"])
    return [merged[tx_id] for tx_id in order]


def _fingerprint(tool: str, items: list) -> str:
    canonical = json.dumps({"tool": tool, "items": items}, sort_keys=True,
                           separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _validate_envelope(request_id, items) -> None:
    if not isinstance(request_id, str) or not _REQUEST_ID.fullmatch(request_id):
        raise BatchValidationError(
            "request_id must be 8-128 characters of A-Z a-z 0-9 . _ : -")
    if not isinstance(items, list) or not items:
        raise BatchValidationError("items must be a non-empty array")
    if len(items) > MAX_BATCH_ITEMS:
        raise BatchValidationError(f"items must contain at most {MAX_BATCH_ITEMS} entries")
    for index, item in enumerate(items):
        if not isinstance(item, dict):
            raise BatchValidationError(f"items[{index}] must be an object")


def _failed(request_id: str | None, tool: str, total: int, errors: dict[int, str],
            *, code: ErrorCode = "INVALID_ARGUMENT") -> dict:
    """Build a failure response that says plainly nothing was written."""
    items = []
    for index in range(total):
        if index in errors:
            items.append({"index": index, "ok": False, "written": False,
                          "error": errors[index]})
        else:
            items.append({"index": index, "ok": True, "written": False})
    message = ("Batch write failed; no records were written" if code == "INTERNAL_ERROR"
               else "Batch validation failed; no records were written")
    details = {
        "applied": False,
        "written": 0,
        "tool": tool,
        "items": items,
    }
    if request_id is not None:
        details["request_id"] = request_id
    return fail(code, message, details=details)


def batch_argument_failure(tool: str, arguments: dict, error: ValidationError) -> dict:
    """Use the batch receipt for malformed items rejected before tool dispatch."""
    item_errors: dict[int, list[str]] = {}
    argument_errors: dict[str, str] = {}
    for failure in error.errors(include_input=False, include_context=False, include_url=False):
        field, *location = failure["loc"]
        if field == "items" and location and isinstance(location[0], int):
            index, *path = location
            item_field = ".".join(map(str, path))
            message = f"{item_field}: {failure['msg']}" if path else "Expected an object"
            item_errors.setdefault(index, []).append(message)
        else:
            argument_errors[str(field)] = failure["msg"]

    request_id = arguments.get("request_id")
    if not isinstance(request_id, str) or not _REQUEST_ID.fullmatch(request_id):
        request_id = None

    items = arguments.get("items")
    if item_errors and isinstance(items, str):
        # Indexed errors mean FastMCP already parsed this JSON array.
        items = json.loads(items)
    if item_errors and isinstance(items, list) and len(items) <= MAX_BATCH_ITEMS:
        receipt = _failed(request_id, tool, len(items),
                          {index: ". ".join(messages) for index, messages in item_errors.items()})
        if argument_errors:
            receipt["error"]["details"]["arguments"] = argument_errors
        return receipt

    field, message = next(iter(argument_errors.items()), ("items", f"At most {MAX_BATCH_ITEMS} items"))
    details = {"tool": tool, "applied": False, "written": 0, "arguments": argument_errors}
    if request_id is not None:
        details["request_id"] = request_id
    return fail("INVALID_ARGUMENT", message, field=field, details=details)


def _stored_response(row, tool: str, fingerprint: str) -> dict:
    if row["tool"] != tool:
        return fail("CONFLICT", "request_id was already used by a different tool",
                    details={"request_id": row["request_id"]})
    if row["request_fingerprint"] != fingerprint:
        return fail("CONFLICT", "request_id was already used with different items",
                    details={"request_id": row["request_id"]})
    response = json.loads(row["response_json"])
    response["idempotent_replay"] = True
    response.setdefault("operation_id", row["operation_id"])
    return response


def _store(db, request_id: str, tool: str, fingerprint: str, response: dict,
           *, operation_id: str | None = None) -> None:
    # Tools that are not undoable (tag_transactions) still get a stable batch
    # identity so the column stays unique and a replay can echo it.
    operation_id = operation_id or operation_id_for(tool, request_id)
    db.execute("""INSERT INTO mcp_batch_operations
        (request_id,tool,request_fingerprint,response_json,created_at_ms,
         operation_id)
        VALUES(?,?,?,?,?,?)""",
        (request_id, tool, fingerprint,
         json.dumps(response, ensure_ascii=False), int(time.time() * 1000),
         operation_id))


def create_transactions(request_id: str, items: list[dict]) -> dict:
    """Create up to 100 manual entries as one all-or-nothing batch."""
    import app as core
    tool = "create_transactions"
    try:
        _validate_envelope(request_id, items)
    except BatchValidationError as exc:
        return fail("INVALID_ARGUMENT", str(exc), details={"request_id": request_id, "tool": tool})

    fingerprint = _fingerprint(tool, items)
    operation_id = operation_id_for(tool, request_id)
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        stored = db.execute("SELECT * FROM mcp_batch_operations WHERE request_id=?",
                            (request_id,)).fetchone()
        # A replay must win over current-state validation: the first response is
        # the contract even if the ledger changed since.
        if stored is not None:
            return _stored_response(stored, tool, fingerprint)

        entries: list[tuple[int, NewEntry, str]] = []
        errors: dict[int, str] = {}
        for index, item in enumerate(items):
            try:
                entry = NewEntry.model_validate({
                    **item, "idempotency_key": str(_item_uuid(request_id, index))})
                check_new(entry)
                require_writable_category(db, entry.category)
                entries.append((index, entry,
                                "wallos:manual:" + str(_item_uuid(request_id, index))))
            except (ValidationError, HTTPException) as exc:
                errors[index] = _detail(exc)
        if errors:
            return _failed(request_id, tool, len(items), errors)

        from sync_v2 import latest
        for index, _entry, event_id in entries:
            previous = latest(db, event_id)
            if previous is not None and previous["action"] == "delete":
                errors[index] = "This request refers to a deleted record"
        if errors:
            return _failed(request_id, tool, len(items), errors)

        results = []
        undo_items = []
        try:
            for index, entry, event_id in entries:
                outcome = add_manual_in(db, entry, event_id=event_id)
                results.append({"index": index, "ok": True, "written": True,
                                "id": outcome["id"], "created": outcome["created"]})
                undo_items.append({"id": outcome["id"], "event_id": event_id})
        except (HTTPException, sqlite3.Error) as exc:
            db.rollback()
            errors = {index: _detail(exc)}
            for later, _entry, _event_id in entries:
                if later > index:
                    errors.setdefault(later, "not applied because an earlier item failed")
            code = http_error_code(exc.status_code) if isinstance(exc, HTTPException) else "INTERNAL_ERROR"
            return _failed(request_id, tool, len(items), errors, code=code)

        response = {
            "ok": True, "applied": True, "written": len(results),
            "request_id": request_id, "tool": tool,
            "operation_id": operation_id,
            "items": results, "idempotent_replay": False,
        }
        import undo_operations
        undo_operations.register(db, operation_id=operation_id,
                                 kind="batch_create", principal=_principal(),
                                 state={"items": undo_items})
        _store(db, request_id, tool, fingerprint, response,
               operation_id=operation_id)
        return response


def update_transactions(request_id: str, items: list[dict]) -> dict:
    """Update up to 100 ledger entries as one all-or-nothing batch."""
    import app as core
    tool = "update_transactions"
    try:
        _validate_envelope(request_id, items)
    except BatchValidationError as exc:
        return fail("INVALID_ARGUMENT", str(exc), details={"request_id": request_id, "tool": tool})

    fingerprint = _fingerprint(tool, items)
    operation_id = operation_id_for(tool, request_id)
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        stored = db.execute("SELECT * FROM mcp_batch_operations WHERE request_id=?",
                            (request_id,)).fetchone()
        # Replay first: the stored response is the contract even if a row has
        # been edited or deleted since the original batch.
        if stored is not None:
            return _stored_response(stored, tool, fingerprint)

        updates: list[tuple[int, int, Edit]] = []
        errors: dict[int, str] = {}
        for index, item in enumerate(items):
            try:
                payload = dict(item)
                tx_id = payload.pop("id", None)
                if not isinstance(tx_id, int) or isinstance(tx_id, bool) or tx_id <= 0:
                    raise BatchValidationError(f"items[{index}].id must be a positive integer")
                updates.append((index, tx_id, Edit.model_validate(payload)))
            except (BatchValidationError, ValidationError) as exc:
                errors[index] = _detail(exc)
        if errors:
            return _failed(request_id, tool, len(items), errors)

        # Read-only pass: report every invalid item at once, before any write.
        for index, tx_id, edit in updates:
            try:
                prepare_edit(db, tx_id, edit)
            except HTTPException as exc:
                errors[index] = _detail(exc)
        if errors:
            return _failed(request_id, tool, len(items), errors)

        results = []
        undo_items = []
        try:
            for index, tx_id, edit in updates:
                prepared = prepare_edit(db, tx_id, edit)
                changed = dict(prepared["changed"])
                old = {field: prepared["row"][field] for field in changed}
                apply_edit(db, tx_id, prepared)
                results.append({"index": index, "ok": True, "written": True,
                                "id": tx_id,
                                "changed_fields": list(prepared["changes"])})
                if changed:
                    undo_items.append({"id": tx_id, "old": old, "new": changed})
        except (HTTPException, sqlite3.Error) as exc:
            db.rollback()
            errors = {index: _detail(exc)}
            for later, _tx_id, _edit in updates:
                if later > index:
                    errors.setdefault(later, "not applied because an earlier item failed")
            code = http_error_code(exc.status_code) if isinstance(exc, HTTPException) else "INTERNAL_ERROR"
            return _failed(request_id, tool, len(items), errors, code=code)

        response = {
            "ok": True, "applied": True, "written": len(results),
            "request_id": request_id, "tool": tool,
            "operation_id": operation_id,
            "items": results, "idempotent_replay": False,
        }
        import undo_operations
        undo_operations.register(db, operation_id=operation_id,
                                 kind="batch_update", principal=_principal(),
                                 state={"items": _merge_undo_items(undo_items)})
        _store(db, request_id, tool, fingerprint, response,
               operation_id=operation_id)
        return response


def _tag_item(item: dict, index: int) -> tuple[int, list[str], list[str]]:
    """Validate one tag-batch item; returns (tx_id, additions, removals)."""
    payload = dict(item)
    tx_id = payload.pop("id", None)
    if not isinstance(tx_id, int) or isinstance(tx_id, bool) or tx_id <= 0:
        raise BatchValidationError(f"items[{index}].id must be a positive integer")
    add_raw = payload.pop("add_tags", None)
    remove_raw = payload.pop("remove_tags", None)
    if payload:
        raise BatchValidationError(
            f"items[{index}] has unknown fields: {', '.join(sorted(payload))}")
    try:
        additions = ([] if add_raw is None
                     else normalize_tag_names(add_raw, f"items[{index}].add_tags"))
        removals = ([] if remove_raw is None
                    else normalize_tag_names(remove_raw, f"items[{index}].remove_tags"))
    except CatalogError as exc:
        raise BatchValidationError(f"items[{index}]: {exc}") from None
    if not additions and not removals:
        raise BatchValidationError(
            f"items[{index}] requires add_tags or remove_tags")
    overlap = ({tag_identity(name) for name in additions}
               & {tag_identity(name) for name in removals})
    if overlap:
        raise BatchValidationError(
            f"items[{index}] adds and removes the same tag: {sorted(overlap)[0]}")
    return tx_id, additions, removals


def tag_transactions(request_id: str, items: list[dict]) -> dict:
    """Attach/detach tags on up to 100 ledger rows as one atomic batch."""
    import app as core
    tool = "tag_transactions"
    try:
        _validate_envelope(request_id, items)
    except BatchValidationError as exc:
        return fail("INVALID_ARGUMENT", str(exc), details={"request_id": request_id, "tool": tool})

    fingerprint = _fingerprint(tool, items)
    with core.db_connection() as db:
        db.execute("BEGIN IMMEDIATE")
        stored = db.execute("SELECT * FROM mcp_batch_operations WHERE request_id=?",
                            (request_id,)).fetchone()
        # A replay returns the first response even if the tags changed since.
        if stored is not None:
            return _stored_response(stored, tool, fingerprint)

        updates: list[tuple[int, int, list[str], list[str]]] = []
        errors: dict[int, str] = {}
        for index, item in enumerate(items):
            try:
                tx_id, additions, removals = _tag_item(item, index)
                if db.execute("SELECT 1 FROM transactions WHERE id=?",
                              (tx_id,)).fetchone() is None:
                    raise BatchValidationError(
                        f"items[{index}]: transaction {tx_id} not found")
                updates.append((index, tx_id, additions, removals))
            except BatchValidationError as exc:
                errors[index] = _detail(exc)
        if errors:
            return _failed(request_id, tool, len(items), errors)

        results = []
        try:
            for index, tx_id, additions, removals in updates:
                outcome = update_transaction_tags(
                    db, tx_id, add_tags=additions, remove_tags=removals)
                results.append({"index": index, "ok": True,
                                "written": outcome["changed"], "id": tx_id,
                                "tags": outcome["tags"],
                                "added": outcome["added"],
                                "removed": outcome["removed"]})
        except (CatalogError, sqlite3.Error) as exc:
            db.rollback()
            errors = {index: _detail(exc)}
            for later, _tx_id, _add, _remove in updates:
                if later > index:
                    errors.setdefault(later, "not applied because an earlier item failed")
            code = "INVALID_ARGUMENT" if isinstance(exc, CatalogError) else "INTERNAL_ERROR"
            return _failed(request_id, tool, len(items), errors, code=code)

        response = {
            "ok": True, "applied": True,
            "written": sum(1 for item in results if item["written"]),
            "request_id": request_id, "tool": tool,
            "items": results, "idempotent_replay": False,
        }
        _store(db, request_id, tool, fingerprint, response)
        return response
