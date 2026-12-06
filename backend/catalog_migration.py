"""Online catalog identity migration (catalog_identity_v1).

Runs inside ``app._initialize_database`` after ``sync_v2.schema`` so a category
normalization is published through the transaction journal. Everything here is
additive and idempotent: a marker row plus the presence of the new columns make
a second start a no-op, and any failure rolls the whole initializer back.

Only provable historical normalizations are applied: a built-in label is
rewritten to its enum key when no active custom category uses that name. All
ambiguous or duplicated rows are reported in ``ledger_settings`` and left
untouched.
"""
from __future__ import annotations

import json
import logging
import sqlite3
import time
from pathlib import Path

from ledger_catalog import CATEGORIES, catalog_name_fold

_log = logging.getLogger(__name__)

MARKER_KEY = "catalog_identity_v1"
REPORT_KEY = "catalog_migration_report_v1"
REQUIRED_COLUMNS = {
    "categories": {"name_fold", "created_by", "revision", "deleted_reassign_to"},
    "tags": {"key", "name_fold", "revision", "created_by"},
}

# Exact display labels (after fold) that old clients and imports stored as
# category strings. This is deliberately not a synonym map: only the names in
# the plan are rewritten, and only when the catalog has no active custom row
# with the same name.
BUILTIN_LABEL_ALIASES = {
    "餐饮": "FOOD",
    "交通": "TRANSPORT",
    "购物": "SHOPPING",
    "娱乐": "ENTERTAINMENT",
    "住房": "HOUSING",
    "水电": "UTILITIES",
    "水电通信": "UTILITIES",
    "医疗": "HEALTH",
    "教育": "EDUCATION",
    "学习": "EDUCATION",
    "会员订阅": "SUBSCRIPTION",
    "工资": "SALARY",
    "奖金": "BONUS",
    "理财": "INVESTMENT",
    "保险": "INSURANCE",
    "红包": "GIFT",
    "转账": "TRANSFER",
    "其他": "OTHER",
    "其它": "OTHER",
}
ALIAS_BY_FOLD = {catalog_name_fold(name): key for name, key in BUILTIN_LABEL_ALIASES.items()}


def _columns(db: sqlite3.Connection, table: str) -> set[str]:
    return {row["name"] for row in db.execute(f"PRAGMA table_info({table})")}


def _has_catalog(db: sqlite3.Connection) -> bool:
    return db.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='categories'"
    ).fetchone() is not None


def migration_pending(db: sqlite3.Connection) -> bool:
    """Cheap pre-transaction check used to take a safe backup first."""
    if db.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='ledger_settings'"
    ).fetchone() is None:
        # Brand-new database: the initializer creates every table in this run.
        return False
    columns_ready = all(
        required <= _columns(db, table)
        for table, required in REQUIRED_COLUMNS.items()
        if db.execute(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)
        ).fetchone() is not None
    )
    marker = db.execute(
        "SELECT value FROM ledger_settings WHERE key=?", (MARKER_KEY,)
    ).fetchone()
    return marker is None or not columns_ready


def _db_path(db: sqlite3.Connection) -> Path | None:
    for row in db.execute("PRAGMA database_list"):
        if row["name"] == "main" and row["file"]:
            return Path(row["file"])
    return None


def make_pre_migration_backup(db: sqlite3.Connection) -> Path | None:
    """Snapshot the database before the migration starts.

    The copy is a standalone, integrity-checked SQLite file beside the ledger.
    The caller logs its path; the filename contains no credentials.
    """
    source = _db_path(db)
    if source is None or not source.is_file():
        return None
    from backup_snapshot import snapshot_one

    folder = source.parent / "catalog-migration-backups"
    folder.mkdir(parents=True, exist_ok=True, mode=0o700)
    stamp = time.strftime("%Y%m%dT%H%M%S", time.gmtime())
    destination = folder / f"{source.name}.pre-catalog-v1.{stamp}.sqlite3"
    suffix = 0
    while destination.exists():
        suffix += 1
        destination = folder / (
            f"{source.name}.pre-catalog-v1.{stamp}-{suffix}.sqlite3"
        )
    snapshot_one(source, destination)
    return destination


