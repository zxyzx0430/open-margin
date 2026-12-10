"""Import, export, and backup tools for the Finance MCP server."""
import sqlite3

from mcp_contract import ToolResult, fail
from mcp_runtime import READ_ONLY, MUTATES_LEDGER, _tool, _error_detail
from webdav_client import (WebDavBackupNotFound, WebDavConfigurationError,
                           WebDavError, WebDavInvalidName, WebDavPublishUnknown)


# --- Import / export / backup / WebDAV -------------------------------------

_MAX_IMPORT_BYTES = 3_000_000
_MAX_ARCHIVE_BYTES = 64 * 1024 * 1024


def _decode_base64(value: str, max_bytes: int) -> bytes:
    import base64, binascii
    if not isinstance(value, str) or not value.strip():
        raise ValueError("content_base64 is required")
    compact = "".join(value.split())
    if len(compact) > (max_bytes * 4) // 3 + 8:
        raise ValueError("content_base64 is larger than the allowed size")
    try:
        data = base64.b64decode(compact, validate=True)
    except (binascii.Error, ValueError):
        raise ValueError("content_base64 is not valid base64") from None
    if len(data) > max_bytes:
        raise ValueError("decoded content is larger than the allowed size")
    return data


def _backup_sources() -> dict:
    import app as core
    import config as deployment
    import oauth_support
    return {"transactions": core.DB, "wallos": deployment.WALLOS_DB,
            "oauth": oauth_support.OAUTH_DB}


def _create_backup_archive(path) -> dict:
    import backup_snapshot
    return backup_snapshot.create_archive(path, _backup_sources())


def _file_failure(exc: Exception, *, details: dict | None = None) -> dict:
    if isinstance(exc, WebDavConfigurationError):
        code = "NOT_CONFIGURED"
    elif isinstance(exc, WebDavBackupNotFound):
        code = "NOT_FOUND"
    elif isinstance(exc, (WebDavInvalidName, ValueError)):
        code = "INVALID_ARGUMENT"
    elif isinstance(exc, WebDavError):
        code = "UPSTREAM_UNAVAILABLE"
    else:
        code = "INTERNAL_ERROR"
    return fail(code, _error_detail(exc), details=details)


@_tool(READ_ONLY)
def preview_import(content_base64:str, filename:str="import.csv") -> ToolResult:
    """Classify a normalized ledger CSV/XLSX without writing the database.

    The file uses the same required columns as POST /api/v1/import/standard-csv:
    timestamp_ms, amount_cents, currency, direction, source, merchant, plus
    optional category and external_id. Each row is returned as valid,
    duplicate or error with a reason. valid rows would be inserted by
    execute_import; duplicate rows already exist (or were deleted and are
    protected by a tombstone); error rows are invalid and are never written.
    XLSX is read without an external dependency. The preview never writes.
    """
    import app as core
    import transaction_import
    try:
        data = _decode_base64(content_base64, _MAX_IMPORT_BYTES)
        with core.db_connection() as db:
            return transaction_import.preview(db, data, filename)
    except (ValueError, OSError) as exc:
        return _file_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "The same file is deduplicated by event ID, including deleted records. A new call "
    "classifies the current ledger and cannot recover the first undo receipt."
))
def execute_import(content_base64:str, filename:str="import.csv") -> ToolResult:
    """Write the valid rows of a normalized ledger CSV/XLSX in one transaction.

    Row classification is exactly the preview_import classification: when the
    ledger has not changed between the two calls, the valid/duplicate/error
    groups match. Every inserted row is linked to the returned operation_id so
    a later undo can restore the pre-import state. Retrying the same file is
    safe for the ledger: identical event ids are ignored as duplicates.
    """
    import app as core
    import transaction_import
    from mcp_access import token_identity
    try:
        data = _decode_base64(content_base64, _MAX_IMPORT_BYTES)
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            return transaction_import.execute(db, data, filename,
                                              principal=token_identity.get())
    except (ValueError, OSError) as exc:
        return _file_failure(exc)


