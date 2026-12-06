"""Shared SQLite snapshot mechanics for deploy backups and MCP backup tools.

``deploy/backup.py`` and the MCP backup tools use the same online-backup,
journal-mode conversion, integrity check and manifest layout. A backup is a
zip containing ``transactions.sqlite3``, optional ``wallos.sqlite3`` /
``oauth.sqlite3`` and ``manifest.json``.

Restore deliberately replaces table *data* inside one SQLite transaction. It
never swaps live database files, so a failure rolls back to the exact prior
state instead of leaving a half-restored database.
"""
from __future__ import annotations

import hashlib
import io
import json
import os
import sqlite3
import tempfile
import zipfile
from contextlib import ExitStack, closing
from datetime import datetime, timezone
from pathlib import Path

_DEFAULT_FINANCE_DB = Path(os.getenv(
    "FINANCE_DB",
    str(Path(os.getenv("FINANCE_DATA_DIR", "/data/finance")) / "finance.sqlite3")))
# Safety archives must be writable by the finance API. The default therefore
# lives beside the ledger on the finance data volume rather than at the
# deploy-backup path, which the API container does not mount.
BACKUP_DIR = Path(os.getenv("FINANCE_BACKUP_DIR",
                            str(_DEFAULT_FINANCE_DB.parent / "backups")))
SOURCES = {
    "transactions": _DEFAULT_FINANCE_DB,
    "wallos": Path(os.getenv("FINANCE_WALLOS_DB", "/data/wallos/wallos.db")),
}
OAUTH_DB = Path(os.getenv("FINANCE_OAUTH_DB", "/data/finance/oauth.sqlite3"))

ARCHIVE_FORMAT = "open-margin-backend-backup"
ARCHIVE_VERSION = 1
MAX_ARCHIVE_BYTES = 512 * 1024 * 1024
MAX_ENTRY_BYTES = 256 * 1024 * 1024
CORE_COLUMNS = ("event_id", "timestamp_ms", "amount_cents", "currency",
                "direction", "source", "category", "merchant", "review_status")


def sources_for_backup(sources: dict[str, Path] | None = None,
                       oauth_db: Path | None = None) -> dict[str, Path]:
    """Return configured sources plus OAuth when that database exists."""
    result = dict(sources if sources is not None else SOURCES)
    oauth = oauth_db if oauth_db is not None else OAUTH_DB
    if "oauth" not in result and oauth.is_file():
        result["oauth"] = oauth
    return result


def snapshot_one(src: Path, dest: Path, *, mark_finance_restore: bool = False,
                 clear_calendar_feeds: bool = False) -> None:
    """Copy one live SQLite database to a standalone, verified file."""
    if not src.is_file():
        raise FileNotFoundError("Required finance database missing: " + str(src))
    tmp = dest.with_name(dest.name + ".partial")
    temp_files = [tmp, tmp.with_name(tmp.name + "-wal"), tmp.with_name(tmp.name + "-shm")]
    for part in temp_files:
        part.unlink(missing_ok=True)
    try:
        with closing(sqlite3.connect(src.resolve().as_uri() + "?mode=ro", uri=True,
                                     timeout=20)) as live:
            with closing(sqlite3.connect(tmp, timeout=20)) as snapshot:
                live.backup(snapshot, pages=100, sleep=0.05)
                mode = snapshot.execute("PRAGMA journal_mode=DELETE").fetchone()
                if not mode or mode[0].lower() != "delete":
                    raise RuntimeError("Unable to finalize a standalone SQLite snapshot")
                if mark_finance_restore:
                    mark_for_restore(snapshot)
                if clear_calendar_feeds:
                    clear_calendar_authorizations(snapshot)
                if mark_finance_restore or clear_calendar_feeds:
                    snapshot.commit()
        with closing(sqlite3.connect(tmp.resolve().as_uri() + "?mode=ro", uri=True)) as verify:
            result = verify.execute("PRAGMA integrity_check").fetchone()
            if not result or result[0] != "ok":
                raise RuntimeError(f"SQLite integrity check failed: {src.name}")
        os.chmod(tmp, 0o600)
        os.replace(tmp, dest)
    finally:
        for part in temp_files:
            part.unlink(missing_ok=True)


def mark_for_restore(db: sqlite3.Connection) -> None:
    if db.execute("SELECT 1 FROM sqlite_master WHERE name='ledger_settings'").fetchone():
        db.execute("""INSERT INTO ledger_settings(key,value)
            VALUES('restore_requires_new_sync_id','1')
            ON CONFLICT(key) DO UPDATE SET value='1'""")


