"""Tests for the feedback receiver, store layout and retention cleanup.

Run from this directory::

    python -m unittest discover -p 'test_*.py' -v
"""
from __future__ import annotations

import http.client
import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import cleanup_feedback  # noqa: E402
import feedback_store  # noqa: E402
import server  # noqa: E402

MIB = 1024 * 1024


def multipart_body(fields, files, boundary="----openMarginTestBoundary"):
    chunks = []
    for name, value in fields.items():
        chunks.append(
            (
                "--%s\r\nContent-Disposition: form-data; name=\"%s\"\r\n\r\n%s\r\n"
                % (boundary, name, value)
            ).encode("utf-8")
        )
    for name, filename, payload in files:
        chunks.append(
            (
                "--%s\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\n"
                "Content-Type: image/jpeg\r\n\r\n" % (boundary, name, filename)
            ).encode("utf-8")
            + payload
            + b"\r\n"
        )
    chunks.append(("--%s--\r\n" % boundary).encode("utf-8"))
    return b"".join(chunks), "multipart/form-data; boundary=%s" % boundary


class FeedbackServerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls._tmp = tempfile.TemporaryDirectory()
        cls.data_dir = cls._tmp.name
        cls._old_data_dir = server.DATA_DIR
        cls._old_store_dir = feedback_store.DATA_DIR
        cls._old_rate = server.RATE_MAX_REQ
        server.DATA_DIR = cls.data_dir
        feedback_store.DATA_DIR = cls.data_dir
        server.RATE_MAX_REQ = 1000
        cls.httpd = ThreadingHTTPServer(("127.0.0.1", 0), server.FeedbackHandler)
        cls.port = cls.httpd.server_address[1]
        cls.thread = threading.Thread(target=cls.httpd.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()
        server.DATA_DIR = cls._old_data_dir
        feedback_store.DATA_DIR = cls._old_store_dir
        server.RATE_MAX_REQ = cls._old_rate
        cls._tmp.cleanup()

    def _post(self, body, content_type, path="/upload"):
        request = urllib.request.Request(
            "http://127.0.0.1:%d%s" % (self.port, path),
            data=body,
            headers={"Content-Type": content_type, "X-Real-IP": "10.0.0.%d" % (abs(hash(self.id())) % 200)},
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read())

    def _json_upload(self, text="log line\n", **extra):
        payload = {"log_text": text, "app_version": "1.49.2", "version_code": 72}
        payload.update(extra)
        return self._post(json.dumps(payload).encode("utf-8"), "application/json")

    def test_json_upload_writes_one_report_directory(self):
        status, body = self._json_upload("hello legacy path\n")
        self.assertEqual(status, 200)
        self.assertTrue(body["ok"])
        prefix = body["feedback_id"]
        reports = feedback_store.list_reports(self.data_dir)
        match = [report for report in reports if report.prefix.endswith(prefix)]
        self.assertEqual(len(match), 1)
        report = match[0]
        self.assertEqual(report.kind, "dir")
        self.assertTrue(os.path.isfile(os.path.join(report.path, "report.txt")))
        self.assertTrue(os.path.isfile(os.path.join(report.path, "meta.json")))
        with open(os.path.join(report.path, "report.txt"), encoding="utf-8") as handle:
            self.assertIn("hello legacy path", handle.read())

    def test_multipart_upload_stores_shots_and_manifest(self):
        shots = [("shot_a.jpg", b"\xff\xd8" + b"a" * 4096), ("shot_b.jpg", b"\xff\xd8" + b"b" * 2048)]
        body, content_type = multipart_body(
            {"payload": json.dumps({"log_text": "with shots", "app_version": "1.49.2", "version_code": 72})},
            [("shots", name, payload) for name, payload in shots],
        )
        status, response = self._post(body, content_type)
        self.assertEqual(status, 200)
        self.assertTrue(response["ok"])
        report = [
            item for item in feedback_store.list_reports(self.data_dir)
            if item.prefix.endswith(response["feedback_id"])
        ][0]
        with open(os.path.join(report.path, "meta.json"), encoding="utf-8") as handle:
            meta = json.load(handle)
        self.assertEqual(len(meta["attachments"]), 2)
        self.assertEqual(meta["attachment_bytes"], 4098 + 2050)
        stored = sorted(os.listdir(os.path.join(report.path, "shots")))
        self.assertEqual(stored, ["shot_a.jpg", "shot_b.jpg"])
        self.assertEqual(
            os.path.getsize(os.path.join(report.path, "shots", "shot_a.jpg")), 4098
        )

    def test_multipart_without_shots_is_accepted(self):
        body, content_type = multipart_body(
            {"payload": json.dumps({"log_text": "no shots", "app_version": "1.49.2"})}, []
        )
        status, response = self._post(body, content_type)
        self.assertEqual(status, 200)
        report = [
            item for item in feedback_store.list_reports(self.data_dir)
            if item.prefix.endswith(response["feedback_id"])
        ][0]
        with open(os.path.join(report.path, "meta.json"), encoding="utf-8") as handle:
            self.assertEqual(json.load(handle)["attachments"], [])

    def test_attachment_name_cannot_escape_the_report(self):
        body, content_type = multipart_body(
            {"payload": json.dumps({"log_text": "traversal", "app_version": "1.49.2"})},
            [("shots", "../../evil.jpg", b"payload")],
        )
        status, response = self._post(body, content_type)
        self.assertEqual(status, 200)
        report = [
            item for item in feedback_store.list_reports(self.data_dir)
            if item.prefix.endswith(response["feedback_id"])
        ][0]
        self.assertEqual(os.listdir(os.path.join(report.path, "shots")), ["evil.jpg"])
        self.assertFalse(os.path.exists(os.path.join(self.data_dir, "..", "evil.jpg")))

    def test_oversized_body_returns_exactly_one_error_shape(self):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            connection.putrequest("POST", "/upload")
            connection.putheader("Content-Type", "application/json")
            connection.putheader("Content-Length", str(server.MAX_BODY_BYTES + 1))
            connection.putheader("X-Real-IP", "10.9.9.9")
            connection.endheaders()
            response = connection.getresponse()
            self.assertEqual(response.status, 413)
            self.assertEqual(json.loads(response.read()), {"ok": False, "error": "payload_too_large"})
        finally:
            connection.close()

    def test_quota_deletes_the_oldest_whole_report(self):
        with tempfile.TemporaryDirectory() as tmp:
            for index in range(3):
                prefix = "2026120%d-00000%d_1.49.2_dev_FB-120%d-000%d" % (index + 1, index, index + 1, index)
                feedback_store.write_report(
                    prefix,
                    "log %d" % index,
                    {"feedback_id": prefix.rsplit("_", 1)[-1], "submitted_at": "2026-12-0%dT00:00:00+08:00" % (index + 1)},
                    [("shot.jpg", b"x" * 1000)],
                    tmp,
                )
            oldest = [report for report in feedback_store.list_reports(tmp)][0]
            self.assertEqual(oldest.prefix, "20261201-000000_1.49.2_dev_FB-1201-0000")
            newest = feedback_store.list_reports(tmp)[-1]
            deleted = feedback_store.enforce_quota(
                keep=(newest.prefix,), data_dir=tmp, quota=oldest.bytes + newest.bytes + 10, log=lambda *_: None
            )
            self.assertEqual([prefix for prefix, _ in deleted], [oldest.prefix])
            self.assertFalse(os.path.exists(oldest.path))
            self.assertTrue(os.path.isdir(newest.path))
            self.assertTrue(os.path.isfile(os.path.join(newest.path, "shots", "shot.jpg")))


class CleanupTest(unittest.TestCase):
    def test_cleanup_removes_whole_reports_in_both_layouts(self):
        with tempfile.TemporaryDirectory() as tmp:
            # Legacy flat pair, older than the cutoff.
            legacy_prefix = "20260101-000000_1.48.0_dev_FB-0101-AAAA"
            with open(os.path.join(tmp, legacy_prefix + ".txt"), "w", encoding="utf-8") as handle:
                handle.write("old")
            with open(os.path.join(tmp, legacy_prefix + ".meta.json"), "w", encoding="utf-8") as handle:
                json.dump({"feedback_id": "FB-0101-AAAA"}, handle)
            old = 1_700_000_000
            for suffix in (".txt", ".meta.json"):
                os.utime(os.path.join(tmp, legacy_prefix + suffix), (old, old))

            # Directory report, also old.
            dir_prefix = "20260102-000000_1.48.0_dev_FB-0102-BBBB"
            feedback_store.write_report(
                dir_prefix,
                "old dir",
                {"feedback_id": "FB-0102-BBBB", "submitted_at": "2026-01-02T00:00:00+08:00"},
                [("shot.jpg", b"x" * 10)],
                tmp,
            )

            # Fresh report, must survive.
            fresh_prefix = "20261205-000000_1.49.2_dev_FB-1205-CCCC"
            feedback_store.write_report(fresh_prefix, "fresh", {"feedback_id": "FB-1205-CCCC"}, [], tmp)

            status_path = os.path.join(tmp, "processing-status.json")
            with open(status_path, "w", encoding="utf-8") as handle:
                json.dump({"items": {"FB-0101-AAAA": {"state": "new"}, "FB-1205-CCCC": {"state": "new"}}}, handle)

            argv = sys.argv
            sys.argv = [
                "cleanup_feedback.py", "--apply", "--allow-foreign-dir", "--data-dir", tmp,
            ]
            try:
                self.assertEqual(cleanup_feedback.main(), 0)
            finally:
                sys.argv = argv

            remaining = [report.prefix for report in feedback_store.list_reports(tmp)]
            self.assertEqual(remaining, [fresh_prefix])
            self.assertFalse(os.path.exists(os.path.join(tmp, legacy_prefix + ".meta.json")))
            self.assertFalse(os.path.exists(os.path.join(tmp, dir_prefix)))
            with open(status_path, encoding="utf-8") as handle:
                items = json.load(handle)["items"]
            self.assertEqual(sorted(items), ["FB-1205-CCCC"])


if __name__ == "__main__":
    unittest.main()
