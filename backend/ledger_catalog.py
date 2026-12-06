"""Unified category hierarchy and tags for the ledger.

Categories and tags are labels attached to money rows. They deliberately live
outside the amount/currency/direction columns: attaching a tag or moving a
category must never change an amount, a timestamp or a category total.

Two-level categories
--------------------
Every category has one string key. Built-in categories use the enum-style key
already stored in `transactions.category` ("FOOD", "TRANSPORT", ...); custom
categories keep their trimmed name as the key, exactly like the Android
CategoryCatalog does. `parent_id` points at another key in the same namespace,
so a caller can use a parent and a child identically.

A parent must be top-level and a category with children cannot itself become a
child. Those rules are enforced in SQL triggers as well as in Python because
Wallos/PHP and imports also write to this database.

Tags
----
`tags` holds the tag names; `transaction_tags` is the many-to-many link. Tag
names are their sync identity (matching the app's human-readable catalog).
"""
from __future__ import annotations

import sqlite3
from typing import Iterable

from wallos_ledger import CATEGORIES

MAX_CATEGORY_KEY_LENGTH = 45
MAX_TAG_NAME_LENGTH = 24
MAX_TAGS_PER_TRANSACTION = 20

# Built-in keys are the enum-style names already stored in transactions.category.
# Renaming them would split the label from the key historical rows carry, and
# OTHER/TRANSFER are the fallbacks every delete/review path relies on.
BUILTIN_CATEGORY_KEYS = frozenset(CATEGORIES)
LOCKED_CATEGORY_KEYS = frozenset(("OTHER", "TRANSFER"))


class CatalogError(ValueError):
    """A category or tag value the ledger refuses to store."""


def _now_ms(now_ms: int | None = None) -> int:
    if now_ms is not None:
        return int(now_ms)
    import time

    return int(time.time() * 1000)


def normalize_tag_name(raw: str) -> str:
    if not isinstance(raw, str):
        raise CatalogError("tag name must be text")
    name = " ".join(raw.strip().split())
    if not name:
        raise CatalogError("tag name cannot be empty")
    if len(name) > MAX_TAG_NAME_LENGTH:
        raise CatalogError(f"tag name is limited to {MAX_TAG_NAME_LENGTH} characters")
    if any(ord(ch) < 32 for ch in name):
        raise CatalogError("tag name contains control characters")
    return name


def normalize_category_key(raw: str) -> str:
    if not isinstance(raw, str):
        raise CatalogError("category key must be text")
    key = raw.strip()
    if not key:
        raise CatalogError("category key cannot be empty")
    if len(key) > MAX_CATEGORY_KEY_LENGTH:
        raise CatalogError(f"category key is limited to {MAX_CATEGORY_KEY_LENGTH} characters")
    return key