def clear_calendar_authorizations(db: sqlite3.Connection) -> None:
    if db.execute("SELECT 1 FROM sqlite_master WHERE name='open_margin_calendar_feeds'").fetchone():
        db.execute("DELETE FROM open_margin_calendar_feeds")


def create_archive(destination: Path, sources: dict[str, Path], *,
                   created_at: datetime | None = None) -> dict:
    """Snapshot ``sources`` and write one zip archive atomically.

    ``transactions`` is required. ``wallos`` and ``oauth`` are included only
    when the configured file exists, matching ``sources_for_backup``.
    """
    sources = sources_for_backup(sources)
    sources = {name: path for name, path in sources.items()
               if name == "transactions" or path.is_file()}
    if "transactions" not in sources:
        raise ValueError("transactions database is required for a backup")
    if not sources["transactions"].is_file():
        raise FileNotFoundError("Required finance database missing: "
                                + str(sources["transactions"]))
    created = created_at or datetime.now(timezone.utc)
    destination.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    partial = destination.with_name(destination.name + ".partial")
    with tempfile.TemporaryDirectory(prefix=".snapshot-", dir=destination.parent) as stage_name:
        stage = Path(stage_name)
        with ExitStack() as locks:
            gate = sources["transactions"].with_suffix(".subscription-operations.sqlite3")
            if gate.is_file():
                guard = locks.enter_context(closing(sqlite3.connect(
                    gate.resolve().as_uri() + "?mode=rw", uri=True, timeout=30)))
                guard.execute("BEGIN IMMEDIATE")
            for name in ("transactions", "wallos"):
                if name not in sources:
                    continue
                guard = _lock_source(sources[name], name)
                if guard is not None:
                    locks.enter_context(closing(guard))
            for name, src in sources.items():
                snapshot_one(src, stage / f"{name}.sqlite3",
                             mark_finance_restore=name == "transactions",
                             clear_calendar_feeds=name == "wallos")

        manifest = {
            "format": ARCHIVE_FORMAT,
            "schema_version": ARCHIVE_VERSION,
            "created_at": created.isoformat(),
            "databases": [],
        }
        for name in sources:
            path = stage / f"{name}.sqlite3"
            entry = {
                "name": name,
                "file": path.name,
                "sha256": _sha256_file(path),
                "size_bytes": path.stat().st_size,
            }
            if name == "transactions":
                entry["ledger"] = ledger_digest(path)
            manifest["databases"].append(entry)
        (stage / "manifest.json").write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8")
        try:
            with zipfile.ZipFile(partial, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                for name in sources:
                    archive.write(stage / f"{name}.sqlite3", arcname=f"{name}.sqlite3")
                archive.write(stage / "manifest.json", arcname="manifest.json")
            os.chmod(partial, 0o600)
            os.replace(partial, destination)
        finally:
            partial.unlink(missing_ok=True)
    return {
        "manifest": manifest,
        "sha256": _sha256_file(destination),
        "size_bytes": destination.stat().st_size,
    }


def read_archive(data: bytes) -> tuple[dict, dict[str, bytes]]:
    """Read and verify a backup zip without touching live databases."""
    if len(data) > MAX_ARCHIVE_BYTES:
        raise ValueError("Backup archive is too large")
    entries: dict[str, bytes] = {}
    total = 0
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            for info in archive.infolist():
                if info.is_dir():
                    continue
                name = info.filename
                if name.startswith("/") or ".." in name.replace("\\", "/").split("/"):
                    raise ValueError("Backup archive contains an unsafe path")
                if info.file_size > MAX_ENTRY_BYTES:
                    raise ValueError("Backup archive entry is too large")
                total += info.file_size
                if total > MAX_ARCHIVE_BYTES:
                    raise ValueError("Backup archive expands beyond the allowed size")
                entries[name] = archive.read(info)
    except zipfile.BadZipFile as exc:
        raise ValueError("Backup archive is not a valid zip file") from exc
    if "manifest.json" not in entries:
        raise ValueError("Backup archive has no manifest.json")
    try:
        manifest = json.loads(entries["manifest.json"].decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise ValueError("Backup manifest is not valid JSON") from exc
    if manifest.get("format") != ARCHIVE_FORMAT:
        raise ValueError("Backup manifest format is not supported")
    databases = manifest.get("databases")
    if not isinstance(databases, list) or not databases:
        raise ValueError("Backup manifest lists no databases")
    known = {entry.get("file") for entry in databases if isinstance(entry, dict)}
    for entry in databases:
        if not isinstance(entry, dict):
            raise ValueError("Backup manifest database entry is invalid")
        name, file_name = entry.get("name"), entry.get("file")
        if not name or not file_name or file_name not in entries:
            raise ValueError("Backup archive is missing a declared database")
        expected = entry.get("sha256")
        if expected and _sha256_bytes(entries[file_name]) != expected:
            raise ValueError(f"Backup checksum mismatch: {name}")
    extra = set(entries) - known - {"manifest.json"}
    if extra:
        raise ValueError("Backup archive contains undeclared entries: "
                         + ", ".join(sorted(extra)))
    return manifest, entries


def ledger_digest(path: Path) -> dict:
    """Count and checksum ledger rows using the same canonical form before/after restore."""
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True,
                                 timeout=20)) as db:
        return ledger_digest_connection(db)