def _distinct_categories(db: sqlite3.Connection, table: str) -> set[str]:
    if db.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)
    ).fetchone() is None:
        return set()
    return {
        row[0]
        for row in db.execute(f"SELECT DISTINCT category FROM {table}")
        if isinstance(row[0], str) and row[0]
    }


def _active_custom_folds(db: sqlite3.Connection) -> set[str]:
    return {
        catalog_name_fold(row["name"] or row["id"])
        for row in db.execute(
            """SELECT id,name,name_fold FROM categories
               WHERE is_builtin=0 AND deleted_at_ms IS NULL"""
        )
    }


def _backfill(db: sqlite3.Connection) -> None:
    for row in db.execute("SELECT id,name,name_fold FROM categories").fetchall():
        fold = row["name_fold"] or catalog_name_fold(row["name"] or row["id"])
        if fold != row["name_fold"]:
            db.execute(
                "UPDATE categories SET name_fold=? WHERE id=?", (fold, row["id"])
            )
    db.execute(
        """UPDATE categories SET created_by='builtin'
           WHERE is_builtin=1 AND created_by='unknown'"""
    )
    for row in db.execute("SELECT id,name,key,name_fold FROM tags").fetchall():
        key = row["key"] or row["name"]
        fold = row["name_fold"] or catalog_name_fold(row["name"] or key)
        if key != row["key"] or fold != row["name_fold"]:
            db.execute(
                "UPDATE tags SET key=?,name_fold=? WHERE id=?",
                (key, fold, row["id"]),
            )


def _normalize(db: sqlite3.Connection) -> dict:
    """Rewrite provable built-in labels and collect counts for the report."""
    custom_folds = _active_custom_folds(db)
    normalized = {"transactions": 0, "splits": 0, "rules": 0}
    skipped_refunds: list[int] = []
    ambiguous: list[str] = []

    for table, counter in (
        ("transactions", "transactions"),
        ("transaction_splits", "splits"),
        ("merchant_rules", "rules"),
    ):
        for value in sorted(_distinct_categories(db, table)):
            target = ALIAS_BY_FOLD.get(catalog_name_fold(value))
            if target is None or target == value:
                continue
            if catalog_name_fold(value) in custom_folds:
                if value not in ambiguous:
                    ambiguous.append(value)
                continue
            if target == "TRANSFER" and table == "transactions":
                linked = {
                    int(row[0])
                    for row in db.execute(
                        """SELECT id FROM transactions
                           WHERE category=? AND (id IN
                             (SELECT original_tx_id FROM refund_links)
                             OR id IN (SELECT refund_tx_id FROM refund_links))""",
                        (value,),
                    )
                }
                if linked:
                    skipped_refunds.extend(sorted(linked - set(skipped_refunds)))
                normalized[counter] += db.execute(
                    """UPDATE transactions SET category=?
                       WHERE category=? AND id NOT IN
                         (SELECT original_tx_id FROM refund_links)
                       AND id NOT IN (SELECT refund_tx_id FROM refund_links)""",
                    (target, value),
                ).rowcount
                continue
            normalized[counter] += db.execute(
                f"UPDATE {table} SET category=? WHERE category=?", (target, value)
            ).rowcount
    return {
        "normalized": normalized,
        "skipped_refund_transaction_ids": skipped_refunds,
        "ambiguous_category_names": ambiguous,
    }


def _fill_definitions(db: sqlite3.Connection) -> list[str]:
    """Create a definition for category strings that still have none."""
    known = {row[0] for row in db.execute("SELECT id FROM categories")}
    adopted: list[str] = []
    keys: set[str] = set()
    for table in ("transactions", "transaction_splits", "merchant_rules"):
        keys.update(_distinct_categories(db, table))
    stamp = int(time.time() * 1000)
    for key in sorted(keys - known):
        builtin = key in CATEGORIES
        db.execute(
            """INSERT INTO categories(id,name,is_builtin,name_fold,created_by,
                 revision,updated_at_ms)
               VALUES(?,?,?,?,'migration',1,?)""",
            (key, CATEGORIES.get(key, key), 1 if builtin else 0,
             catalog_name_fold(CATEGORIES.get(key, key)), stamp),
        )
        adopted.append(key)
    return adopted