def schema(db: sqlite3.Connection) -> None:
    """Create or upgrade the category/tag side of the ledger in place.

    Called from app._initialize_database inside its BEGIN IMMEDIATE block. All
    statements are additive: existing transactions keep their id, money,
    category string and timestamp, and repeated executions are no-ops.
    """
    db.execute(
        """CREATE TABLE IF NOT EXISTS categories(
             id TEXT PRIMARY KEY NOT NULL,
             name TEXT NOT NULL,
             parent_id TEXT,
             is_builtin INTEGER NOT NULL DEFAULT 0
               CHECK(is_builtin IN (0,1)),
             is_hidden INTEGER NOT NULL DEFAULT 0
               CHECK(is_hidden IN (0,1)),
             icon_key TEXT,
             color_argb INTEGER,
             updated_at_ms INTEGER NOT NULL DEFAULT 0,
             deleted_at_ms INTEGER,
             FOREIGN KEY(parent_id) REFERENCES categories(id)
           )"""
    )
    db.execute("CREATE INDEX IF NOT EXISTS categories_parent ON categories(parent_id)")
    # Built-in names stay authoritative only at creation time. A rename,
    # hide or delete made through the category API must survive a restart,
    # so the seed never overwrites name/is_hidden/deleted_at_ms.
    for key, label in CATEGORIES.items():
        db.execute(
            """INSERT INTO categories(id,name,is_builtin) VALUES(?,?,1)
               ON CONFLICT(id) DO UPDATE SET is_builtin=1""",
            (key, label),
        )

    db.execute(
        """CREATE TABLE IF NOT EXISTS tags(
             id INTEGER PRIMARY KEY AUTOINCREMENT,
             name TEXT NOT NULL COLLATE NOCASE UNIQUE,
             color_argb INTEGER,
             created_at_ms INTEGER NOT NULL DEFAULT 0,
             updated_at_ms INTEGER NOT NULL DEFAULT 0,
             deleted_at_ms INTEGER
           )"""
    )
    db.execute(
        """CREATE TABLE IF NOT EXISTS transaction_tags(
             tx_id INTEGER NOT NULL REFERENCES transactions(id) ON DELETE CASCADE,
             tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
             PRIMARY KEY(tx_id,tag_id)
           )"""
    )
    db.execute(
        "CREATE INDEX IF NOT EXISTS transaction_tags_tag "
        "ON transaction_tags(tag_id,tx_id)"
    )

    # The journal trigger needs a cheap row-level signal when a tag link
    # changes. Bumping tag_revision lets the ordinary transaction trigger emit
    # a fresh revision without storing tags inside every payload.
    columns = {row["name"] for row in db.execute("PRAGMA table_info(transactions)")}
    if "tag_revision" not in columns:
        db.execute(
            "ALTER TABLE transactions ADD COLUMN tag_revision INTEGER NOT NULL DEFAULT 0"
        )

    db.execute(
        """CREATE TRIGGER IF NOT EXISTS categories_two_levels_insert
           BEFORE INSERT ON categories
           WHEN NEW.parent_id IS NOT NULL AND (
             NEW.parent_id=NEW.id
             OR NOT EXISTS (
               SELECT 1 FROM categories
               WHERE id=NEW.parent_id AND deleted_at_ms IS NULL
             )
             OR EXISTS (
               SELECT 1 FROM categories
               WHERE id=NEW.parent_id AND parent_id IS NOT NULL
             )
           )
           BEGIN
             SELECT RAISE(ABORT,'category hierarchy supports at most two levels');
           END"""
    )
    db.execute(
        """CREATE TRIGGER IF NOT EXISTS categories_two_levels_update
           BEFORE UPDATE OF id,parent_id,deleted_at_ms ON categories
           WHEN NEW.id<>OLD.id OR (
             NEW.parent_id IS NOT NULL AND (
               NEW.parent_id=NEW.id
               OR NOT EXISTS (
                 SELECT 1 FROM categories
                 WHERE id=NEW.parent_id AND deleted_at_ms IS NULL
               )
               OR EXISTS (
                 SELECT 1 FROM categories
                 WHERE id=NEW.parent_id AND parent_id IS NOT NULL
               )
               OR EXISTS (
                 SELECT 1 FROM categories
                 WHERE parent_id=NEW.id AND deleted_at_ms IS NULL
               )
             )
           )
           BEGIN
             SELECT RAISE(ABORT,'category hierarchy supports at most two levels');
           END"""
    )
    db.execute(
        """CREATE TRIGGER IF NOT EXISTS transaction_tags_touch_insert
           AFTER INSERT ON transaction_tags
           BEGIN
             UPDATE transactions SET tag_revision=tag_revision+1
             WHERE id=NEW.tx_id;
           END"""
    )
    db.execute(
        """CREATE TRIGGER IF NOT EXISTS transaction_tags_touch_delete
           AFTER DELETE ON transaction_tags
           BEGIN
             UPDATE transactions SET tag_revision=tag_revision+1
             WHERE id=OLD.tx_id;
           END"""
    )


def category_row(db: sqlite3.Connection, key: str):
    return db.execute("SELECT * FROM categories WHERE id=?", (key,)).fetchone()


def find_category(db: sqlite3.Connection, raw_identifier: str):
    """Resolve a category by stable key first, then by display name.

    Deleted rows are invisible: a tombstoned custom category is gone from the
    catalog even though its row remains for sync/audit purposes.
    """
    identifier = normalize_category_key(raw_identifier)
    row = db.execute(
        "SELECT * FROM categories WHERE id=? AND deleted_at_ms IS NULL",
        (identifier,),
    ).fetchone()
    if row is None:
        row = db.execute(
            """SELECT * FROM categories
               WHERE name=? AND deleted_at_ms IS NULL
               ORDER BY is_builtin DESC, id LIMIT 1""",
            (identifier,),
        ).fetchone()
    return row


