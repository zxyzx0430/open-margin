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

import logging
import sqlite3
import unicodedata
from typing import Iterable

from wallos_ledger import CATEGORIES

_log = logging.getLogger(__name__)

MAX_CATEGORY_KEY_LENGTH = 45
MAX_TAG_NAME_LENGTH = 24
MAX_TAG_ICON_LENGTH = 64
MAX_TAGS_PER_TRANSACTION = 20

# Built-in keys are the enum-style names already stored in transactions.category.
# Renaming them would split the label from the key historical rows carry, and
# OTHER/TRANSFER are the fallbacks every delete/review path relies on.
BUILTIN_CATEGORY_KEYS = frozenset(CATEGORIES)
LOCKED_CATEGORY_KEYS = frozenset(("OTHER", "TRANSFER"))


class CatalogError(ValueError):
    """A category or tag value the ledger refuses to store."""


class DeletedTagError(CatalogError):
    """An implicit tag write named a tombstoned tag.

    Deletion is terminal for implicit writes: only an explicit create_tag may
    revive the row, because the user must see that another device deleted it.
    """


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


def normalize_tag_icon(raw: str | None) -> str:
    """Trim an optional icon key; empty means "use the default tag icon".

    The server does not own the client icon catalog, so the only checks are
    shape-level: bounded length and no control characters.
    """
    if raw is None:
        return ""
    if not isinstance(raw, str):
        raise CatalogError("tag icon must be text")
    icon = raw.strip()
    if len(icon) > MAX_TAG_ICON_LENGTH:
        raise CatalogError(f"tag icon is limited to {MAX_TAG_ICON_LENGTH} characters")
    if any(ord(ch) < 32 for ch in icon):
        raise CatalogError("tag icon contains control characters")
    return icon


def tag_identity(name: str) -> str:
    """Fold a tag name exactly like SQLite's NOCASE collation.

    NOCASE lowercases ASCII A-Z only, so ``Straße`` and ``STRASSE`` are two
    distinct tags in the tags table. Python's ``str.casefold()`` merges them;
    using it for dedupe or overlap checks would silently drop a requested tag,
    so every identity comparison uses this ASCII-only fold instead.
    """
    return "".join(
        chr(ord(ch) + 32) if "A" <= ch <= "Z" else ch for ch in name
    )


def normalize_category_key(raw: str) -> str:
    if not isinstance(raw, str):
        raise CatalogError("category key must be text")
    key = raw.strip()
    if not key:
        raise CatalogError("category key cannot be empty")
    if len(key) > MAX_CATEGORY_KEY_LENGTH:
        raise CatalogError(f"category key is limited to {MAX_CATEGORY_KEY_LENGTH} characters")
    return key


def catalog_name_fold(raw: str) -> str:
    """Canonical comparison form for catalog names.

    NFKC folds compatibility variants, casefold folds non-ASCII case (unlike
    SQLite NOCASE, which only folds A-Z), and whitespace is collapsed. This is
    used for new-write dedupe and the migration report only; historical rows
    with duplicate folds are reported, never merged automatically.
    """
    if not isinstance(raw, str):
        return ""
    return " ".join(unicodedata.normalize("NFKC", raw).casefold().split())


# A custom category may not reuse a built-in key or display label. Built-in
# labels are what old clients send and what the built-in rows already show.
RESERVED_CATEGORY_FOLDS = frozenset(
    catalog_name_fold(name) for name in (*CATEGORIES.keys(), *CATEGORIES.values())
)


