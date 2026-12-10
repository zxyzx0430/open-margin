"""Category keys, hierarchy and transaction reassignment."""
from __future__ import annotations

import sqlite3

from catalog_common import CatalogConflict, CatalogError, CatalogNotFound, _now_ms, catalog_name_fold
from wallos_ledger import CATEGORIES


MAX_CATEGORY_KEY_LENGTH = 45

# Built-in keys are the enum-style names already stored in transactions.category.
# Renaming them would split the label from the key historical rows carry, and
# OTHER/TRANSFER are the fallbacks every delete/review path relies on.
BUILTIN_CATEGORY_KEYS = frozenset(CATEGORIES)
LOCKED_CATEGORY_KEYS = frozenset(("OTHER", "TRANSFER"))


def normalize_category_key(raw: str) -> str:
    if not isinstance(raw, str):
        raise CatalogError("category key must be text")
    key = raw.strip()
    if not key:
        raise CatalogError("category key cannot be empty")
    if len(key) > MAX_CATEGORY_KEY_LENGTH:
        raise CatalogError(f"category key is limited to {MAX_CATEGORY_KEY_LENGTH} characters")
    return key


# A custom category may not reuse a built-in key or display label. Built-in
# labels are what old clients send and what the built-in rows already show.
RESERVED_CATEGORY_FOLDS = frozenset(
    catalog_name_fold(name) for name in (*CATEGORIES.keys(), *CATEGORIES.values())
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
        raise CatalogNotFound(f"unknown category: {raw_identifier}")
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
        raise CatalogConflict("category hierarchy supports at most two levels")


def _has_active_children(db: sqlite3.Connection, key: str) -> bool:
    return db.execute(
        """SELECT 1 FROM categories
           WHERE parent_id=? AND deleted_at_ms IS NULL LIMIT 1""",
        (key,),
    ).fetchone() is not None


def _assert_no_active_children(db: sqlite3.Connection, key: str) -> None:
    if _has_active_children(db, key):
        raise CatalogConflict("a category with children cannot become a child")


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
        raise CatalogConflict("built-in category keys are reserved")
    parent_key = None
    if parent_id is not None:
        parent = find_category(db, parent_id)
        if parent is None:
            raise CatalogNotFound("parent category not found")
        _assert_parent_is_top_level(db, parent["id"])
        if parent["is_hidden"]:
            raise CatalogConflict("a hidden category cannot be a parent")
        parent_key = parent["id"]
    duplicate = db.execute(
        """SELECT id FROM categories
           WHERE deleted_at_ms IS NULL
             AND (id=? OR name=? OR name_fold=?) LIMIT 1""",
        (name, name, fold),
    ).fetchone()
    if duplicate is not None:
        raise CatalogConflict("a category with this name already exists")
    existing = category_row(db, name)
    if existing is not None and existing["is_builtin"]:
        raise CatalogConflict("built-in category keys are reserved")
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
        raise CatalogNotFound("category not found")
    if row["is_builtin"]:
        raise CatalogConflict("built-in categories cannot be renamed")
    new_name = normalize_category_key(raw_new_name)
    new_fold = catalog_name_fold(new_name)
    if new_name in BUILTIN_CATEGORY_KEYS or new_fold in RESERVED_CATEGORY_FOLDS:
        raise CatalogConflict("built-in category keys are reserved")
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
        raise CatalogConflict("a category with this name already exists")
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
        raise CatalogNotFound("category not found")
    if row["id"] in LOCKED_CATEGORY_KEYS:
        raise CatalogConflict("OTHER and TRANSFER are reserved and cannot be hidden")
    if _has_active_children(db, row["id"]):
        raise CatalogConflict("move or delete child categories first")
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
        raise CatalogNotFound("category not found")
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
        raise CatalogNotFound("category not found")
    if row["is_builtin"]:
        raise CatalogError(
            "built-in categories cannot be deleted; hide the category instead"
        )
    if row["id"] in LOCKED_CATEGORY_KEYS:
        raise CatalogConflict("OTHER and TRANSFER are reserved and cannot be deleted")
    if _has_active_children(db, row["id"]):
        raise CatalogConflict("move or delete child categories first")
    target = find_category(db, reassign_to) if reassign_to is not None else None
    if target is None:
        raise CatalogNotFound("reassignment target category not found")
    if target["id"] == row["id"]:
        raise CatalogError("cannot reassign to the category being deleted")
    if target["is_hidden"]:
        raise CatalogConflict("reassignment target category is hidden")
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
        raise CatalogConflict("built-in categories must stay at the top level")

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
            raise CatalogConflict("a hidden category cannot be a parent")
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
        raise CatalogConflict("built-in categories must stay at the top level")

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


def category_parent_id(db: sqlite3.Connection, key: str) -> str | None:
    row = db.execute("SELECT parent_id FROM categories WHERE id=?", (key,)).fetchone()
    return row["parent_id"] if row is not None else None
