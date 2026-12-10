"""Server-side catalog sync: snapshot pull and revisioned push.

Phase 1 of docs/CATALOG_SYNC_PLAN.md. The transaction endpoints in sync_v2.py
stay byte-compatible for <=1.49.4 clients; every field introduced here lives
only on the new /api/v2/sync/catalog routes.

The server is the single serialization point. Each operation runs in its own
BEGIN IMMEDIATE block, compares base_revision, performs a field-level
three-way merge, bumps the row revision through a trigger, and records the
mutation id. Tombstones are terminal for implicit writes; an explicit catalog
create may revive them.
"""
from __future__ import annotations

import hashlib
import json
import sqlite3
import time
from typing import Annotated

from fastapi import APIRouter, Header, HTTPException, Query
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

import ledger_catalog as lc
from ledger_categories import _has_active_children
from ledger_tags import _validate_tag_color

router = APIRouter(prefix="/api/v2/sync")

PROTOCOL = 1
MAX_OPERATIONS = 100
MAX_PAGE = 2000


class CategoryFields(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str | None = Field(default=None, min_length=1, max_length=45)
    icon_key: str | None = Field(default=None, max_length=64)
    # Tag-only optional decoration; rejected for category operations below.
    icon: str | None = Field(default=None, max_length=64)
    color_argb: int | None = Field(default=None, ge=-(2**31), le=2**32 - 1)
    parent_key: str | None = Field(default=None, min_length=1, max_length=45)
    hidden: bool | None = None

    @field_validator("color_argb")
    @classmethod
    def _not_bool(cls, value: int | None):
        if isinstance(value, bool):
            raise ValueError("color_argb must be an integer")
        return value


class Operation(BaseModel):
    model_config = ConfigDict(extra="forbid")

    mutation_id: str = Field(
        min_length=8, max_length=128, pattern=r"^[a-zA-Z0-9_.:-]+$"
    )
    entity: str = Field(pattern=r"^(category|tag)$")
    key: str = Field(min_length=1, max_length=45)
    action: str = Field(pattern=r"^(upsert|delete)$")
    base_revision: int = Field(default=0, ge=0)
    base: CategoryFields | None = None
    patch: CategoryFields | None = None
    create: CategoryFields | None = None
    reassign_to: str | None = Field(default=None, min_length=1, max_length=45)

    @model_validator(mode="after")
    def _protocol_shape(self):
        if self.action == "delete":
            return self
        if self.create is not None:
            if self.patch is not None:
                raise ValueError("create and patch are mutually exclusive")
            if self.base_revision != 0:
                raise ValueError("create requires base_revision=0")
            if not self.create.name:
                raise ValueError("create requires a name")
        elif self.base_revision > 0 and self.base is None:
            raise ValueError("base is required when base_revision > 0")
        if self.entity == "tag":
            fields = [self.base, self.patch]
            for value in fields:
                if value is None:
                    continue
                for name in ("icon_key", "parent_key", "hidden"):
                    if name in value.model_fields_set:
                        raise ValueError(f"tag operations do not support {name}")
        else:
            for value in (self.base, self.patch, self.create):
                if value is not None and "icon" in value.model_fields_set:
                    raise ValueError("category operations do not support icon")
        return self


class PushRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    protocol: int = PROTOCOL
    operations: list[Operation] = Field(
        default_factory=list, min_length=1, max_length=MAX_OPERATIONS
    )

    @field_validator("protocol")
    @classmethod
    def _protocol(cls, value: int):
        if value != PROTOCOL:
            raise ValueError(f"unsupported catalog protocol: {value}")
        return value


def _now_ms() -> int:
    return int(time.time() * 1000)


def _revision(db: sqlite3.Connection) -> int:
    row = db.execute(
        "SELECT value FROM ledger_settings WHERE key='catalog_revision'"
    ).fetchone()
    try:
        return int(row[0]) if row is not None else 1
    except (TypeError, ValueError):
        return 1


def _server_id(db: sqlite3.Connection) -> str:
    row = db.execute(
        "SELECT value FROM ledger_settings WHERE key='sync_v2_server_id'"
    ).fetchone()
    return row[0] if row is not None else ""


def _implicit_like(row) -> bool:
    return (
        row["created_by"] in ("transaction", "unknown")
        and row["icon_key"] is None
        and row["color_argb"] is None
    )


def _category_view(row) -> dict:
    return {
        "key": row["id"],
        "name": row["name"],
        "icon_key": row["icon_key"],
        "color_argb": row["color_argb"],
        "parent_key": row["parent_id"],
        "builtin": bool(row["is_builtin"]),
        "hidden": bool(row["is_hidden"]),
        "deleted_at_ms": row["deleted_at_ms"],
        "reassign_to": row["deleted_reassign_to"],
        "revision": int(row["revision"]),
        "created_by": row["created_by"],
        "implicit_like": _implicit_like(row),
    }


def _tag_view(row) -> dict:
    return {
        "key": row["key"] or row["name"],
        "name": row["name"],
        "color_argb": row["color_argb"],
        "icon": row["icon"] or "",
        "deleted_at_ms": row["deleted_at_ms"],
        "revision": int(row["revision"]),
        "created_by": row["created_by"],
    }


def _current(db: sqlite3.Connection, operation: Operation) -> dict | None:
    if operation.entity == "category":
        row = lc.category_row(db, operation.key.strip())
        return _category_view(row) if row is not None else None
    row = _tag_row(db, operation.key)
    return _tag_view(row) if row is not None else None


def _result(operation: Operation, status: str, revision: int,
            current: dict | None = None, **extra) -> dict:
    result = {
        "mutation_id": operation.mutation_id,
        "entity": operation.entity,
        "key": operation.key,
        "status": status,
        "revision": revision,
    }
    if current is not None:
        result["current"] = current
    result.update(extra)
    return result


def _operation_hash(operation: Operation, *, preserve_field_presence: bool = False) -> str:
    payload = operation.model_dump()
    if preserve_field_presence:
        for field in ("base", "patch", "create"):
            value = getattr(operation, field)
            if value is not None:
                payload[field] = value.model_dump(exclude_unset=True)
    canonical = json.dumps(
        payload, sort_keys=True, separators=(",", ":"),
        ensure_ascii=False,
    )
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _tag_row(db: sqlite3.Connection, raw_key: str):
    row = db.execute("SELECT * FROM tags WHERE key=?", (raw_key,)).fetchone()
    if row is not None:
        return row
    row = db.execute(
        "SELECT * FROM tags WHERE key='' AND name=? COLLATE NOCASE", (raw_key,)
    ).fetchone()
    if row is not None:
        return row
    return db.execute(
        """SELECT t.* FROM tag_aliases a JOIN tags t ON t.id=a.tag_id
           WHERE a.name_fold=? LIMIT 1""",
        (lc.catalog_name_fold(raw_key),),
    ).fetchone()


def _active_tag_name(db: sqlite3.Connection, name: str, exclude_id: int | None):
    fold = lc.catalog_name_fold(name)
    rows = db.execute(
        """SELECT * FROM tags
           WHERE deleted_at_ms IS NULL
             AND (name=? COLLATE NOCASE OR name_fold=? OR key=?)""",
        (name, fold, name),
    ).fetchall()
    for row in rows:
        if exclude_id is None or int(row["id"]) != int(exclude_id):
            return row
    return None


def _alias_conflict(db: sqlite3.Connection, name: str, exclude_id: int | None):
    row = db.execute(
        "SELECT tag_id FROM tag_aliases WHERE name_fold=?",
        (lc.catalog_name_fold(name),),
    ).fetchone()
    if row is None:
        return None
    if exclude_id is not None and int(row[0]) == int(exclude_id):
        return None
    return row


def _resolve_parent(db: sqlite3.Connection, raw: str | None,
                    self_key: str) -> str | None:
    if raw is None:
        return None
    parent = lc.find_category(db, raw)
    if parent is None:
        tombstone = lc.category_row(db, lc.normalize_category_key(raw))
        if tombstone is not None and tombstone["deleted_at_ms"] is not None:
            # A child whose parent was deleted on another device is promoted
            # to top level instead of being blocked forever.
            return None
        raise lc.CatalogError("parent category not found")
    if parent["id"] == self_key:
        raise lc.CatalogError("a category cannot be its own parent")
    if parent["parent_id"] is not None:
        raise lc.CatalogError("category hierarchy supports at most two levels")
    if parent["is_hidden"]:
        raise lc.CatalogError("a hidden category cannot be a parent")
    if self_key in lc.BUILTIN_CATEGORY_KEYS:
        raise lc.CatalogError("built-in categories must stay at the top level")
    if _has_active_children(db, self_key):
        raise lc.CatalogError("a category with children cannot become a child")
    return parent["id"]


def _assert_writable_name(db: sqlite3.Connection, name: str, self_key: str,
                          *, check_duplicate: bool = True,
                          allow_reserved: bool = False) -> str:
    fold = lc.catalog_name_fold(name)
    if not allow_reserved and (
        name in lc.BUILTIN_CATEGORY_KEYS or fold in lc.RESERVED_CATEGORY_FOLDS
    ):
        raise lc.CatalogError("built-in category keys are reserved")
    if check_duplicate:
        duplicate = db.execute(
            """SELECT id FROM categories
               WHERE deleted_at_ms IS NULL AND id<>?
                 AND (id=? OR name=? OR name_fold=?) LIMIT 1""",
            (self_key, name, name, fold),
        ).fetchone()
        if duplicate is not None:
            raise lc.CatalogError("a category with this name already exists")
    return fold


# ---------------------------------------------------------------------------
# Pull


def catalog_pull(
    category_after: str = Query(default="", max_length=45),
    tag_after: str = Query(default="", max_length=128),
    category_limit: int = Query(default=500, ge=1, le=MAX_PAGE),
    tag_limit: int = Query(default=500, ge=1, le=MAX_PAGE),
):
    import app as core

    with core.db_connection() as db:
        db.execute("BEGIN")
        categories = db.execute(
            """SELECT * FROM categories WHERE id>? ORDER BY id LIMIT ?""",
            (category_after, category_limit + 1),
        ).fetchall()
        tags = db.execute(
            """SELECT * FROM tags WHERE key>? ORDER BY key LIMIT ?""",
            (tag_after, tag_limit + 1),
        ).fetchall()
        return {
            "protocol": PROTOCOL,
            "server_id": _server_id(db),
            "catalog_revision": _revision(db),
            "generated_at_ms": _now_ms(),
            "categories": [
                _category_view(row) for row in categories[:category_limit]
            ],
            "tags": [_tag_view(row) for row in tags[:tag_limit]],
            "categories_has_more": len(categories) > category_limit,
            "tags_has_more": len(tags) > tag_limit,
        }


# ---------------------------------------------------------------------------
# Push


def catalog_push(
    body: PushRequest,
    x_openmargin_catalog_receipt: Annotated[str | None, Header()] = None,
):
    import app as core

    results: list[dict] = []
    with core.db_connection() as db:
        for operation in body.operations:
            fields_hash = _operation_hash(operation, preserve_field_presence=True)
            with db:
                # Reserve the writer lock before reading the revision, so a
                # concurrent push cannot apply against a stale snapshot.
                db.execute("BEGIN IMMEDIATE")
                prior = db.execute(
                    """SELECT entity,key,revision,request_hash,request_fields_hash,conflicts_json
                       FROM catalog_mutations WHERE mutation_id=?""",
                    (operation.mutation_id,),
                ).fetchone()
                if prior is not None:
                    hash_matches = (
                        prior["request_fields_hash"] == fields_hash
                        if prior["request_fields_hash"] is not None
                        else prior["request_hash"] == _operation_hash(operation)
                    )
                    same_target = prior["entity"] == operation.entity and prior["key"] == operation.key
                    if not same_target or not hash_matches:
                        detail = "Mutation ID was reused with a different operation"
                        if same_target and x_openmargin_catalog_receipt == "2":
                            return JSONResponse(status_code=409, content={
                                "detail": detail,
                                "results": results,
                                "failed": _result(operation, "conflict", int(prior["revision"]),
                                                  _current(db, operation)),
                            })
                        raise HTTPException(409, detail)
                    replay = _result(
                        operation, "replayed", int(prior["revision"]),
                        _current(db, operation),
                    )
                    if prior["conflicts_json"] is not None:
                        replay.update(status="conflict", replayed=True,
                                      conflicts=json.loads(prior["conflicts_json"]))
                    results.append(replay)
                    continue
                try:
                    result = (
                        _apply_category(db, operation)
                        if operation.entity == "category"
                        else _apply_tag(db, operation)
                    )
                except lc.CatalogError as exc:
                    raise HTTPException(422, str(exc)) from exc
                except sqlite3.IntegrityError as exc:
                    # Unique-key and hierarchy triggers raise IntegrityError;
                    # surface them as a validation error, not a 500.
                    raise HTTPException(422, str(exc)) from exc
                if result["status"] != "blocked":
                    db.execute(
                        """INSERT INTO catalog_mutations(
                             mutation_id,entity,key,revision,request_hash,
                             created_at_ms,request_fields_hash,conflicts_json)
                           VALUES(?,?,?,?,?,?,?,?)""",
                        (operation.mutation_id, operation.entity,
                         operation.key, int(result["revision"]), _operation_hash(operation),
                         _now_ms(), fields_hash,
                         json.dumps(result["conflicts"]) if result["status"] == "conflict" else None),
                    )
                results.append(result)
        return {"catalog_revision": _revision(db), "results": results}


def _apply_category(db: sqlite3.Connection, operation: Operation) -> dict:
    key = lc.normalize_category_key(operation.key)
    row = lc.category_row(db, key)
    if operation.action == "delete":
        return _delete_category(db, operation, key, row)
    if operation.create is not None:
        return _create_category(db, operation, key, row)
    if row is None:
        raise lc.CatalogError("category not found")
    if row["deleted_at_ms"] is not None:
        # Deletion is terminal for updates; only an explicit create revives.
        return _result(operation, "deleted", int(row["revision"]),
                       _category_view(row))
    patch = operation.patch
    if patch is None or not patch.model_fields_set:
        return _result(operation, "applied", int(row["revision"]),
                       _category_view(row))
    return _merge_category(db, operation, key, row)


def _create_category(db: sqlite3.Connection, operation: Operation, key: str,
                     row) -> dict:
    create = operation.create
    assert create is not None and create.name is not None
    if row is not None and row["deleted_at_ms"] is None and not _implicit_like(row):
        # The key already exists on the server: the client adopts this
        # definition. Do not validate the create payload as a rename.
        return _result(operation, "exists", int(row["revision"]),
                       _category_view(row))
    name = lc.normalize_category_key(create.name)
    implicit_completion = (
        row is not None
        and row["deleted_at_ms"] is None
        and _implicit_like(row)
        and name == row["name"]
    )
    fold = _assert_writable_name(
        db, name, key, allow_reserved=implicit_completion
    )
    parent = _resolve_parent(db, create.parent_key, key)
    if create.hidden and _has_active_children(db, key):
        raise lc.CatalogError("move or delete child categories first")
    stamp = _now_ms()

    if row is not None and row["deleted_at_ms"] is None:
        # An implicit definition (created by an old client's transaction) may
        # be completed by the first explicit catalog create without conflict.
        db.execute(
            """UPDATE categories SET name=?,name_fold=?,icon_key=?,color_argb=?,
                 parent_id=?,is_hidden=?,created_by='catalog',updated_at_ms=?
               WHERE id=?""",
            (name, fold, create.icon_key, create.color_argb, parent,
             int(bool(create.hidden)), stamp, key),
        )
    elif row is not None:
        # Tombstone: explicit create revives the key. The key namespace is
        # permanent; an implicit write can never reach this branch.
        db.execute(
            """UPDATE categories SET name=?,name_fold=?,icon_key=?,color_argb=?,
                 parent_id=?,is_hidden=?,deleted_at_ms=NULL,
                 deleted_reassign_to=NULL,created_by='catalog',updated_at_ms=?
               WHERE id=?""",
            (name, fold, create.icon_key, create.color_argb, parent,
             int(bool(create.hidden)), stamp, key),
        )
    else:
        if key in lc.BUILTIN_CATEGORY_KEYS or lc.catalog_name_fold(key) in lc.RESERVED_CATEGORY_FOLDS:
            raise lc.CatalogError("built-in category keys are reserved")
        db.execute(
            """INSERT INTO categories(id,name,parent_id,is_builtin,is_hidden,
                 icon_key,color_argb,updated_at_ms,name_fold,created_by,revision)
               VALUES(?,?,?,0,?,?,?,?,?,'catalog',1)""",
            (key, name, parent, int(bool(create.hidden)), create.icon_key,
             create.color_argb, stamp, fold),
        )
    row = lc.category_row(db, key)
    return _result(operation, "applied", int(row["revision"]),
                   _category_view(row))


def _merge_category(db: sqlite3.Connection, operation: Operation, key: str,
                    row) -> dict:
    patch = operation.patch
    assert patch is not None
    current_revision = int(row["revision"])
    current = {
        "name": row["name"],
        "icon_key": row["icon_key"],
        "color_argb": row["color_argb"],
        "parent_key": row["parent_id"],
        "hidden": bool(row["is_hidden"]),
    }
    final = dict(current)
    conflicts: list[str] = []

    for field in ("name", "icon_key", "color_argb", "parent_key", "hidden"):
        if field not in patch.model_fields_set:
            continue
        value = getattr(patch, field)
        if field == "name" and value is None:
            raise lc.CatalogError("category name cannot be empty")
        if field == "name" and value is not None:
            value = lc.normalize_category_key(value)
        if field == "parent_key" and value is not None:
            value = lc.normalize_category_key(value)
        if value == current[field]:
            continue
        if operation.base_revision == current_revision:
            final[field] = value
            continue
        base = operation.base
        has_base = base is not None and field in base.model_fields_set
        base_value = getattr(base, field) if has_base else None
        if field in ("name", "parent_key") and base_value is not None:
            base_value = lc.normalize_category_key(base_value)
        if has_base and base_value == current[field]:
            final[field] = value
        elif has_base and base_value == value:
            final[field] = current[field]
        else:
            final[field] = current[field]
            conflicts.append(field)

    row_builtin = bool(row["is_builtin"])
    if final["name"] != current["name"]:
        if row_builtin:
            raise lc.CatalogError("built-in categories cannot be renamed")
        final_fold = _assert_writable_name(db, final["name"], key)
    else:
        final_fold = row["name_fold"] or lc.catalog_name_fold(row["name"])

    if final["parent_key"] != current["parent_key"]:
        final["parent_key"] = _resolve_parent(db, final["parent_key"], key)
        if row_builtin and final["parent_key"] is not None:
            raise lc.CatalogError("built-in categories must stay at the top level")
    if final["hidden"] and key in lc.LOCKED_CATEGORY_KEYS:
        raise lc.CatalogError("OTHER and TRANSFER cannot be hidden")
    if (final["hidden"] and not current["hidden"]
            and _has_active_children(db, key)):
        # Hiding a parent would leave active children pointing at an
        # invisible definition, exactly like the MCP hide path.
        raise lc.CatalogError("move or delete child categories first")

    if all(final[field] == current[field] for field in current):
        status = "conflict" if conflicts else "applied"
        extra = {"conflicts": conflicts} if conflicts else {}
        return _result(operation, status, current_revision,
                       _category_view(row), **extra)

    db.execute(
        """UPDATE categories SET name=?,name_fold=?,icon_key=?,color_argb=?,
             parent_id=?,is_hidden=?,updated_at_ms=? WHERE id=?""",
        (final["name"], final_fold, final["icon_key"], final["color_argb"],
         final["parent_key"], int(bool(final["hidden"])), _now_ms(), key),
    )
    row = lc.category_row(db, key)
    status = "conflict" if conflicts else "applied"
    extra = {"conflicts": conflicts} if conflicts else {}
    return _result(operation, status, int(row["revision"]),
                   _category_view(row), **extra)


def _delete_category(db: sqlite3.Connection, operation: Operation, key: str,
                     row) -> dict:
    if row is None:
        return _result(operation, "deleted", 0)
    if row["deleted_at_ms"] is not None:
        return _result(operation, "deleted", int(row["revision"]),
                       _category_view(row))
    if row["is_builtin"]:
        raise lc.CatalogError("built-in categories cannot be deleted; hide it")
    if key in lc.LOCKED_CATEGORY_KEYS:
        raise lc.CatalogError("OTHER and TRANSFER cannot be deleted")
    children = [
        child["id"]
        for child in db.execute(
            """SELECT id FROM categories
               WHERE parent_id=? AND deleted_at_ms IS NULL ORDER BY id""",
            (key,),
        )
    ]
    if children:
        return _result(operation, "blocked", int(row["revision"]),
                       _category_view(row), blocked_by=children)
    target_name = operation.reassign_to or "OTHER"
    target = lc.find_category(db, target_name)
    if target is None:
        raise lc.CatalogError("reassignment target category not found")
    if target["id"] == key:
        raise lc.CatalogError("cannot reassign to the category being deleted")
    if target["is_hidden"]:
        raise lc.CatalogError("reassignment target category is hidden")
    outcome = lc.delete_category(db, key, target["id"])
    row = lc.category_row(db, key)
    return _result(
        operation, "applied", int(row["revision"]), _category_view(row),
        reassigned={
            "transactions": outcome["reassigned_transactions"],
            "splits": outcome["reassigned_splits"],
            "rules": outcome["reassigned_merchant_rules"],
        },
    )


def _apply_tag(db: sqlite3.Connection, operation: Operation) -> dict:
    row = _tag_row(db, operation.key)
    if operation.action == "delete":
        return _delete_tag(db, operation, row)
    if operation.create is not None:
        return _create_tag(db, operation, row)
    if row is None:
        raise lc.CatalogError("tag not found")
    if row["deleted_at_ms"] is not None:
        return _result(operation, "deleted", int(row["revision"]),
                       _tag_view(row))
    patch = operation.patch
    if patch is None or not patch.model_fields_set:
        return _result(operation, "applied", int(row["revision"]),
                       _tag_view(row))
    return _merge_tag(db, operation, row)


def _create_tag(db: sqlite3.Connection, operation: Operation, row) -> dict:
    create = operation.create
    assert create is not None and create.name is not None
    name = lc.normalize_tag_name(create.name)
    color = _validate_tag_color(create.color_argb)
    # None means "the client sent no icon", so an existing row keeps its own;
    # an explicit empty string is the wire form of "no icon yet".
    icon = (
        lc.normalize_tag_icon(create.icon)
        if "icon" in create.model_fields_set else None
    )
    exclude = int(row["id"]) if row is not None else None
    if _active_tag_name(db, name, exclude) is not None:
        # A different key already owns this name. Adopting it would split the
        # client's transaction strings from the definition it thinks it made.
        raise lc.CatalogError("a tag with this name already exists")
    if _alias_conflict(db, name, exclude) is not None:
        raise lc.CatalogError("this name is an alias of another tag")
    fold = lc.catalog_name_fold(name)
    stamp = _now_ms()

    if row is not None and row["deleted_at_ms"] is None:
        if not _implicit_like_tag(row):
            # The key already exists; another device created this tag first.
            return _result(operation, "exists", int(row["revision"]),
                           _tag_view(row))
        db.execute(
            """UPDATE tags SET name=?,name_fold=?,color_argb=?,
                 icon=CASE WHEN ? IS NULL THEN icon ELSE ? END,
                 created_by='catalog',updated_at_ms=? WHERE id=?""",
            (name, fold, color, icon, icon, stamp, row["id"]),
        )
    elif row is not None:
        db.execute(
            """UPDATE tags SET name=?,name_fold=?,color_argb=?,
                 icon=CASE WHEN ? IS NULL THEN icon ELSE ? END,
                 deleted_at_ms=NULL,created_by='catalog',updated_at_ms=?,
                 key=CASE WHEN key='' THEN ? ELSE key END WHERE id=?""",
            (name, fold, color if color is not None else row["color_argb"],
             icon, icon, stamp, name, row["id"]),
        )
    else:
        db.execute(
            """INSERT INTO tags(name,key,name_fold,color_argb,created_at_ms,
                 updated_at_ms,created_by,icon)
               VALUES(?,?,?,?,?,?,'catalog',?)""",
            (name, operation.key, fold, color, stamp, stamp, icon or ""),
        )
    row = _tag_row(db, operation.key)
    if row is None:
        row = db.execute(
            "SELECT * FROM tags WHERE key=?", (operation.key,)
        ).fetchone()
    return _result(operation, "applied", int(row["revision"]),
                   _tag_view(row))


def _implicit_like_tag(row) -> bool:
    return row["created_by"] in ("transaction", "unknown") and row["color_argb"] is None


def _merge_tag(db: sqlite3.Connection, operation: Operation, row) -> dict:
    patch = operation.patch
    assert patch is not None
    current_revision = int(row["revision"])
    current = {
        "name": row["name"],
        "color_argb": row["color_argb"],
        "icon": row["icon"] or "",
    }
    final = dict(current)
    conflicts: list[str] = []

    for field in ("name", "color_argb", "icon"):
        if field not in patch.model_fields_set:
            continue
        value = getattr(patch, field)
        if field == "name" and value is None:
            raise lc.CatalogError("tag name cannot be empty")
        if field == "name" and value is not None:
            value = lc.normalize_tag_name(value)
        if field == "icon":
            # An explicit null and an empty string both mean "no icon".
            value = lc.normalize_tag_icon(value)
        if value == current[field]:
            continue
        if operation.base_revision == current_revision:
            final[field] = value
            continue
        base = operation.base
        has_base = base is not None and field in base.model_fields_set
        base_value = getattr(base, field) if has_base else None
        if field == "name" and base_value is not None:
            base_value = lc.normalize_tag_name(base_value)
        if field == "icon" and has_base:
            base_value = lc.normalize_tag_icon(base_value)
        if has_base and base_value == current[field]:
            final[field] = value
        elif has_base and base_value == value:
            final[field] = current[field]
        else:
            final[field] = current[field]
            conflicts.append(field)

    row_id = int(row["id"])
    renamed = final["name"] != current["name"]
    if renamed:
        if _active_tag_name(db, final["name"], row_id) is not None:
            raise lc.CatalogError("a tag with this name already exists")
        if _alias_conflict(db, final["name"], row_id) is not None:
            raise lc.CatalogError("this name is an alias of another tag")
        fold = lc.catalog_name_fold(final["name"])
    else:
        fold = row["name_fold"] or lc.catalog_name_fold(row["name"])

    if (not renamed
            and final["color_argb"] == current["color_argb"]
            and final["icon"] == current["icon"]):
        status = "conflict" if conflicts else "applied"
        extra = {"conflicts": conflicts} if conflicts else {}
        return _result(operation, status, current_revision, _tag_view(row),
                       **extra)

    stamp = _now_ms()
    db.execute(
        """UPDATE tags SET name=?,name_fold=?,color_argb=?,icon=?,
             updated_at_ms=? WHERE id=?""",
        (final["name"], fold, final["color_argb"], final["icon"], stamp, row_id),
    )
    if renamed:
        db.execute(
            """INSERT INTO tag_aliases(name_fold,tag_id,old_name,created_at_ms)
               VALUES(?,?,?,?)
               ON CONFLICT(name_fold) DO UPDATE SET
                 tag_id=excluded.tag_id,old_name=excluded.old_name,
                 created_at_ms=excluded.created_at_ms""",
            (lc.catalog_name_fold(current["name"]), row_id,
             current["name"], stamp),
        )
    row = db.execute("SELECT * FROM tags WHERE id=?", (row_id,)).fetchone()
    status = "conflict" if conflicts else "applied"
    extra = {"conflicts": conflicts} if conflicts else {}
    return _result(operation, status, int(row["revision"]), _tag_view(row), **extra)


def _delete_tag(db: sqlite3.Connection, operation: Operation, row) -> dict:
    if row is None:
        return _result(operation, "deleted", 0)
    if row["deleted_at_ms"] is not None:
        return _result(operation, "deleted", int(row["revision"]),
                       _tag_view(row))
    lc.delete_tag(db, row["name"])
    row = db.execute("SELECT * FROM tags WHERE id=?", (row["id"],)).fetchone()
    assert row is not None
    return _result(operation, "applied", int(row["revision"]),
                   _tag_view(row))