def writable_category_key(db: sqlite3.Connection, raw_identifier: str) -> str:
    """Resolve the stable key a new or edited ledger row may store.

    Accepts built-in keys and labels as well as every existing custom category
    (including children) by key or display name. Unlike ``ensure_category`` it
    never creates a definition, so a typo cannot silently become a category;
    unknown and tombstoned names are rejected. Hidden categories stay writable
    because hiding only removes them from the default context list: an edit
    that round-trips an existing row's category must keep working.
    """
    row = find_category(db, raw_identifier)
    if row is None:
        raise CatalogError(f"unknown category: {raw_identifier}")
    return row["id"]


def _category_payload(row) -> dict:
    return {
        "id": row["id"],
        "name": row["name"],
        "parent_id": row["parent_id"],
        "builtin": bool(row["is_builtin"]),
        "hidden": bool(row["is_hidden"]),
    }


def _assert_parent_is_top_level(db: sqlite3.Connection, parent_key: str) -> None:
    parent_row = category_row(db, parent_key)
    if parent_row is not None and parent_row["parent_id"] is not None:
        raise CatalogError("category hierarchy supports at most two levels")


def _has_active_children(db: sqlite3.Connection, key: str) -> bool:
    return db.execute(
        """SELECT 1 FROM categories
           WHERE parent_id=? AND deleted_at_ms IS NULL LIMIT 1""",
        (key,),
    ).fetchone() is not None


def _assert_no_active_children(db: sqlite3.Connection, key: str) -> None:
    if _has_active_children(db, key):
        raise CatalogError("a category with children cannot become a child")


def create_category(
    db: sqlite3.Connection,
    raw_name: str,
    parent_id: str | None = None,
    *,
    now_ms: int | None = None,
) -> dict:
    """Create a custom category, optionally as a second-level child.

    The name doubles as the stable key on first creation, exactly like the
    Android CategoryCatalog. A later rename only changes the display name, so
    every historical transaction key keeps pointing at this row.
    """
    name = normalize_category_key(raw_name)
    if name in BUILTIN_CATEGORY_KEYS:
        raise CatalogError("built-in category keys are reserved")
    parent_key = None
    if parent_id is not None:
        parent = find_category(db, parent_id)
        if parent is None:
            raise CatalogError("parent category not found")
        _assert_parent_is_top_level(db, parent["id"])
        if parent["is_hidden"]:
            raise CatalogError("a hidden category cannot be a parent")
        parent_key = parent["id"]
    duplicate = db.execute(
        """SELECT id FROM categories
           WHERE deleted_at_ms IS NULL AND (id=? OR name=?) LIMIT 1""",
        (name, name),
    ).fetchone()
    if duplicate is not None:
        raise CatalogError("a category with this name already exists")
    existing = category_row(db, name)
    if existing is not None and existing["is_builtin"]:
        raise CatalogError("built-in category keys are reserved")
    stamp = _now_ms(now_ms)
    if existing is not None:
        # Only a tombstone can reach this branch: active rows were rejected
        # above. Re-creating a deleted custom category revives its row so the
        # ledger does not accumulate two definitions with the same key.
        db.execute(
            """UPDATE categories SET name=?,parent_id=?,is_hidden=0,
               deleted_at_ms=NULL,updated_at_ms=? WHERE id=?""",
            (name, parent_key, stamp, name),
        )
    else:
        db.execute(
            """INSERT INTO categories(id,name,parent_id,is_builtin,updated_at_ms)
               VALUES(?,?,?,0,?)""",
            (name, name, parent_key, stamp),
        )
    return {"created": True, "category": _category_payload(category_row(db, name))}


def rename_category(
    db: sqlite3.Connection,
    raw_identifier: str,
    raw_new_name: str,
    *,
    now_ms: int | None = None,
) -> dict:
    """Change a custom category's display name without changing its key.

    The key stays stable because transactions, merchant rules and the sync
    journal all store it; the Android rename path reassigns rows locally while
    the server keeps the same identity and only relabels it.
    """
    row = find_category(db, raw_identifier)
    if row is None:
        raise CatalogError("category not found")
    if row["is_builtin"]:
        raise CatalogError("built-in categories cannot be renamed")
    new_name = normalize_category_key(raw_new_name)
    if new_name in BUILTIN_CATEGORY_KEYS:
        raise CatalogError("built-in category keys are reserved")
    if new_name == row["name"]:
        return {"renamed": False, "unchanged": True,
                "category": _category_payload(row)}
    duplicate = db.execute(
        """SELECT id FROM categories
           WHERE deleted_at_ms IS NULL AND id<>? AND (id=? OR name=?) LIMIT 1""",
        (row["id"], new_name, new_name),
    ).fetchone()
    if duplicate is not None:
        raise CatalogError("a category with this name already exists")
    db.execute(
        "UPDATE categories SET name=?,updated_at_ms=? WHERE id=?",
        (new_name, _now_ms(now_ms), row["id"]),
    )
    return {"renamed": True, "unchanged": False,
            "category": _category_payload(category_row(db, row["id"]))}