def ledger_digest_connection(db: sqlite3.Connection) -> dict:
    columns = [row[1] for row in db.execute("PRAGMA table_info(transactions)")]
    if not columns:
        raise ValueError("Database has no transactions table")
    selected = [column for column in CORE_COLUMNS if column in columns]
    select_sql = ",".join('"' + column.replace('"', '""') + '"' for column in selected)
    digest = hashlib.sha256()
    count = 0
    for row in db.execute(f"SELECT {select_sql} FROM transactions ORDER BY id"):
        digest.update(("|".join("" if value is None else str(value) for value in row)
                       + "\n").encode("utf-8"))
        count += 1
    return {"transactions": count, "sha256": digest.hexdigest()}


def restore_finance(live_path: Path, snapshot_bytes: bytes) -> dict:
    """Replace ledger table data from a verified snapshot in one transaction.

    The snapshot must contain the current ``transactions`` columns. Tables that
    exist in the live database but not in the snapshot are left untouched.
    The one exception is a pre-tag snapshot: tag links are kept only for rows
    that still exist afterwards, because a link to a removed row would make
    the foreign-key check reject an otherwise valid old backup.
    Returns pre/post digests and per-table row counts.
    """
    with tempfile.TemporaryDirectory(prefix="openmargin-restore-") as tmp_name:
        snapshot = Path(tmp_name) / "transactions.sqlite3"
        snapshot.write_bytes(snapshot_bytes)
        with closing(sqlite3.connect(snapshot.resolve().as_uri() + "?mode=ro", uri=True,
                                     timeout=20)) as check:
            integrity = check.execute("PRAGMA integrity_check").fetchone()
            if not integrity or integrity[0] != "ok":
                raise ValueError("Backup SQLite integrity check failed")
        with closing(sqlite3.connect(str(live_path), timeout=20, isolation_level=None)) as db:
            db.row_factory = sqlite3.Row
            db.execute("PRAGMA busy_timeout=10000")
            db.execute("PRAGMA foreign_keys=OFF")
            db.execute("ATTACH DATABASE ? AS backup", (str(snapshot),))
            try:
                db.execute("BEGIN IMMEDIATE")
                try:
                    before = ledger_digest_connection(db)
                    backup_tables = _tables(db, "backup")
                    live_tables = _tables(db, "main")
                    missing = [name for name in backup_tables if name not in live_tables]
                    if missing:
                        raise ValueError("Backup schema does not match this ledger: "
                                         + ", ".join(sorted(missing)))
                    backup_columns = {name: _columns(db, "backup", name)
                                      for name in backup_tables}
                    required = [column for column in CORE_COLUMNS
                                if column in backup_columns.get("transactions", [])]
                    if "transactions" not in backup_tables or \
                            set(required) != set(CORE_COLUMNS):
                        raise ValueError("Backup is missing the current transactions columns")
                    triggers = [(row["name"], row["sql"]) for row in db.execute(
                        "SELECT name,sql FROM main.sqlite_master WHERE type='trigger' AND sql IS NOT NULL")]
                    for name, _sql in triggers:
                        db.execute(f'DROP TRIGGER main."{_ident(name)}"')
                    for name in backup_tables:
                        db.execute(f'DELETE FROM main."{_ident(name)}"')
                    counts: dict[str, int] = {}
                    for name in backup_tables:
                        live_columns = _columns(db, "main", name)
                        shared = [column for column in backup_columns[name]
                                  if column in live_columns]
                        column_sql = ",".join(f'"{_ident(column)}"' for column in shared)
                        if shared:
                            db.execute(
                                'INSERT INTO main."%s"(%s) SELECT %s FROM backup."%s"'
                                % (_ident(name), column_sql, column_sql, _ident(name)))
                        counts[name] = db.execute(
                            f'SELECT COUNT(*) FROM main."{_ident(name)}"').fetchone()[0]
                    _restore_sequences(db, backup_tables)
                    pruned_tag_links = _prune_stale_tag_links(
                        db, backup_tables, live_tables)
                    for _name, sql in triggers:
                        db.execute(sql)
                    violations = db.execute("PRAGMA main.foreign_key_check").fetchall()
                    if violations:
                        raise ValueError("Restore would violate foreign keys; rolled back")
                    mark_for_restore(db)
                    after = ledger_digest_connection(db)
                    db.execute("COMMIT")
                except Exception:
                    db.execute("ROLLBACK")
                    raise
            finally:
                db.execute("DETACH DATABASE backup")
                db.execute("PRAGMA foreign_keys=ON")
    return {"before": before, "after": after, "tables": counts,
            "pruned_tag_links": pruned_tag_links}