@_tool(READ_ONLY)
def export_transactions_csv(include_optional_columns: bool = True) -> ToolResult:
    """Export the whole ledger as the App-compatible bill CSV.

    The first eight columns are the frozen v1 contract: 时间, 类型, 金额（元）,
    分类, 商户, 账户, 来源, 备注. With ``include_optional_columns`` (default
    on, matching the App default) four columns are appended: 标签, 父分类,
    审核状态, 币种, and ``csv_contract_version`` is 2. Pass false to get the
    exact v1 bytes. The backend does not receive account or note fields from
    the sync protocol, so those two columns are empty. Rows are newest first.

    Review status is not a parameter and never filters rows: every status
    (unverified, confirmed, excluded, transfer, refund, possible_duplicate and
    duplicate) is returned. This is also the default of
    GET /api/v1/export/standard-csv when its optional review_status parameter
    is omitted; that parameter remains only for existing callers. The response
    includes row_count and the SHA-256 of the exact CSV bytes.
    """
    import app as core
    import app_csv_export
    try:
        with core.db_connection() as db:
            return app_csv_export.export_csv(
                db, include_optional_columns=include_optional_columns)
    except ValueError as exc:
        return _file_failure(exc)


@_tool(READ_ONLY)
def export_backup() -> ToolResult:
    """Export a verified SQLite backup archive as base64.

    The archive is the deploy backup layout: transactions.sqlite3, optional
    wallos.sqlite3 / oauth.sqlite3, and manifest.json. Snapshots use SQLite's
    online backup API and are integrity-checked before being packed. The
    response contains the archive SHA-256, size, manifest and the per-database
    ledger digest. No live database content is modified.
    """
    import base64, tempfile
    try:
        with tempfile.TemporaryDirectory(prefix="openmargin-export-") as tmp:
            from pathlib import Path
            path = Path(tmp) / "backup.zip"
            info = _create_backup_archive(path)
            data = path.read_bytes()
        if len(data) > _MAX_ARCHIVE_BYTES:
            raise ValueError("Backup archive is larger than the MCP transfer limit")
        return {**info, "size_bytes": len(data),
                "archive_base64": base64.b64encode(data).decode("ascii")}
    except (ValueError, OSError, RuntimeError) as exc:
        return _file_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "Verify the current ledger and what changed after the restore attempt. Reapplying an "
    "archive can overwrite subsequent ledger changes."
))
def restore_backup(archive_base64:str, confirm:bool=False,
                   archive_sha256:str|None=None) -> ToolResult:
    """Restore the finance ledger from a backup archive. Requires confirm=true.

    Without confirm=true this returns an error and changes nothing. The
    archive is fully verified (zip bounds, manifest, per-database SHA-256,
    SQLite integrity_check, required columns) before any write. Restore then
    replaces table data inside one BEGIN IMMEDIATE transaction; any failure
    rolls back to the exact prior state. A pre-restore safety archive is
    written first. Only the finance ledger is restored; Wallos and OAuth
    databases in the archive are not applied. Restart the backend afterwards
    so the sync identity is rotated.
    """
    import hashlib, time
    import app as core
    import backup_snapshot
    import import_operations
    if confirm is not True:
        return fail("CONFIRMATION_REQUIRED", "confirm=true is required for backup restore",
                    details={"restored": False})
    try:
        data = _decode_base64(archive_base64, _MAX_ARCHIVE_BYTES)
        if archive_sha256 and hashlib.sha256(data).hexdigest() != archive_sha256:
            raise ValueError("archive_sha256 does not match the supplied archive")
        manifest, entries = backup_snapshot.read_archive(data)
        entry = next((item for item in manifest["databases"]
                      if item.get("name") == "transactions"), None)
        if entry is None:
            raise ValueError("Backup archive does not contain the finance ledger")
        snapshot_bytes = entries[entry["file"]]
        backup_snapshot.BACKUP_DIR.mkdir(parents=True, exist_ok=True, mode=0o700)
        safety = backup_snapshot.BACKUP_DIR / (
            "pre-restore-" + time.strftime("%Y%m%d-%H%M%S") + "-"
            + import_operations.new_operation_id("safety") + ".zip")
        _create_backup_archive(safety)
        result = backup_snapshot.restore_finance(core.DB, snapshot_bytes)
        operation_id = import_operations.new_operation_id("rst")
        record_error = None
        try:
            with core.db_connection() as db:
                db.execute("BEGIN IMMEDIATE")
                import_operations.create(
                    db, operation_id=operation_id, kind="backup_restore",
                    created_at_ms=int(time.time() * 1000),
                    source_name=entry.get("file", "transactions.sqlite3"),
                    total_rows=result["before"]["transactions"],
                    written_rows=result["after"]["transactions"],
                    details={"backup_created_at": manifest.get("created_at"),
                             "before_sha256": result["before"]["sha256"],
                             "after_sha256": result["after"]["sha256"]})
        except Exception as exc:  # restore already committed; never report it as failed
            operation_id = None
            record_error = _error_detail(exc)
        response = {"restored": True, "operation_id": operation_id,
                    "backup_created_at": manifest.get("created_at"),
                    "backup_ledger": entry.get("ledger"),
                    "before": result["before"], "after": result["after"],
                    "tables": result["tables"],
                    "pruned_tag_links": result.get("pruned_tag_links", 0),
                    "safety_archive": str(safety),
                    "warning": "Restart the backend to rotate the sync identity; "
                               "clients must resync after a restore."}
        if record_error:
            response["operation_record_error"] = record_error
        return response
    except (ValueError, OSError, RuntimeError, sqlite3.Error) as exc:
        return _file_failure(exc, details={"restored": False})


