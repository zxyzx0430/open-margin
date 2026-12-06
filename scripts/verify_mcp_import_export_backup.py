"""Evidence for AC-20261206-8/9/10/11 through the real ASGI + OAuth + MCP path.

The script runs against temporary synthetic SQLite databases and a local
WebDAV test server. It never touches production data. Outputs are written to
the directory passed with ``--output``.

Usage (from the repository root):

    python scripts/verify_mcp_import_export_backup.py \
      --output docs/evidence/2026-12-06-chain4-import-export-backup \
      --app-classes .tmp-appexport \
      --kotlin-stdlib <path-to-kotlin-stdlib-2.0.21.jar>

The App export reference is produced by compiling the real Android
``BillExport.kt`` with the evidence harness in ``scripts/app_export_reference``;
see the evidence README for the compile command.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import logging
import os
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch
from urllib.parse import urlsplit

REPO_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO_ROOT / "backend"))

# Must be set before importing backup_snapshot (its module constant is read
# at import time). The evidence run always overrides it to a temporary path.
os.environ.setdefault("FINANCE_BACKUP_DIR", str(REPO_ROOT / ".tmp-evidence-backups"))

from fastapi.testclient import TestClient  # noqa: E402

import app as core  # noqa: E402
import app_csv_export  # noqa: E402
import backup_snapshot  # noqa: E402
import mcp_service  # noqa: E402
import oauth_support as oauth  # noqa: E402
import wallos_ledger  # noqa: E402

WEBDAV_USER = "evidence-webdav-user"
WEBDAV_PASSWORD = "CANARY-webdav-evidence-7d2f4c91"
TS = 1791756000000


def _json(path: Path, value) -> None:
    path.write_bytes((json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))


def _text(path: Path, value: str) -> None:
    path.write_bytes(value.encode("utf-8"))


def _sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _count() -> int:
    with core.db_connection() as db:
        return db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0]


def _mcp(client: TestClient, token: str, tool: str, arguments: dict) -> tuple[int, dict, dict]:
    response = client.post("/mcp/", headers={
        "Authorization": "Bearer " + token,
        "Accept": "application/json, text/event-stream",
        "Content-Type": "application/json",
        "MCP-Protocol-Version": "2025-06-18",
    }, json={"jsonrpc": "2.0", "id": 1, "method": "tools/call",
             "params": {"name": tool, "arguments": arguments}})
    body = response.json()
    result = body.get("result") or {}
    text = (result.get("content") or [{}])[0].get("text")
    data = json.loads(text) if text else {}
    return response.status_code, body, data


def _event_id(timestamp: int, amount: int, currency: str, direction: str,
              source: str, merchant: str) -> str:
    identity = "|".join([str(timestamp), str(amount), currency, direction, source, merchant])
    return "csv:" + hashlib.sha256(identity.encode()).hexdigest()


def seed_ledger() -> None:
    rows = [
        (TS + 0, 1234, "CNY", "EXPENSE", "MANUAL", "FOOD", "Existing Cafe", "confirmed"),
        (TS + 1000, 5600, "CNY", "EXPENSE", "WECHAT", "SHOPPING", "Corner Market", "confirmed"),
        (TS + 2000, 500000, "CNY", "INCOME", "BANK_SMS", "SALARY", "Employer", "confirmed"),
        (TS + 3000, 990, "CNY", "EXPENSE", "ALIPAY", "TRANSPORT", "Metro, \"Card\"", "confirmed"),
        (TS + 4000, 2000, "CNY", "EXPENSE", "MANUAL", "OTHER", "Excluded Row", "excluded"),
    ]
    with core.db_connection() as db:
        for stamp, amount, currency, direction, source, category, merchant, status in rows:
            event_id = _event_id(stamp, amount, currency, direction, source, merchant)
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                (event_id, stamp, amount, currency, direction, source,
                 category, merchant, status))


def build_bill() -> bytes:
    duplicate = _event_id(TS, 1234, "CNY", "EXPENSE", "MANUAL", "Existing Cafe")
    rows = [
        f"{TS + 10000},1580,CNY,EXPENSE,Corner Bakery,WECHAT,FOOD",
        f"{TS},1234,CNY,EXPENSE,Existing Cafe,MANUAL,FOOD",
        f"{TS + 11000},12.34,CNY,EXPENSE,Broken Amount,WECHAT,FOOD",
        f"{TS + 12000},8800,CNY,EXPENSE,Metro Card,ALIPAY,TRANSPORT",
        f"{TS + 13000},4500,CNY,EXPENSE,Unknown Source,UNKNOWN,OTHER",
        f"{TS + 14000},4500,CNY,INCOME,Refund,BANK_SMS,OTHER,bank-20261012-1",
    ]
    header = "timestamp_ms,amount_cents,currency,direction,merchant,source,category,external_id\n"
    return (header + "\n".join(rows) + "\n").encode("utf-8")


def _tsv_for_app_export() -> str:
    with core.db_connection() as db:
        rows = db.execute("""SELECT timestamp_ms,amount_cents,direction,category,merchant,source
            FROM transactions ORDER BY timestamp_ms DESC, id DESC""").fetchall()
    lines = ["\t".join([str(row[0]), row[2], str(row[1]), row[3], row[4], row[5]])
             for row in rows]
    return "\n".join(lines) + "\n"


def run_app_export(tsv_path: Path, output_path: Path, app_classes: Path,
                   kotlin_stdlib: Path) -> dict:
    command = ["java", "-cp", f"{app_classes};{kotlin_stdlib}",
               "com.qingheng.app.billexport.AppExportMainKt",
               str(tsv_path), str(output_path)]
    completed = subprocess.run(command, capture_output=True, text=True)
    return {"command": " ".join(command), "returncode": completed.returncode,
            "stdout": completed.stdout, "stderr": completed.stderr}


class _WebDavHandler(BaseHTTPRequestHandler):
    files: dict[str, bytes] = {}
    base = "/backups/"
    requests: list[str] = []

    def log_message(self, _format, *_args):
        return

    def _authorized(self) -> bool:
        expected = "Basic " + base64.b64encode(
            f"{WEBDAV_USER}:{WEBDAV_PASSWORD}".encode()).decode()
        if self.headers.get("Authorization") != expected:
            self.send_response(401)
            self.send_header("WWW-Authenticate", 'Basic realm="evidence"')
            self.send_header("Content-Length", "0")
            self.end_headers()
            return False
        return True

    def _path(self) -> str:
        return urlsplit(self.path).path

    def _finish(self, status: int, body: bytes = b"", content_type: str = "text/plain") -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if body:
            self.wfile.write(body)

    def do_MKCOL(self):
        if not self._authorized():
            return
        self.requests.append("MKCOL " + self._path())
        self._finish(405 if self._path() == self.base else 201)

    def do_PUT(self):
        if not self._authorized():
            return
        length = int(self.headers.get("Content-Length", "0"))
        self.files[self._path()] = self.rfile.read(length)
        self.requests.append("PUT " + self._path())
        self._finish(201)

    def do_MOVE(self):
        if not self._authorized():
            return
        destination = urlsplit(self.headers.get("Destination", "")).path
        if self._path() not in self.files:
            self._finish(404)
            return
        self.files[destination] = self.files.pop(self._path())
        self.requests.append("MOVE " + self._path() + " -> " + destination)
        self._finish(201)

    def do_DELETE(self):
        if not self._authorized():
            return
        self.files.pop(self._path(), None)
        self.requests.append("DELETE " + self._path())
        self._finish(204)

    def do_GET(self):
        if not self._authorized():
            return
        body = self.files.get(self._path())
        self.requests.append("GET " + self._path())
        self._finish(404 if body is None else 200, body or b"", "application/zip")

    def do_PROPFIND(self):
        if not self._authorized():
            return
        self.requests.append("PROPFIND " + self._path())
        entries = [f"""<D:response><D:href>{self.base}</D:href>
            <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype>
            </D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"""]
        for path, body in sorted(self.files.items()):
            entries.append(f"""<D:response><D:href>{path}</D:href>
                <D:propstat><D:prop><D:resourcetype/>
                <D:getcontentlength>{len(body)}</D:getcontentlength>
                <D:getlastmodified>Mon, 07 Dec 2026 00:00:00 GMT</D:getlastmodified>
                </D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>""")
        body = ('<?xml version="1.0" encoding="utf-8"?>'
                '<D:multistatus xmlns:D="DAV:">' + "".join(entries)
                + "</D:multistatus>").encode()
        self._finish(207, body, "application/xml; charset=utf-8")


class _Capture(logging.Handler):
    def __init__(self):
        super().__init__()
        self.lines: list[str] = []

    def emit(self, record):
        self.lines.append(record.getMessage())


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    parser.add_argument("--app-classes", default=str(REPO_ROOT / ".tmp-appexport"))
    parser.add_argument("--kotlin-stdlib", default=os.getenv("KOTLIN_STDLIB", ""))
    args = parser.parse_args()
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=True)
    checks: dict[str, bool] = {}

    with tempfile.TemporaryDirectory(prefix="openmargin-chain4-") as tmp_name:
        tmp = Path(tmp_name)
        core.DB = tmp / "transactions.sqlite3"
        oauth.OAUTH_DB = tmp / "oauth.sqlite3"
        backup_snapshot.BACKUP_DIR = tmp / "backups"
        core.ADMIN_TOKEN = "chain4-evidence-admin-token"
        core.DEVICE_TOKEN = "chain4-evidence-device-token"
        os.environ["FINANCE_WEBDAV_URL"] = ""
        _WebDavHandler.files = {}
        _WebDavHandler.requests = []
        server = ThreadingHTTPServer(("127.0.0.1", 0), _WebDavHandler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        os.environ["FINANCE_WEBDAV_URL"] = \
            f"http://127.0.0.1:{server.server_port}/backups/"
        os.environ["FINANCE_WEBDAV_USERNAME"] = WEBDAV_USER
        os.environ["FINANCE_WEBDAV_PASSWORD"] = WEBDAV_PASSWORD
        os.environ["NO_PROXY"] = "127.0.0.1,localhost"
        os.environ["no_proxy"] = "127.0.0.1,localhost"

        capture = _Capture()
        logging.getLogger().addHandler(capture)
        try:
            with patch.object(oauth, "owner_credential_version",
                              return_value="evidence-owner-version"):
                with oauth.store() as db:
                    tokens = {
                        "read": oauth.new_tokens(db, "evidence-r", "finance:read",
                                                 oauth.RESOURCE, "evidence-owner-version")["access_token"],
                        "write": oauth.new_tokens(db, "evidence-w", "finance:write",
                                                  oauth.RESOURCE, "evidence-owner-version")["access_token"],
                    }
                with TestClient(core.app, base_url="http://127.0.0.1:8767") as client:
                    seed_ledger()

                    # --- AC-8: preview / execute -------------------------------
                    bill = build_bill()
                    (output / "import-bill.csv").write_bytes(bill)
                    encoded = base64.b64encode(bill).decode("ascii")
                    before_import = _count()
                    status, body, preview = _mcp(
                        client, tokens["read"], "preview_import",
                        {"content_base64": encoded, "filename": "synthetic-bill.csv"})
                    after_preview = _count()
                    _json(output / "import-preview.json", {
                        "request": {"tool": "preview_import",
                                    "arguments": {"filename": "synthetic-bill.csv",
                                                  "content_base64": "<base64 of import-bill.csv>"}},
                        "response": {"status": status, "body": body},
                        "record_count_before": before_import,
                        "record_count_after_preview": after_preview,
                        "checks": {
                            "http_200": status == 200,
                            "preview_did_not_write": before_import == after_preview,
                            "three_states": (preview.get("valid"), preview.get("duplicates"),
                                             preview.get("invalid_rows")) == (3, 1, 2),
                        },
                    })
                    checks["ac8_preview_no_write"] = before_import == after_preview
                    checks["ac8_three_states"] = (
                        preview.get("valid"), preview.get("duplicates"),
                        preview.get("invalid_rows")) == (3, 1, 2)

                    status, body, executed = _mcp(
                        client, tokens["write"], "execute_import",
                        {"content_base64": encoded, "filename": "synthetic-bill.csv"})
                    after_execute = _count()
                    preview_groups = [(row["row"], row["status"]) for row in preview.get("rows", [])]
                    execute_groups = [(row["row"], row["status"]) for row in executed.get("rows", [])]
                    operation = None
                    links: list[dict] = []
                    if executed.get("operation_id"):
                        with core.db_connection() as db:
                            operation = dict(db.execute(
                                """SELECT operation_id,kind,source_name,total_rows,written_rows,
                                   duplicate_rows,error_rows FROM import_operations
                                   WHERE operation_id=?""",
                                (executed["operation_id"],)).fetchone())
                            links = [dict(row) for row in db.execute(
                                """SELECT record_kind,record_id FROM import_operation_records
                                   WHERE operation_id=? ORDER BY record_id""",
                                (executed["operation_id"],))]
                    _json(output / "import-execute.json", {
                        "request": {"tool": "execute_import",
                                    "arguments": {"filename": "synthetic-bill.csv",
                                                  "content_base64": "<base64 of import-bill.csv>"}},
                        "response": {"status": status, "body": body},
                        "record_count_before": before_import,
                        "record_count_after": after_execute,
                        "operation": operation,
                        "operation_records": links,
                        "checks": {
                            "http_200": status == 200,
                            "operation_id_present": bool(executed.get("operation_id")),
                            "groups_match_preview": preview_groups == execute_groups,
                            "inserted_three_rows": after_execute == before_import + 3,
                            "written_rows_linked": len(links) == executed.get("valid") == 3,
                        },
                    })
                    checks["ac8_execute"] = (
                        status == 200 and bool(executed.get("operation_id"))
                        and preview_groups == execute_groups
                        and after_execute == before_import + 3
                        and len(links) == 3)

                    # --- AC-9: App-compatible CSV export -----------------------
                    status, body, exported = _mcp(client, tokens["read"],
                                                  "export_transactions_csv", {})
                    mcp_csv = output / "mcp-export.csv"
                    _text(mcp_csv, exported["csv"])
                    tsv = output / "app-export-input.tsv"
                    _text(tsv, _tsv_for_app_export())
                    app_csv = output / "app-export.csv"
                    app_run = {"skipped": "no --kotlin-stdlib/app-classes"}
                    if args.kotlin_stdlib and Path(args.app_classes).is_dir():
                        app_run = run_app_export(tsv, app_csv, Path(args.app_classes),
                                                 Path(args.kotlin_stdlib))
                    byte_identical = app_csv.is_file() and mcp_csv.read_bytes() == app_csv.read_bytes()
                    app_row_count = (app_csv.read_bytes().count(b"\r\n") - 1) if app_csv.is_file() else None
                    _json(output / "export-compare.json", {
                        "generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
                        "note": ("The App reference is produced by the real Android "
                                 "BillExport.kt through scripts/app_export_reference. "
                                 "Account and note are empty because the sync protocol "
                                 "never uploads those device-local fields."),
                        "mcp_export": {"path": "mcp-export.csv", "sha256": _sha256(mcp_csv),
                                       "row_count": exported.get("row_count"),
                                       "columns": exported.get("columns"),
                                       "timezone": exported.get("timezone")},
                        "app_export": {"path": "app-export.csv",
                                       "sha256": _sha256(app_csv) if app_csv.is_file() else None,
                                       "row_count": app_row_count,
                                       "command": app_run},
                        "checks": {"http_200": status == 200,
                                   "byte_identical": byte_identical,
                                   "row_count_matches": exported.get("row_count") == app_row_count},
                    })
                    checks["ac9_export_matches_app"] = status == 200 and byte_identical

                    # --- AC-10: backup export / restore ------------------------
                    before_backup = backup_snapshot.ledger_digest(core.DB)
                    rejected_status, rejected_body, rejected = _mcp(
                        client, tokens["write"], "restore_backup",
                        {"archive_base64": "not-a-real-archive", "confirm": False})
                    after_rejected = backup_snapshot.ledger_digest(core.DB)

                    status, body, backup = _mcp(client, tokens["read"], "export_backup", {})
                    archive = output / "backup.zip"
                    archive.write_bytes(base64.b64decode(backup["archive_base64"]))
                    backup_summary = {key: value for key, value in backup.items()
                                      if key != "archive_base64"}
                    _json(output / "backup-export.json", {
                        "request": {"tool": "export_backup", "arguments": {}},
                        "response": {"status": status, "body": backup_summary},
                        "archive": {"path": "backup.zip", "sha256": _sha256(archive),
                                    "size_bytes": archive.stat().st_size},
                    })
                    manifest, entries = backup_snapshot.read_archive(archive.read_bytes())
                    expected_ledger = manifest["databases"][0]["ledger"]
                    audit_tools = ("'preview_import','execute_import','export_transactions_csv',"
                                   "'export_backup','restore_backup','webdav_upload_backup',"
                                   "'webdav_list_backups','webdav_download_backup'")
                    with core.db_connection() as db:
                        audit_before_restore = [dict(row) for row in db.execute(
                            f"""SELECT tool,scope,success,duration_ms,token_id
                                FROM mcp_audit WHERE tool IN ({audit_tools}) ORDER BY id""")]

                    with core.db_connection() as db:
                        db.execute("DELETE FROM transactions WHERE merchant='Corner Market'")
                        db.execute("""INSERT INTO transactions
                            (event_id,timestamp_ms,amount_cents,currency,direction,source,
                             category,merchant,review_status)
                            VALUES('seed:changed',?,'1','CNY','EXPENSE','MANUAL','OTHER',
                                   'Changed After Backup','confirmed')""", (TS + 99000,))
                    changed = backup_snapshot.ledger_digest(core.DB)
                    status, body, restored = _mcp(
                        client, tokens["write"], "restore_backup",
                        {"archive_base64": backup["archive_base64"], "confirm": True,
                         "archive_sha256": backup["sha256"]})
                    after_restore = backup_snapshot.ledger_digest(core.DB)
                    with core.db_connection() as db:
                        marker = db.execute("""SELECT value FROM ledger_settings
                            WHERE key='restore_requires_new_sync_id'""").fetchone()
                    restore_summary = {key: value for key, value in restored.items()
                                       if key != "archive_base64"}
                    _json(output / "backup-restore.json", {
                        "no_confirm": {
                            "request": {"tool": "restore_backup",
                                        "arguments": {"archive_base64": "not-a-real-archive",
                                                      "confirm": False}},
                            "response": {"status": rejected_status, "body": rejected_body},
                            "record_count_before": before_backup["transactions"],
                            "record_count_after": after_rejected["transactions"],
                            "ledger_sha256_before": before_backup["sha256"],
                            "ledger_sha256_after": after_rejected["sha256"],
                            "database_unchanged": before_backup == after_rejected,
                        },
                        "export": {"manifest": manifest,
                                   "archive_sha256": backup["sha256"]},
                        "changed_before_restore": changed,
                        "confirmed_restore": {
                            "request": {"tool": "restore_backup",
                                        "arguments": {"confirm": True,
                                                      "archive_sha256": backup["sha256"],
                                                      "archive_base64": "<base64 of backup.zip>"}},
                            "response": {"status": status, "body": restore_summary},
                        },
                        "after_restore": after_restore,
                        "restore_requires_new_sync_id": marker[0] if marker else None,
                        "checks": {
                            "no_confirm_rejected": rejected_status == 200
                                and rejected.get("restored") is False,
                            "no_confirm_left_db_unchanged": before_backup == after_rejected,
                            "confirmed_restore_ok": status == 200 and restored.get("restored") is True,
                            "after_matches_backup": after_restore == expected_ledger,
                            "sync_identity_marked": marker is not None and marker[0] == "1",
                        },
                    })
                    checks["ac10_confirm_gate"] = (
                        rejected_status == 200 and rejected.get("restored") is False
                        and before_backup == after_rejected)
                    checks["ac10_restore"] = (
                        status == 200 and restored.get("restored") is True
                        and after_restore == expected_ledger)

                    # --- AC-11: WebDAV ---------------------------------------
                    upload_status, upload_body, uploaded = _mcp(
                        client, tokens["write"], "webdav_upload_backup", {})
                    list_status, list_body, listed = _mcp(
                        client, tokens["read"], "webdav_list_backups", {})
                    name = uploaded.get("name", "")
                    download_status, download_body, downloaded = _mcp(
                        client, tokens["read"], "webdav_download_backup", {"name": name})
                    downloaded_path = output / "webdav-download.zip"
                    if downloaded.get("archive_base64"):
                        downloaded_path.write_bytes(base64.b64decode(downloaded["archive_base64"]))
                    download_summary = {key: value for key, value in downloaded.items()
                                        if key != "archive_base64"}
                    _json(output / "webdav-upload.json", {
                        "request": {"tool": "webdav_upload_backup", "arguments": {}},
                        "response": {"status": upload_status, "body": upload_body},
                    })
                    _json(output / "webdav-list.json", {
                        "request": {"tool": "webdav_list_backups", "arguments": {}},
                        "response": {"status": list_status, "body": list_body},
                    })
                    _json(output / "webdav-download.json", {
                        "request": {"tool": "webdav_download_backup",
                                    "arguments": {"name": name}},
                        "response": {"status": download_status, "body": download_summary},
                        "archive": {"path": "webdav-download.zip",
                                    "sha256": _sha256(downloaded_path)
                                              if downloaded_path.is_file() else None,
                                    "size_bytes": downloaded_path.stat().st_size
                                              if downloaded_path.is_file() else None},
                    })
                    _text(output / "webdav-server-requests.log",
                          "\n".join(_WebDavHandler.requests) + "\n")
                    checks["ac11_upload"] = upload_status == 200 and uploaded.get("uploaded") is True
                    checks["ac11_list"] = (list_status == 200 and listed.get("count") == 1
                                           and listed["items"][0]["name"] == name)
                    checks["ac11_download"] = (download_status == 200
                                               and downloaded.get("sha256") == uploaded.get("sha256"))

                    # --- AC-17: automatic audit of the new tools --------------
                    with core.db_connection() as db:
                        audit_after_restore = [dict(row) for row in db.execute(
                            f"""SELECT tool,scope,success,duration_ms,token_id
                                FROM mcp_audit WHERE tool IN ({audit_tools}) ORDER BY id""")]
                    audited_tools = {row["tool"] for row in
                                     audit_before_restore + audit_after_restore}
                    _json(output / "audit.json", {
                        "note": ("A confirmed restore replaces the whole Finance database, "
                                 "including mcp_audit, so rows written after the exported "
                                 "backup are replaced by the archive's rows. Both snapshots "
                                 "are recorded here."),
                        "before_restore": audit_before_restore,
                        "after_restore": audit_after_restore,
                        "audited_tools": sorted(audited_tools),
                    })
                    checks["ac17_audit_covers_new_tools"] = len(audited_tools) >= 8
        finally:
            logging.getLogger().removeHandler(capture)
            server.shutdown()
            server.server_close()

        _text(output / "webdav-log.txt", "\n".join(capture.lines) + "\n")
        evidence_text = "\n".join(
            path.read_text(encoding="utf-8", errors="replace")
            for path in output.iterdir() if path.is_file() and path.suffix in
            (".json", ".txt", ".log", ".csv"))
        checks["ac11_no_credentials_in_evidence"] = WEBDAV_PASSWORD not in evidence_text

    summary = {"generated_at": datetime.now(wallos_ledger.LOCAL).isoformat(timespec="seconds"),
               "checks": checks, "ok": all(checks.values())}
    _json(output / "summary.json", summary)
    for name, ok in checks.items():
        print(f"{name}: {ok}")
    print(f"ok: {summary['ok']}")
    return 0 if summary["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