def _prune_stale_tag_links(db: sqlite3.Connection, backup_tables: list[str],
                           live_tables: list[str]) -> int:
    """Drop tag links whose ledger row is gone after restoring a pre-tag backup.

    A snapshot written before tags existed carries no ``transaction_tags``
    table, so live links are otherwise left untouched (the documented rule for
    tables absent from a snapshot). Links to transactions the snapshot removed
    cannot survive: ``foreign_key_check`` would reject the whole restore.
    Links whose transaction still exists are preserved.
    """
    if "transaction_tags" not in live_tables or "transaction_tags" in backup_tables:
        return 0
    if "transactions" not in backup_tables:
        return 0
    return db.execute(
        """DELETE FROM main.transaction_tags
           WHERE tx_id NOT IN (SELECT id FROM main.transactions)"""
    ).rowcount


def _lock_source(path: Path, name: str) -> sqlite3.Connection | None:
    """Take a write lock so the snapshot sees one stable point.

    The finance API mounts the Wallos database read-only, so the lock can be
    refused there. SQLite's online backup API still produces a consistent
    snapshot (it restarts if the source changes), so a read-only Wallos source
    is allowed to continue without the extra guard.
    """
    try:
        guard = sqlite3.connect(path.resolve().as_uri() + "?mode=rw",
                                uri=True, timeout=20)
    except sqlite3.OperationalError as exc:
        if name == "wallos" and _is_read_only(exc):
            return None
        raise
    try:
        guard.execute("BEGIN IMMEDIATE")
        return guard
    except sqlite3.OperationalError as exc:
        guard.close()
        if name == "wallos" and _is_read_only(exc):
            return None
        raise


def _is_read_only(exc: sqlite3.OperationalError) -> bool:
    message = str(exc).lower()
    return "readonly" in message or "read-only" in message


def _tables(db: sqlite3.Connection, schema: str) -> list[str]:
    rows = db.execute(
        f"SELECT name FROM {schema}.sqlite_master WHERE type='table' "
        "AND name NOT LIKE 'sqlite_%' ORDER BY name").fetchall()
    return [row[0] for row in rows]


def _columns(db: sqlite3.Connection, schema: str, table: str) -> list[str]:
    return [row[1] for row in db.execute(
        f'PRAGMA {schema}.table_info("{_ident(table)}")')]


def _restore_sequences(db: sqlite3.Connection, tables: list[str]) -> None:
    has_main = db.execute(
        "SELECT 1 FROM main.sqlite_master WHERE name='sqlite_sequence'").fetchone()
    has_backup = db.execute(
        "SELECT 1 FROM backup.sqlite_master WHERE name='sqlite_sequence'").fetchone()
    if not has_main or not has_backup:
        return
    placeholders = ",".join("?" for _ in tables)
    db.execute(f"DELETE FROM main.sqlite_sequence WHERE name IN ({placeholders})", tables)
    db.execute(f"""INSERT INTO main.sqlite_sequence(name,seq)
        SELECT name,seq FROM backup.sqlite_sequence WHERE name IN ({placeholders})""",
        tables)


def _ident(value: str) -> str:
    return str(value).replace('"', '""')


def _sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()
