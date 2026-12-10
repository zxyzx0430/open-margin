"""MCP WebDAV backup list/upload/download without credential leaks (AC-20261206-11)."""
import base64
import io
import json
import logging
import os
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch
from urllib.parse import urlsplit

import app as core
import backup_snapshot
import mcp_service

def _unwrap(body):
    """Return the business payload of one tool call.

    Tools answer with the uniform envelope; these tests assert on the payload,
    so unwrap here instead of repeating it at every call site.
    """
    from test_support import unwrap
    return unwrap(body)


class _Svc:
    """Proxy that calls the real tools and hands back the payload."""

    def __getattr__(self, name):
        import mcp_service
        target = getattr(mcp_service, name)
        if not callable(target):
            return target
        def call(*args, **kwargs):
            return _unwrap(target(*args, **kwargs))
        return call


svc = _Svc()

import webdav_client

TS = 1791756000000
USER = "webdav-owner"
PASSWORD = "canary-webdav-password-9f3a"


class _Handler(BaseHTTPRequestHandler):
    files = {}
    base = "/backups/"

    def log_message(self, _format, *_args):
        return

    def _authorized(self):
        expected = "Basic " + base64.b64encode(
            f"{USER}:{PASSWORD}".encode()).decode()
        if self.headers.get("Authorization") != expected:
            self.send_response(401)
            self.send_header("WWW-Authenticate", 'Basic realm="test"')
            self.send_header("Content-Length", "0")
            self.end_headers()
            return False
        return True

    def _path(self):
        return urlsplit(self.path).path

    def _finish(self, status, body=b"", content_type="text/plain"):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if body:
            self.wfile.write(body)

    def do_MKCOL(self):
        if not self._authorized():
            return
        if self._path() == self.base:
            self._finish(405)
        else:
            self._finish(201)

    def do_PUT(self):
        if not self._authorized():
            return
        length = int(self.headers.get("Content-Length", "0"))
        self.files[self._path()] = self.rfile.read(length)
        self._finish(201)

    def do_MOVE(self):
        if not self._authorized():
            return
        destination = urlsplit(self.headers.get("Destination", "")).path
        if self._path() not in self.files:
            self._finish(404)
            return
        self.files[destination] = self.files.pop(self._path())
        self._finish(201)

    def do_DELETE(self):
        if not self._authorized():
            return
        self.files.pop(self._path(), None)
        self._finish(204)

    def do_GET(self):
        if not self._authorized():
            return
        body = self.files.get(self._path())
        if body is None:
            self._finish(404)
        else:
            self._finish(200, body, "application/zip")

    def do_PROPFIND(self):
        if not self._authorized():
            return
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


class MCPWebDavTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="openmargin-ac11-")
        self.root = Path(self.tmp.name)
        core.DB = self.root / "transactions.sqlite3"
        core.ADMIN_TOKEN = "test-admin-key-1234567890"
        self.original_backup_dir = backup_snapshot.BACKUP_DIR
        backup_snapshot.BACKUP_DIR = self.root / "backups"
        with core.db_connection() as db:
            db.execute("""INSERT INTO transactions
                (event_id,timestamp_ms,amount_cents,currency,direction,source,
                 category,merchant,review_status)
                VALUES('webdav:1',?,'4321','CNY','EXPENSE','MANUAL','FOOD',
                       'WebDAV Shop','confirmed')""", (TS,))
        _Handler.files = {}
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base_url = f"http://127.0.0.1:{self.server.server_port}/backups/"
        self.env = patch.dict(os.environ, {
            "FINANCE_WEBDAV_URL": self.base_url,
            "FINANCE_WEBDAV_USERNAME": USER,
            "FINANCE_WEBDAV_PASSWORD": PASSWORD,
            "NO_PROXY": "127.0.0.1,localhost",
            "no_proxy": "127.0.0.1,localhost",
        })
        self.env.start()
        self.log_records = []
        handler = logging.Handler()
        handler.emit = lambda record: self.log_records.append(record.getMessage())
        self.log_handler = handler
        logging.getLogger().addHandler(handler)

    def tearDown(self):
        logging.getLogger().removeHandler(self.log_handler)
        self.env.stop()
        self.server.shutdown()
        self.server.server_close()
        backup_snapshot.BACKUP_DIR = self.original_backup_dir
        self.tmp.cleanup()

    def assert_no_credentials(self, value):
        text = json.dumps(value, ensure_ascii=False) if not isinstance(value, str) else value
        self.assertNotIn(PASSWORD, text)
        self.assertNotIn(USER, text)

    def test_upload_list_download_round_trip(self):
        upload = svc.webdav_upload_backup()
        self.assertTrue(upload["uploaded"], upload)
        self.assertRegex(upload["name"], r"^open-margin-backup-\d{8}-\d{6}\.zip$")
        self.assert_no_credentials(upload)
        listed = svc.webdav_list_backups()
        self.assertEqual(listed["count"], 1, listed)
        self.assertEqual(listed["items"][0]["name"], upload["name"])
        self.assertGreater(listed["items"][0]["size_bytes"], 0)
        self.assert_no_credentials(listed)
        downloaded = svc.webdav_download_backup(upload["name"])
        self.assert_no_credentials(downloaded)
        data = base64.b64decode(downloaded["archive_base64"])
        self.assertEqual(downloaded["size_bytes"], len(data))
        manifest, entries = backup_snapshot.read_archive(data)
        self.assertEqual(manifest["databases"][0]["name"], "transactions")
        self.assertIn("transactions.sqlite3", entries)

    def test_credentials_never_appear_in_errors_or_logs(self):
        with patch.dict(os.environ, {"FINANCE_WEBDAV_PASSWORD": "wrong-password-canary"}):
            result = svc.webdav_list_backups()
        self.assertIn("error", result)
        self.assertNotIn("wrong-password-canary", json.dumps(result))
        self.assertNotIn(PASSWORD, result["error"])
        self.assert_no_credentials(svc.webdav_upload_backup())
        self.assert_no_credentials(svc.webdav_download_backup(
            "open-margin-backup-20261206-000000.zip"))
        joined = "\n".join(self.log_records)
        self.assertNotIn(PASSWORD, joined)
        self.assertNotIn("wrong-password-canary", joined)

    def test_invalid_file_names_are_rejected(self):
        for name in ("../escape.zip", "other.zip",
                     "open-margin-backup-20261206-000000.zip/../x"):
            result = svc.webdav_download_backup(name)
            self.assertIn("error", result, name)
            self.assert_no_credentials(result)

    def test_list_without_configuration_returns_an_error(self):
        with patch.dict(os.environ, {"FINANCE_WEBDAV_URL": ""}):
            result = svc.webdav_list_backups()
        self.assertIn("not configured", result["error"])
        self.assertEqual(result["error_code"], "NOT_CONFIGURED")

    def test_publish_timeout_reports_the_archive_to_check(self):
        request = webdav_client._request

        def lose_move_response(config, method, url, **kwargs):
            response = request(config, method, url, **kwargs)
            if method == "MOVE":
                raise webdav_client.WebDavError("synthetic lost MOVE response")
            return response

        with patch("webdav_client._request", side_effect=lose_move_response):
            result = svc.webdav_upload_backup()
        self.assertEqual(result["error_code"], "UPSTREAM_UNAVAILABLE")
        self.assertTrue(result["outcome_unknown"])
        self.assertIsNone(result["uploaded"])
        self.assertFalse(result["retryable"])
        self.assertIn("Check WebDAV", result["warning"])
        self.assertEqual([item["name"] for item in svc.webdav_list_backups()["items"]],
                         [result["name"]])

    def test_prune_keeps_the_newest_ten(self):
        names = [f"open-margin-backup-202612{i:02d}-000000.zip" for i in range(1, 13)]
        for name in names:
            _Handler.files["/backups/" + name] = b"x"
        deleted = webdav_client.prune_backups(webdav_client.config_from_env(), keep=10)
        self.assertEqual(deleted, 2)
        remaining = sorted(path.rsplit("/", 1)[-1] for path in _Handler.files)
        self.assertEqual(len(remaining), 10)
        self.assertEqual(remaining, names[2:])


if __name__ == "__main__":
    unittest.main()