def _duplicate_groups(db: sqlite3.Connection, table: str, label: str) -> list[dict]:
    rows = db.execute(
        f"""SELECT name_fold AS fold,GROUP_CONCAT({label}) AS names,
                   COUNT(*) AS n FROM {table}
            WHERE deleted_at_ms IS NULL AND name_fold<>''
            GROUP BY name_fold HAVING n>1 ORDER BY fold"""
    ).fetchall()
    return [
        {"fold": row["fold"], "names": row["names"].split(",")}
        for row in rows
    ]


def _report(db: sqlite3.Connection, *, normalized: dict, adopted: list[str],
            build: dict) -> dict:
    builtin_folds = {
        catalog_name_fold(name) for name in (*CATEGORIES.keys(), *CATEGORIES.values())
    }
    custom_with_builtin_name = [
        {"key": row["id"], "name": row["name"]}
        for row in db.execute(
            """SELECT id,name FROM categories
               WHERE is_builtin=0 AND deleted_at_ms IS NULL ORDER BY id"""
        )
        if catalog_name_fold(row["name"] or row["id"]) in builtin_folds
    ]
    long_categories = [
        {"key": row["id"], "name": row["name"]}
        for row in db.execute(
            """SELECT id,name FROM categories
               WHERE is_builtin=0 AND deleted_at_ms IS NULL AND LENGTH(name)>20
               ORDER BY id"""
        )
    ]
    long_tags = [
        {"key": row["key"] or row["name"], "name": row["name"]}
        for row in db.execute(
            """SELECT key,name FROM tags
               WHERE deleted_at_ms IS NULL AND LENGTH(name)>24 ORDER BY name"""
        )
    ]
    return {
        "version": 1,
        "generated_at_ms": int(time.time() * 1000),
        **normalized,
        "adopted_category_keys": adopted,
        "duplicate_category_folds": _duplicate_groups(db, "categories", "id"),
        "duplicate_tag_folds": _duplicate_groups(db, "tags", "name"),
        "custom_categories_using_builtin_names": custom_with_builtin_name,
        "long_category_names": long_categories,
        "long_tag_names": long_tags,
        **build,
    }


def migrate(db: sqlite3.Connection) -> None:
    if not _has_catalog(db):
        return
    columns_ready = all(
        required <= _columns(db, table) for table, required in REQUIRED_COLUMNS.items()
    )
    marker = db.execute(
        "SELECT value FROM ledger_settings WHERE key=?", (MARKER_KEY,)
    ).fetchone()
    if marker is not None and columns_ready:
        return

    _backfill(db)
    normalization = _normalize(db)
    adopted = _fill_definitions(db)

    maximum = max(
        int(db.execute("SELECT COALESCE(MAX(revision),1) FROM categories").fetchone()[0]),
        int(db.execute("SELECT COALESCE(MAX(revision),1) FROM tags").fetchone()[0]),
        1,
    )
    db.execute(
        """INSERT INTO ledger_settings(key,value) VALUES('catalog_revision',?)
           ON CONFLICT(key) DO UPDATE SET value=excluded.value""",
        (str(maximum),),
    )
    report = _report(
        db,
        normalized=normalization,
        adopted=adopted,
        build={},
    )
    db.execute(
        """INSERT INTO ledger_settings(key,value) VALUES(?,?)
           ON CONFLICT(key) DO UPDATE SET value=excluded.value""",
        (REPORT_KEY, json.dumps(report, ensure_ascii=False, sort_keys=True)),
    )
    db.execute(
        """INSERT INTO ledger_settings(key,value) VALUES(?,'1')
           ON CONFLICT(key) DO UPDATE SET value='1'""",
        (MARKER_KEY,),
    )
    _log.info(
        "catalog identity migration applied: normalized=%s adopted=%s",
        normalization["normalized"], len(adopted),
    )