def hide_category(
    db: sqlite3.Connection,
    raw_identifier: str,
    *,
    now_ms: int | None = None,
) -> dict:
    """Remove a category from pickers while keeping all of its history.

    Built-in categories can never be deleted, so hiding is their removal path;
    custom categories may be hidden temporarily as well. Hiding never touches
    transactions, so rows recorded before the hide still carry the key and
    render with its label.
    """
    row = find_category(db, raw_identifier)
    if row is None:
        raise CatalogError("category not found")
    if row["id"] in LOCKED_CATEGORY_KEYS:
        raise CatalogError("OTHER and TRANSFER are reserved and cannot be hidden")
    if _has_active_children(db, row["id"]):
        raise CatalogError("move or delete child categories first")
    if row["is_hidden"]:
        return {"hidden": True, "already_hidden": True,
                "category": _category_payload(row)}
    db.execute(
        "UPDATE categories SET is_hidden=1,updated_at_ms=? WHERE id=?",
        (_now_ms(now_ms), row["id"]),
    )
    return {"hidden": True, "already_hidden": False,
            "category": _category_payload(category_row(db, row["id"]))}


def restore_category(
    db: sqlite3.Connection,
    raw_identifier: str,
    *,
    now_ms: int | None = None,
) -> dict:
    """Bring a hidden category back into the available list."""
    row = find_category(db, raw_identifier)
    if row is None:
        raise CatalogError("category not found")
    if not row["is_hidden"]:
        return {"restored": False, "already_available": True,
                "category": _category_payload(row)}
    db.execute(
        "UPDATE categories SET is_hidden=0,updated_at_ms=? WHERE id=?",
        (_now_ms(now_ms), row["id"]),
    )
    return {"restored": True, "already_available": False,
            "category": _category_payload(category_row(db, row["id"]))}


def delete_category(
    db: sqlite3.Connection,
    raw_identifier: str,
    reassign_to: str = "OTHER",
    *,
    now_ms: int | None = None,
) -> dict:
    """Delete a custom category after moving its references to a live category.

    This is the server-side counterpart of the Android delete dialog: the user
    picks where existing rows go (default OTHER), then the definition is
    tombstoned. Built-in categories cannot be deleted; hide them instead.
    """
    row = find_category(db, raw_identifier)
    if row is None:
        raise CatalogError("category not found")
    if row["is_builtin"]:
        raise CatalogError(
            "built-in categories cannot be deleted; hide the category instead"
        )
    if row["id"] in LOCKED_CATEGORY_KEYS:
        raise CatalogError("OTHER and TRANSFER are reserved and cannot be deleted")
    if _has_active_children(db, row["id"]):
        raise CatalogError("move or delete child categories first")
    target = find_category(db, reassign_to) if reassign_to is not None else None
    if target is None:
        raise CatalogError("reassignment target category not found")
    if target["id"] == row["id"]:
        raise CatalogError("cannot reassign to the category being deleted")
    if target["is_hidden"]:
        raise CatalogError("reassignment target category is hidden")
    if target["id"] == "TRANSFER":
        # prepare_edit and sync_v2.push both refuse to turn a refund-linked
        # transaction into a transfer until the refund is unlinked; deleting a
        # category must not bypass that invariant.
        linked = db.execute(
            """SELECT 1 FROM refund_links
               WHERE original_tx_id IN (SELECT id FROM transactions WHERE category=?)
                  OR refund_tx_id IN (SELECT id FROM transactions WHERE category=?)
               LIMIT 1""",
            (row["id"], row["id"]),
        ).fetchone()
        if linked is not None:
            raise CatalogError(
                "unlink refunds before reclassifying transactions as a transfer"
            )
    transactions = db.execute(
        "UPDATE transactions SET category=? WHERE category=?",
        (target["id"], row["id"]),
    ).rowcount
    splits = db.execute(
        "UPDATE transaction_splits SET category=? WHERE category=?",
        (target["id"], row["id"]),
    ).rowcount
    rules = db.execute(
        "UPDATE merchant_rules SET category=? WHERE category=?",
        (target["id"], row["id"]),
    ).rowcount
    stamp = _now_ms(now_ms)
    db.execute(
        """UPDATE categories SET deleted_at_ms=?,updated_at_ms=?,is_hidden=0
           WHERE id=?""",
        (stamp, stamp, row["id"]),
    )
    return {
        "deleted": True,
        "category": row["id"],
        "reassigned_to": target["id"],
        "reassigned_transactions": transactions,
        "reassigned_splits": splits,
        "reassigned_merchant_rules": rules,
    }


