"""Ledger catalog interface shared by sync, import and MCP."""
from __future__ import annotations

import sqlite3

from catalog_common import CatalogError, catalog_name_fold
from catalog_schema import schema
from ledger_categories import (
    BUILTIN_CATEGORY_KEYS,
    LOCKED_CATEGORY_KEYS,
    MAX_CATEGORY_KEY_LENGTH,
    RESERVED_CATEGORY_FOLDS,
    normalize_category_key,
    category_row,
    find_category,
    writable_category_key,
    category_filter_keys,
    create_category,
    rename_category,
    hide_category,
    restore_category,
    delete_category,
    ensure_category,
    resolve_ledger_category,
    category_parent_id,
)
from ledger_tags import (
    MAX_TAG_ICON_LENGTH,
    MAX_TAG_NAME_LENGTH,
    MAX_TAGS_PER_TRANSACTION,
    DeletedTagError,
    normalize_tag_name,
    normalize_tag_icon,
    tag_identity,
    ensure_tag,
    tag_names,
    find_tag,
    tag_transaction_count,
    create_tag,
    rename_tag,
    delete_tag,
    normalize_tag_names,
    update_transaction_tags,
    set_transaction_tags,
)
from wallos_ledger import CATEGORIES

__all__ = [
    "CatalogError",
    "CATEGORIES",
    "catalog_name_fold",
    "schema",
    "enrich_records",
    "BUILTIN_CATEGORY_KEYS",
    "LOCKED_CATEGORY_KEYS",
    "MAX_CATEGORY_KEY_LENGTH",
    "RESERVED_CATEGORY_FOLDS",
    "normalize_category_key",
    "category_row",
    "find_category",
    "writable_category_key",
    "category_filter_keys",
    "create_category",
    "rename_category",
    "hide_category",
    "restore_category",
    "delete_category",
    "ensure_category",
    "resolve_ledger_category",
    "category_parent_id",
    "MAX_TAG_ICON_LENGTH",
    "MAX_TAG_NAME_LENGTH",
    "MAX_TAGS_PER_TRANSACTION",
    "DeletedTagError",
    "normalize_tag_name",
    "normalize_tag_icon",
    "tag_identity",
    "ensure_tag",
    "tag_names",
    "find_tag",
    "tag_transaction_count",
    "create_tag",
    "rename_tag",
    "delete_tag",
    "normalize_tag_names",
    "update_transaction_tags",
    "set_transaction_tags",
]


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
