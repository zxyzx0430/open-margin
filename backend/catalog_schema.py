"""Create and upgrade the SQLite catalog schema."""
from __future__ import annotations

import sqlite3

from catalog_common import catalog_name_fold
from wallos_ledger import CATEGORIES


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
    # Keep request_hash readable by older backends and old database receipts.
    _add_columns(db, "catalog_mutations", {
        "request_fields_hash": "TEXT",
        "conflicts_json": "TEXT",
    })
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