def ensure_category(
    db: sqlite3.Connection,
    raw_key: str,
    parent_id: str | None | object = ...,
    *,
    now_ms: int | None = None,
) -> str:
    """Create/lookup a category and optionally set its parent.

    `parent_id=...` (the sentinel default) means "the caller did not supply
    hierarchy information": an existing parent is left alone. An explicit
    None clears the parent, which is how a child is promoted back to top level.
    """
    key = normalize_category_key(raw_key)
    row = category_row(db, key)
    supplied = parent_id is not ...
    parent_key = (
        None
        if (not supplied or parent_id is None)
        else normalize_category_key(parent_id)
    )
    if supplied and parent_key == key:
        raise CatalogError("a category cannot be its own parent")
    if supplied and parent_key is not None and key in CATEGORIES:
        raise CatalogError("built-in categories must stay at the top level")

    if supplied and parent_key is not None and category_row(db, parent_key) is None:
        # A child can arrive before its custom parent's own definition. Create
        # the parent as a top-level category; a later explicit update can only
        # keep it top-level.
        db.execute(
            """INSERT INTO categories(id,name,parent_id,is_builtin)
               VALUES(?,?,NULL,?)""",
            (parent_key, parent_key, 1 if parent_key in CATEGORIES else 0),
        )
    if supplied and parent_key is not None:
        parent_row = category_row(db, parent_key)
        if parent_row is not None and parent_row["is_hidden"]:
            raise CatalogError("a hidden category cannot be a parent")
        _assert_parent_is_top_level(db, parent_key)
        _assert_no_active_children(db, key)

    if row is None:
        db.execute(
            """INSERT INTO categories(id,name,parent_id,is_builtin)
               VALUES(?,?,?,?)""",
            (key, key, parent_key, 1 if key in CATEGORIES else 0),
        )
        if parent_key is not None:
            _bump_transactions_revision(db, key)
    elif row["is_builtin"] and parent_key is not None and supplied:
        raise CatalogError("built-in categories must stay at the top level")

    if supplied and row is not None and row["parent_id"] != parent_key:
        db.execute(
            "UPDATE categories SET parent_id=?,updated_at_ms=? WHERE id=?",
            (parent_key, _now_ms(now_ms), key),
        )
        _bump_transactions_revision(db, key)
    return key


def _bump_transactions_revision(db: sqlite3.Connection, category_key: str) -> None:
    """Make a category-level change visible to already-synced devices.

    The sync journal only records transaction rows. A parent change touches
    neither money fields nor tags, so without this bump the transaction
    trigger would stay silent and a device that already consumed the current
    head would never learn the new hierarchy. tag_revision is the existing
    row-level metadata signal the journal trigger already watches.
    """
    db.execute(
        "UPDATE transactions SET tag_revision=tag_revision+1 WHERE category=?",
        (category_key,),
    )


def ensure_tag(
    db: sqlite3.Connection,
    raw_name: str,
    *,
    color_argb: int | None = None,
    now_ms: int | None = None,
) -> int:
    name = normalize_tag_name(raw_name)
    row = db.execute(
        "SELECT id,deleted_at_ms FROM tags WHERE name=? COLLATE NOCASE", (name,)
    ).fetchone()
    if row is not None:
        if row["deleted_at_ms"] is not None:
            db.execute(
                "UPDATE tags SET deleted_at_ms=NULL,updated_at_ms=? WHERE id=?",
                (_now_ms(now_ms), row["id"]),
            )
        return int(row["id"])
    stamp = _now_ms(now_ms)
    cursor = db.execute(
        """INSERT INTO tags(name,color_argb,created_at_ms,updated_at_ms)
           VALUES(?,?,?,?)""",
        (name, color_argb, stamp, stamp),
    )
    return int(cursor.lastrowid)