def _add_columns(db: sqlite3.Connection, table: str, columns: dict[str, str]) -> None:
    existing = {row["name"] for row in db.execute(f"PRAGMA table_info({table})")}
    for name, declaration in columns.items():
        if name not in existing:
            db.execute(f"ALTER TABLE {table} ADD COLUMN {name} {declaration}")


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
             name_fold TEXT NOT NULL DEFAULT '',
             created_by TEXT NOT NULL DEFAULT 'unknown',
             revision INTEGER NOT NULL DEFAULT 1,
             deleted_reassign_to TEXT,
             FOREIGN KEY(parent_id) REFERENCES categories(id)
           )"""
    )
    # Additive upgrade for databases created before catalog sync. Every new
    # column has a default, so an older server binary can keep opening and
    # writing this table without naming them.
    _add_columns(db, "categories", {
        "name_fold": "TEXT NOT NULL DEFAULT ''",
        "created_by": "TEXT NOT NULL DEFAULT 'unknown'",
        "revision": "INTEGER NOT NULL DEFAULT 1",
        "deleted_reassign_to": "TEXT",
    })
    db.execute("CREATE INDEX IF NOT EXISTS categories_parent ON categories(parent_id)")
    # Built-in names stay authoritative only at creation time. A rename,
    # hide or delete made through the category API must survive a restart,
    # so the seed never overwrites name/is_hidden/deleted_at_ms. DO NOTHING
    # also avoids minting catalog revisions on every process start.
    for key, label in CATEGORIES.items():
        db.execute(
            """INSERT INTO categories(id,name,is_builtin,name_fold,created_by,revision)
               VALUES(?,?,1,?,'builtin',1)
               ON CONFLICT(id) DO NOTHING""",
            (key, label, catalog_name_fold(label)),
        )

    db.execute(
        """CREATE TABLE IF NOT EXISTS tags(
             id INTEGER PRIMARY KEY AUTOINCREMENT,
             name TEXT NOT NULL COLLATE NOCASE UNIQUE,
             color_argb INTEGER,
             created_at_ms INTEGER NOT NULL DEFAULT 0,
             updated_at_ms INTEGER NOT NULL DEFAULT 0,
             deleted_at_ms INTEGER,
             key TEXT NOT NULL DEFAULT '',
             name_fold TEXT NOT NULL DEFAULT '',
             revision INTEGER NOT NULL DEFAULT 1,
             created_by TEXT NOT NULL DEFAULT 'unknown',
             icon TEXT NOT NULL DEFAULT ''
           )"""
    )
    _add_columns(db, "tags", {
        "key": "TEXT NOT NULL DEFAULT ''",
        "name_fold": "TEXT NOT NULL DEFAULT ''",
        "revision": "INTEGER NOT NULL DEFAULT 1",
        "created_by": "TEXT NOT NULL DEFAULT 'unknown'",
        "icon": "TEXT NOT NULL DEFAULT ''",
    })
    # Keys are the immutable sync identity. The partial index excludes the
    # legacy default so an un-migrated row never blocks the upgrade.
    db.execute(
        "CREATE UNIQUE INDEX IF NOT EXISTS tags_key ON tags(key) WHERE key<>''"
    )
    db.execute(
        """CREATE TABLE IF NOT EXISTS tag_aliases(
             name_fold TEXT PRIMARY KEY,
             tag_id INTEGER NOT NULL REFERENCES tags(id),
             old_name TEXT NOT NULL,
             created_at_ms INTEGER NOT NULL
           )"""
    )
    db.execute(
        """CREATE TABLE IF NOT EXISTS catalog_mutations(
             mutation_id TEXT PRIMARY KEY,
             entity TEXT NOT NULL,
             key TEXT NOT NULL,
             revision INTEGER NOT NULL,
             request_hash TEXT NOT NULL,
             created_at_ms INTEGER NOT NULL
           )"""
    )
    db.execute(
        "CREATE TABLE IF NOT EXISTS ledger_settings("
        "key TEXT PRIMARY KEY, value TEXT NOT NULL)"
    )
    db.execute(
        """INSERT OR IGNORE INTO ledger_settings(key,value)
           VALUES('catalog_revision','1')"""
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

    # Per-row catalog revisions are maintained here as well as in the write
    # paths, so Wallos/PHP or hand-written SQL cannot bypass them. The inner
    # UPDATE names only `revision`, which is not in the OF list, so it cannot
    # recurse into these triggers.
    bump = ("""INSERT INTO ledger_settings(key,value) VALUES('catalog_revision','1')
               ON CONFLICT(key) DO UPDATE SET
                 value=CAST(CAST(value AS INTEGER)+1 AS TEXT);""")
    db.execute(
        f"""CREATE TRIGGER IF NOT EXISTS categories_catalog_revision_insert
            AFTER INSERT ON categories
            BEGIN {bump} END"""
    )
    db.execute(
        f"""CREATE TRIGGER IF NOT EXISTS categories_catalog_revision_update
            AFTER UPDATE OF name,parent_id,is_hidden,icon_key,color_argb,
                            deleted_at_ms,deleted_reassign_to ON categories
            BEGIN
              UPDATE categories SET revision=CASE
                WHEN NEW.revision IS OLD.revision THEN OLD.revision+1
                ELSE NEW.revision END
              WHERE id=OLD.id;
              {bump}
            END"""
    )
    db.execute(
        f"""CREATE TRIGGER IF NOT EXISTS tags_catalog_revision_insert
            AFTER INSERT ON tags
            BEGIN {bump} END"""
    )
    # Rebuilt (not IF NOT EXISTS) because icon joined the OF list: an old
    # database already has this trigger, and without the drop its icon-only
    # updates would never bump `revision`, so the catalog snapshot would hide
    # the new icons from other devices. DDL is transactional and _init() runs
    # in one transaction, so no other connection sees the gap.
    db.execute("DROP TRIGGER IF EXISTS tags_catalog_revision_update")
    db.execute(
        f"""CREATE TRIGGER tags_catalog_revision_update
            AFTER UPDATE OF name,color_argb,icon,deleted_at_ms ON tags
            BEGIN
              UPDATE tags SET revision=CASE
                WHEN NEW.revision IS OLD.revision THEN OLD.revision+1
                ELSE NEW.revision END
              WHERE id=OLD.id;
              {bump}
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