@_tool(READ_ONLY)
def webdav_list_backups() -> ToolResult:
    """List backup archives on the configured WebDAV server.

    Credentials come only from FINANCE_WEBDAV_URL / FINANCE_WEBDAV_USERNAME /
    FINANCE_WEBDAV_PASSWORD and are never returned. Only files named
    open-margin-backup-YYYYMMDD-HHMMSS.zip are listed, newest first.
    """
    from webdav_client import config_from_env, list_backups
    try:
        items = list_backups(config_from_env())
        return {"items": items, "count": len(items)}
    except WebDavError as exc:
        return _file_failure(exc)


@_tool(MUTATES_LEDGER, retry=(
    "After an unknown outcome, check WebDAV for the expected archive before retrying. A new "
    "upload can create another backup and run retention again."
))
def webdav_upload_backup() -> ToolResult:
    """Create a verified backup archive and upload it to WebDAV.

    The upload uses a temporary PUT followed by MOVE when the server supports
    it, then keeps at most 10 remote backup files. Credentials are read from
    the environment only and are never included in the response.
    """
    import tempfile
    from pathlib import Path
    from webdav_client import backup_name, config_from_env, prune_backups, upload_backup
    try:
        config = config_from_env()
        with tempfile.TemporaryDirectory(prefix="openmargin-upload-") as tmp:
            path = Path(tmp) / "backup.zip"
            info = _create_backup_archive(path)
            data = path.read_bytes()
        name = backup_name()
        upload_backup(config, name, data)
        try:
            pruned = prune_backups(config, keep=10)
        except WebDavError as exc:
            return {"uploaded": True, "name": name, "size_bytes": len(data),
                    "sha256": info["sha256"], "manifest": info["manifest"],
                    "pruned": 0, "prune_error": _error_detail(exc)}
        return {"uploaded": True, "name": name, "size_bytes": len(data),
                "sha256": info["sha256"], "manifest": info["manifest"],
                "pruned": pruned}
    except WebDavPublishUnknown as exc:
        return _file_failure(exc, details={"uploaded": None, "outcome_unknown": True, "name": name,
                                           "warning": "Check WebDAV for this archive before retrying"})
    except (ValueError, OSError, RuntimeError, sqlite3.Error) as exc:
        return _file_failure(exc, details={"uploaded": False})


@_tool(READ_ONLY)
def webdav_download_backup(name:str) -> ToolResult:
    """Download one backup archive from WebDAV by its exact file name.

    Returns the archive as base64 together with its SHA-256, size and verified
    manifest. Credentials are read from the environment only and never
    returned. Files larger than 64 MiB are rejected for MCP transport.
    """
    import base64, hashlib
    import backup_snapshot
    from webdav_client import config_from_env, download_backup
    try:
        data = download_backup(config_from_env(), name)
        if len(data) > _MAX_ARCHIVE_BYTES:
            raise ValueError("Backup archive is larger than the MCP transfer limit")
        manifest, _entries = backup_snapshot.read_archive(data)
        return {"name": name, "size_bytes": len(data),
                "sha256": hashlib.sha256(data).hexdigest(),
                "manifest": manifest,
                "archive_base64": base64.b64encode(data).decode("ascii")}
    except (WebDavError, ValueError, OSError) as exc:
        return _file_failure(exc)