def tag_names(db: sqlite3.Connection, tx_id: int) -> list[str]:
    return [
        row["name"]
        for row in db.execute(
            """SELECT t.name FROM transaction_tags tt
               JOIN tags t ON t.id=tt.tag_id
               WHERE tt.tx_id=? AND t.deleted_at_ms IS NULL
               ORDER BY t.name""",
            (tx_id,),
        )
    ]


def set_transaction_tags(
    db: sqlite3.Connection,
    tx_id: int,
    raw_names: Iterable[str],
    *,
    now_ms: int | None = None,
) -> None:
    """Replace one transaction's tag links without touching money columns.

    Only real additions/removals are written, so a retry with the same tags
    does not emit an extra sync revision.
    """
    names: list[str] = []
    seen: set[str] = set()
    for raw in raw_names:
        name = normalize_tag_name(raw)
        if name in seen:
            continue
        seen.add(name)
        names.append(name)
        if len(names) > MAX_TAGS_PER_TRANSACTION:
            raise CatalogError(
                f"a transaction is limited to {MAX_TAGS_PER_TRANSACTION} tags"
            )
    wanted = {ensure_tag(db, name, now_ms=now_ms) for name in names}
    existing = {
        int(row["tag_id"])
        for row in db.execute(
            "SELECT tag_id FROM transaction_tags WHERE tx_id=?", (tx_id,)
        )
    }
    for tag_id in existing - wanted:
        db.execute(
            "DELETE FROM transaction_tags WHERE tx_id=? AND tag_id=?", (tx_id, tag_id)
        )
    for tag_id in wanted - existing:
        db.execute(
            "INSERT INTO transaction_tags(tx_id,tag_id) VALUES(?,?)", (tx_id, tag_id)
        )


def category_parent_id(db: sqlite3.Connection, key: str) -> str | None:
    row = db.execute("SELECT parent_id FROM categories WHERE id=?", (key,)).fetchone()
    return row["parent_id"] if row is not None else None


def enrich_records(db: sqlite3.Connection, records: list[dict | None]) -> None:
    """Attach the current tags and category parent to journal records.

    Journal payloads store only the fields old clients already understand.
    Tags and parents are joined at read time so a tag change or a category
    re-parent is visible on the next pull without rewriting history.
    """
    event_ids = [record["event_id"] for record in records if record]
    transaction_ids: dict[str, int] = {}
    categories: dict[str, str | None] = {}
    tags_by_tx: dict[int, list[str]] = {}
    if event_ids:
        placeholders = ",".join("?" for _ in event_ids)
        for row in db.execute(
            f"""SELECT id,event_id,category FROM transactions
                WHERE event_id IN ({placeholders})""",
            event_ids,
        ):
            transaction_ids[row["event_id"]] = int(row["id"])
            categories[row["event_id"]] = row["category"]
        ids = list(transaction_ids.values())
        if ids:
            id_placeholders = ",".join("?" for _ in ids)
            for row in db.execute(
                f"""SELECT tt.tx_id AS tx_id,t.name AS name
                    FROM transaction_tags tt
                    JOIN tags t ON t.id=tt.tag_id
                    WHERE tt.tx_id IN ({id_placeholders})
                      AND t.deleted_at_ms IS NULL
                    ORDER BY t.name""",
                ids,
            ):
                tags_by_tx.setdefault(int(row["tx_id"]), []).append(row["name"])
    parent_by_key = {
        row["id"]: row["parent_id"]
        for row in db.execute("SELECT id,parent_id FROM categories")
    }
    for record in records:
        if record is None:
            continue
        event_id = record.get("event_id")
        tx_id = transaction_ids.get(event_id)
        record["tags"] = tags_by_tx.get(tx_id, []) if tx_id is not None else []
        category = categories.get(event_id, record.get("category"))
        if category in parent_by_key:
            # The category is known to this ledger: null explicitly means
            # top level.
            record["category_parent_id"] = parent_by_key[category]
        else:
            # A category that only exists as a string on an old transaction
            # row is unknown here. Sending null would make a new client clear
            # a hierarchy it set locally before the server ever saw it.
            record.pop("category_parent_id", None)