def category_filter_keys(db: sqlite3.Connection, raw_identifier: str) -> tuple[str, ...]:
    """Expand one category filter selection to the stored keys it covers.

    Mirrors the App's ``CategoryHierarchy.filterKeysFor``: selecting a
    top-level category covers its own rows plus every active child, while
    selecting a child covers only that child. The lookup is ASCII
    case-insensitive (the same identity the SQL filter uses), and display
    names resolve exactly like keys. A selection the catalog does not know —
    a legacy category string or a tombstoned key — is not expanded; the
    caller keeps matching that literal string, so it usually matches nothing.
    """
    if not isinstance(raw_identifier, str):
        return ()
    identifier = raw_identifier.strip()
    if not identifier:
        return ()
    try:
        row = find_category(db, identifier)
    except CatalogError:
        row = None
    if row is None:
        # find_category compares keys and names byte-for-byte. The filter
        # contract is ASCII case-insensitive, so fold case before giving up.
        row = db.execute(
            """SELECT * FROM categories
               WHERE deleted_at_ms IS NULL
                 AND (id=? COLLATE NOCASE OR name=? COLLATE NOCASE)
               ORDER BY is_builtin DESC, id LIMIT 1""",
            (identifier, identifier),
        ).fetchone()
    if row is None:
        return (identifier,)
    if row["parent_id"] is not None:
        return (row["id"],)
    children = tuple(
        child["id"]
        for child in db.execute(
            """SELECT id FROM categories
               WHERE parent_id=? AND deleted_at_ms IS NULL ORDER BY id""",
            (row["id"],),
        )
    )
    return (row["id"], *children)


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
    created_by: str = "catalog",
) -> dict:
    """Create a custom category, optionally as a second-level child.

    The name doubles as the stable key on first creation, exactly like the
    Android CategoryCatalog. A later rename only changes the display name, so
    every historical transaction key keeps pointing at this row.
    """
    name = normalize_category_key(raw_name)
    fold = catalog_name_fold(name)
    if name in BUILTIN_CATEGORY_KEYS or fold in RESERVED_CATEGORY_FOLDS:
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
           WHERE deleted_at_ms IS NULL
             AND (id=? OR name=? OR name_fold=?) LIMIT 1""",
        (name, name, fold),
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
            """UPDATE categories SET name=?,name_fold=?,parent_id=?,is_hidden=0,
               deleted_at_ms=NULL,deleted_reassign_to=NULL,created_by=?,
               updated_at_ms=? WHERE id=?""",
            (name, fold, parent_key, created_by, stamp, name),
        )
    else:
        db.execute(
            """INSERT INTO categories(id,name,parent_id,is_builtin,updated_at_ms,
                 name_fold,created_by)
               VALUES(?,?,?,0,?,?,?)""",
            (name, name, parent_key, stamp, fold, created_by),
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
    new_fold = catalog_name_fold(new_name)
    if new_name in BUILTIN_CATEGORY_KEYS or new_fold in RESERVED_CATEGORY_FOLDS:
        raise CatalogError("built-in category keys are reserved")
    if new_name == row["name"]:
        return {"renamed": False, "unchanged": True,
                "category": _category_payload(row)}
    duplicate = db.execute(
        """SELECT id FROM categories
           WHERE deleted_at_ms IS NULL AND id<>?
             AND (id=? OR name=? OR name_fold=?) LIMIT 1""",
        (row["id"], new_name, new_name, new_fold),
    ).fetchone()
    if duplicate is not None:
        raise CatalogError("a category with this name already exists")
    db.execute(
        "UPDATE categories SET name=?,name_fold=?,updated_at_ms=? WHERE id=?",
        (new_name, new_fold, _now_ms(now_ms), row["id"]),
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
        """UPDATE categories SET deleted_at_ms=?,updated_at_ms=?,is_hidden=0,
             deleted_reassign_to=?
           WHERE id=?""",
        (stamp, stamp, target["id"], row["id"]),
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
            """INSERT INTO categories(id,name,parent_id,is_builtin,name_fold,
                 created_by,revision)
               VALUES(?,?,NULL,?,?,'transaction',1)""",
            (parent_key, parent_key, 1 if parent_key in CATEGORIES else 0,
             catalog_name_fold(parent_key)),
        )
    if supplied and parent_key is not None:
        parent_row = category_row(db, parent_key)
        if parent_row is not None and parent_row["is_hidden"]:
            raise CatalogError("a hidden category cannot be a parent")
        _assert_parent_is_top_level(db, parent_key)
        _assert_no_active_children(db, key)

    if row is None:
        db.execute(
            """INSERT INTO categories(id,name,parent_id,is_builtin,name_fold,
                 created_by,revision)
               VALUES(?,?,?,?,?,'transaction',1)""",
            (key, key, parent_key, 1 if key in CATEGORIES else 0,
             catalog_name_fold(key)),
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


def resolve_ledger_category(db: sqlite3.Connection, raw_key: str) -> str:
    """Return the category string to store for an incoming ledger row.

    This is the write-path counterpart of the catalog tombstone: an old client
    may still send a key that another device deleted. Deletion wins, so the row
    is remapped to the tombstone's reassign target (OTHER when it is gone or
    unknown) instead of keeping a dead key. Every other value keeps the caller's
    exact spelling, preserving pre-catalog client behaviour.
    """
    key = normalize_category_key(raw_key)
    row = category_row(db, key)
    if row is None:
        return raw_key
    if row["deleted_at_ms"] is None:
        return row["id"]
    target = row["deleted_reassign_to"]
    if target:
        target_row = find_category(db, target)
        if target_row is not None:
            return target_row["id"]
    return "OTHER"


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
    icon: str | None = None,
    now_ms: int | None = None,
) -> int:
    """Resolve an implicit tag write by name, never reviving a tombstone.

    Old clients tag by name. The lookup follows a rename through tag_aliases so
    ``旅行`` still reaches a tag now displayed as ``出差``. If every candidate is
    tombstoned the caller must drop the tag and warn; only an explicit
    ``create_tag`` may revive it.

    ``icon`` is optional metadata from a newer client. None means "this peer
    has no icon to contribute" and leaves an existing row untouched; an empty
    string is the same because "no icon" is the column default.
    """
    name = normalize_tag_name(raw_name)
    icon_value = normalize_tag_icon(icon)
    fold = catalog_name_fold(name)
    row = db.execute(
        """SELECT * FROM tags
           WHERE name=? COLLATE NOCASE AND deleted_at_ms IS NULL LIMIT 1""",
        (name,),
    ).fetchone()
    if row is None:
        row = db.execute(
            """SELECT t.* FROM tag_aliases a JOIN tags t ON t.id=a.tag_id
               WHERE a.name_fold=? LIMIT 1""",
            (fold,),
        ).fetchone()
    if row is None:
        row = db.execute("SELECT * FROM tags WHERE key=?", (name,)).fetchone()
    if row is not None:
        if row["deleted_at_ms"] is not None:
            raise DeletedTagError("tag was deleted; create it explicitly")
        if icon_value and icon_value != row["icon"]:
            # The catalog revision trigger watches `icon`, so this row is
            # republished to other devices without touching any transaction.
            db.execute(
                "UPDATE tags SET icon=?,updated_at_ms=? WHERE id=?",
                (icon_value, _now_ms(now_ms), row["id"]),
            )
        return int(row["id"])
    stamp = _now_ms(now_ms)
    cursor = db.execute(
        """INSERT INTO tags(name,key,name_fold,color_argb,created_at_ms,
             updated_at_ms,created_by,icon)
           VALUES(?,?,?,?,?,?,'transaction',?)""",
        (name, name, fold, color_argb, stamp, stamp, icon_value),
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


def find_tag(db: sqlite3.Connection, raw_identifier: str):
    """Resolve one active tag by its display name (case-insensitive)."""
    name = normalize_tag_name(raw_identifier)
    return db.execute(
        "SELECT * FROM tags WHERE name=? COLLATE NOCASE AND deleted_at_ms IS NULL",
        (name,),
    ).fetchone()


def _tag_payload(row) -> dict:
    return {
        "id": int(row["id"]),
        "name": row["name"],
        "color_argb": row["color_argb"],
        "icon": row["icon"],
        "created_at_ms": int(row["created_at_ms"]),
        "updated_at_ms": int(row["updated_at_ms"]),
    }


def tag_transaction_count(db: sqlite3.Connection, tag_id: int) -> int:
    """Number of distinct ledger rows linked to one tag."""
    return int(db.execute(
        "SELECT COUNT(DISTINCT tx_id) FROM transaction_tags WHERE tag_id=?",
        (int(tag_id),),
    ).fetchone()[0])


def _bump_tag_revision(db: sqlite3.Connection, tag_id: int) -> int:
    """Make a tag-only change visible to already-synced devices.

    Tag names are joined into the journal at read time, so a rename changes no
    transaction column and the ordinary journal trigger would stay silent.
    Bumping tag_revision emits one upsert per linked row and the next pull
    carries the new name, exactly like a link change already does.
    """
    return db.execute(
        """UPDATE transactions SET tag_revision=tag_revision+1
           WHERE id IN (SELECT tx_id FROM transaction_tags WHERE tag_id=?)""",
        (int(tag_id),),
    ).rowcount


def _validate_tag_color(color_argb) -> int | None:
    if color_argb is None:
        return None
    if isinstance(color_argb, bool) or not isinstance(color_argb, int):
        raise CatalogError("color_argb must be a 32-bit ARGB integer")
    if not -(2**31) <= color_argb <= 2**32 - 1:
        raise CatalogError("color_argb must be a 32-bit ARGB integer")
    return color_argb


def create_tag(
    db: sqlite3.Connection,
    raw_name: str,
    *,
    color_argb: int | None = None,
    icon: str | None = None,
    now_ms: int | None = None,
) -> dict:
    """Create a tag, or explicitly revive the tombstone of the same key.

    The key is the sync identity, matching the Android catalog; the display
    name may change later through ``rename_tag``. A live duplicate is rejected.
    A tombstoned key is reused on an explicit create because deletion is
    terminal only for implicit tagging and old clients. ``icon`` is optional
    and, when empty, keeps whatever the revived row already had.
    """
    name = normalize_tag_name(raw_name)
    icon_value = normalize_tag_icon(icon)
    fold = catalog_name_fold(name)
    color = _validate_tag_color(color_argb)
    alias = db.execute(
        """SELECT tag_id FROM tag_aliases
           WHERE name_fold=? AND tag_id<>COALESCE(
             (SELECT id FROM tags WHERE key=?),-1) LIMIT 1""",
        (fold, name),
    ).fetchone()
    if alias is not None:
        raise CatalogError("this name is an alias of another tag")
    duplicate = db.execute(
        """SELECT id FROM tags
           WHERE deleted_at_ms IS NULL
             AND (key=? OR name=? COLLATE NOCASE OR name_fold=?) LIMIT 1""",
        (name, name, fold),
    ).fetchone()
    if duplicate is not None:
        raise CatalogError("a tag with this name already exists")
    row = db.execute("SELECT * FROM tags WHERE key=?", (name,)).fetchone()
    if row is None:
        row = db.execute(
            """SELECT * FROM tags WHERE name=? COLLATE NOCASE AND key<>?""",
            (name, name),
        ).fetchone()
    stamp = _now_ms(now_ms)
    if row is not None:
        db.execute(
            """UPDATE tags SET name=?,name_fold=?,color_argb=?,deleted_at_ms=NULL,
               created_by='catalog',updated_at_ms=?,
               icon=CASE WHEN ?='' THEN icon ELSE ? END,
               key=CASE WHEN key='' THEN ? ELSE key END
               WHERE id=?""",
            (name, fold, color if color is not None else row["color_argb"],
             stamp, icon_value, icon_value, name, row["id"]),
        )
        return {"created": True, "revived": True,
                "tag": _tag_payload(db.execute(
                    "SELECT * FROM tags WHERE id=?", (row["id"],)).fetchone())}
    cursor = db.execute(
        """INSERT INTO tags(name,key,name_fold,color_argb,created_at_ms,
             updated_at_ms,created_by,icon)
           VALUES(?,?,?,?,?,?,'catalog',?)""",
        (name, name, fold, color, stamp, stamp, icon_value),
    )
    return {"created": True, "revived": False,
            "tag": _tag_payload(db.execute(
                "SELECT * FROM tags WHERE id=?", (cursor.lastrowid,)).fetchone())}


def rename_tag(
    db: sqlite3.Connection,
    raw_identifier: str,
    raw_new_name: str,
    *,
    now_ms: int | None = None,
) -> dict:
    """Rename a tag's display name, keeping every existing link.

    Tag identity is the case-insensitive name; links use the numeric id, so a
    rename never re-tags a transaction. Linked rows get a tag_revision bump so
    a device that already synced pulls the new name from the journal.
    """
    row = find_tag(db, raw_identifier)
    if row is None:
        raise CatalogError("tag not found")
    new_name = normalize_tag_name(raw_new_name)
    new_fold = catalog_name_fold(new_name)
    if new_name == row["name"]:
        return {"renamed": False, "unchanged": True,
                "tag": _tag_payload(row), "transactions_updated": 0}
    duplicate = db.execute(
        """SELECT id FROM tags
           WHERE deleted_at_ms IS NULL AND id<>?
             AND (key=? OR name=? COLLATE NOCASE OR name_fold=?)
           LIMIT 1""",
        (row["id"], new_name, new_name, new_fold),
    ).fetchone()
    if duplicate is not None:
        raise CatalogError("a tag with this name already exists")
    alias = db.execute(
        "SELECT tag_id FROM tag_aliases WHERE name_fold=? AND tag_id<>? LIMIT 1",
        (new_fold, row["id"]),
    ).fetchone()
    if alias is not None:
        raise CatalogError("this name is an alias of another tag")
    stamp = _now_ms(now_ms)
    db.execute(
        "UPDATE tags SET name=?,name_fold=?,updated_at_ms=? WHERE id=?",
        (new_name, new_fold, stamp, row["id"]),
    )
    # Old clients tag by name only. Remember the previous name so their next
    # write still reaches this tag instead of creating a second one.
    db.execute(
        """INSERT INTO tag_aliases(name_fold,tag_id,old_name,created_at_ms)
           VALUES(?,?,?,?)
           ON CONFLICT(name_fold) DO UPDATE SET
             tag_id=excluded.tag_id,old_name=excluded.old_name,
             created_at_ms=excluded.created_at_ms""",
        (catalog_name_fold(row["name"]), row["id"], row["name"], stamp),
    )
    bumped = _bump_tag_revision(db, row["id"])
    return {"renamed": True, "unchanged": False,
            "tag": _tag_payload(db.execute(
                "SELECT * FROM tags WHERE id=?", (row["id"],)).fetchone()),
            "transactions_updated": bumped}


def delete_tag(
    db: sqlite3.Connection,
    raw_identifier: str,
    *,
    now_ms: int | None = None,
) -> dict:
    """Tombstone a tag and detach it from every ledger row.

    This mirrors the Android ``TagRepository.deleteTag``: links are removed so
    no transaction keeps a dangling association, and the tag row keeps a
    ``deleted_at_ms`` tombstone so a new client can distinguish "deleted" from
    "never existed". Link deletion fires the existing tag_revision triggers,
    which publish the new tag set to devices. Money, category and timestamp
    columns are never touched.
    """
    row = find_tag(db, raw_identifier)
    if row is None:
        raise CatalogError("tag not found")
    affected = tag_transaction_count(db, row["id"])
    links = db.execute(
        "DELETE FROM transaction_tags WHERE tag_id=?", (row["id"],)
    ).rowcount
    stamp = _now_ms(now_ms)
    db.execute(
        "UPDATE tags SET deleted_at_ms=?,updated_at_ms=? WHERE id=?",
        (stamp, stamp, row["id"]),
    )
    return {
        "deleted": True,
        "tag": row["name"],
        "tag_id": int(row["id"]),
        "detached_transactions": affected,
        "links_removed": links,
    }


def normalize_tag_names(raw_names, field: str) -> list[str]:
    if not isinstance(raw_names, (list, tuple)):
        raise CatalogError(f"{field} must be an array of tag names")
    names: list[str] = []
    seen: set[str] = set()
    for raw in raw_names:
        name = normalize_tag_name(raw)
        key = tag_identity(name)
        if key in seen:
            continue
        seen.add(key)
        names.append(name)
    if len(names) > MAX_TAGS_PER_TRANSACTION:
        raise CatalogError(
            f"a transaction is limited to {MAX_TAGS_PER_TRANSACTION} tags"
        )
    return names


def update_transaction_tags(
    db: sqlite3.Connection,
    tx_id: int,
    add_tags: Iterable[str] = (),
    remove_tags: Iterable[str] = (),
    *,
    now_ms: int | None = None,
) -> dict:
    """Attach and/or detach tags on one ledger row without touching money.

    Only real link changes are written, so repeating the same request emits no
    extra sync revision. Both lists are normalized like every other tag write;
    a name cannot appear in both lists. The resulting tag count is checked
    against ``MAX_TAGS_PER_TRANSACTION`` before anything is written, so a
    failure cannot leave the row half-tagged.
    """
    if isinstance(tx_id, bool) or not isinstance(tx_id, int) or tx_id < 1:
        raise CatalogError("bad transaction ID")
    if db.execute("SELECT 1 FROM transactions WHERE id=?", (tx_id,)).fetchone() is None:
        raise CatalogError("transaction not found")
    additions = normalize_tag_names(add_tags, "add_tags")
    removals = normalize_tag_names(remove_tags, "remove_tags")
    overlap = ({tag_identity(name) for name in additions}
               & {tag_identity(name) for name in removals})
    if overlap:
        raise CatalogError("a tag cannot be added and removed in the same request")

    current = db.execute(
        """SELECT t.id AS id,t.name AS name FROM transaction_tags tt
           JOIN tags t ON t.id=tt.tag_id
           WHERE tt.tx_id=? AND t.deleted_at_ms IS NULL""",
        (tx_id,),
    ).fetchall()
    current_ids = {int(row["id"]) for row in current}
    current_keys = {tag_identity(row["name"]) for row in current}

    removed_ids: set[int] = set()
    for name in removals:
        found = db.execute(
            "SELECT id FROM tags WHERE name=? COLLATE NOCASE", (name,)
        ).fetchone()
        if found is not None:
            removed_ids.add(int(found["id"]))
    projected = current_ids - removed_ids
    for name in additions:
        found = db.execute(
            "SELECT id FROM tags WHERE name=? COLLATE NOCASE", (name,)
        ).fetchone()
        if found is not None:
            projected.add(int(found["id"]))
        else:
            # ensure_tag will insert a new row; a sentinel keeps the pre-write
            # bound check honest without creating anything yet.
            projected.add(-len(projected) - 1)
    if len(projected) > MAX_TAGS_PER_TRANSACTION:
        raise CatalogError(
            f"a transaction is limited to {MAX_TAGS_PER_TRANSACTION} tags"
        )

    for tag_id in removed_ids & current_ids:
        db.execute(
            "DELETE FROM transaction_tags WHERE tx_id=? AND tag_id=?",
            (tx_id, tag_id),
        )
    for name in additions:
        tag_id = ensure_tag(db, name, now_ms=now_ms)
        if tag_id not in current_ids:
            db.execute(
                "INSERT OR IGNORE INTO transaction_tags(tx_id,tag_id) VALUES(?,?)",
                (tx_id, tag_id),
            )

    final = tag_names(db, tx_id)
    final_keys = {tag_identity(name) for name in final}
    return {
        "tags": final,
        "added": [name for name in additions if tag_identity(name) not in current_keys],
        "removed": [name for name in removals if tag_identity(name) in current_keys],
        "changed": any(
            tag_identity(name) not in current_keys for name in additions
        ) or any(tag_identity(name) in current_keys for name in removals),
        "tag_count": len(final_keys),
    }


def set_transaction_tags(
    db: sqlite3.Connection,
    tx_id: int,
    raw_names: Iterable[str],
    *,
    icons: dict[str, str] | None = None,
    now_ms: int | None = None,
) -> None:
    """Replace one transaction's tag links without touching money columns.

    Only real additions/removals are written, so a retry with the same tags
    does not emit an extra sync revision.

    ``icons`` is optional metadata keyed by [tag_identity] (the same ASCII-only
    fold the tags table uses). It only decorates a tag definition; membership
    is still decided solely by name, which keeps old-client semantics intact.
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
    wanted: set[int] = set()
    for name in names:
        try:
            wanted.add(ensure_tag(
                db, name,
                icon=(icons or {}).get(tag_identity(name)),
                now_ms=now_ms,
            ))
        except DeletedTagError:
            # Deletion wins for implicit writes. The transaction itself still
            # saves with its other tags; an explicit create_tag is the only
            # path that may revive the tombstone.
            _log.warning(
                "dropped implicit tag %r: it was deleted on the server",
                name,
            )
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
    """Attach the current tags, tag icons and category parent to journal records.

    Journal payloads store only the fields old clients already understand.
    Tags and parents are joined at read time so a tag change or a category
    re-parent is visible on the next pull without rewriting history.
    ``tag_refs`` carries the same set with immutable keys and the optional
    icon, and is only present when at least one tag has an icon; an old client
    keeps reading ``tags`` alone and sees no wire change otherwise.
    """
    event_ids = [record["event_id"] for record in records if record]
    transaction_ids: dict[str, int] = {}
    categories: dict[str, str | None] = {}
    tags_by_tx: dict[int, list[dict]] = {}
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
                f"""SELECT tt.tx_id AS tx_id,t.`key` AS tag_key,
                           t.name AS name,t.icon AS icon
                    FROM transaction_tags tt
                    JOIN tags t ON t.id=tt.tag_id
                    WHERE tt.tx_id IN ({id_placeholders})
                      AND t.deleted_at_ms IS NULL
                    ORDER BY t.name""",
                ids,
            ):
                tags_by_tx.setdefault(int(row["tx_id"]), []).append({
                    "key": row["tag_key"] or row["name"],
                    "name": row["name"],
                    "icon": row["icon"] or "",
                })
    parent_by_key = {
        row["id"]: row["parent_id"]
        for row in db.execute("SELECT id,parent_id FROM categories")
    }
    for record in records:
        if record is None:
            continue
        event_id = record.get("event_id")
        tx_id = transaction_ids.get(event_id)
        refs = tags_by_tx.get(tx_id, []) if tx_id is not None else []
        record["tags"] = [ref["name"] for ref in refs]
        # Emit the keyed form only when it actually carries icon data. A ledger
        # without tag icons then keeps the exact old pull body, so the
        # old-client byte-compatibility contract stays intact; a client that
        # needs keys already sends them on push and can fall back to `tags`.
        tag_refs = []
        for ref in refs:
            entry = {"key": ref["key"], "name": ref["name"]}
            if ref["icon"]:
                entry["icon"] = ref["icon"]
            tag_refs.append(entry)
        if any(ref["icon"] for ref in refs):
            record["tag_refs"] = tag_refs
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
