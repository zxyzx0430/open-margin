#!/usr/bin/env python3
"""Open Margin diagnostic feedback receiver.

Accepts two content types on POST /upload:

* ``application/json`` (legacy, shipped clients up to 1.49.1) - text only.
* ``multipart/form-data`` (1.49.2+) - a ``payload`` field holding the same
  JSON as before, plus one part per screenshot under the ``shots`` field.

Both are stored as one report directory by ``feedback_store``.  Oversized
bodies are answered with HTTP 413 and ``{"ok": false, "error":
"payload_too_large"}``, the same body nginx returns for its own limit, so the
client only has to understand one error shape.
"""
from __future__ import annotations

import collections
import datetime
import hashlib
import http.server
import json
import os
import re
import secrets
import threading
import time
from email.parser import BytesParser

import feedback_store

DATA_DIR = os.environ.get("FEEDBACK_DATA_DIR", feedback_store.EXPECTED_DIR)
MIB = 1024 * 1024
MAX_BODY_BYTES = int(os.environ.get("FEEDBACK_MAX_BODY_BYTES", str(8 * MIB)))
MAX_SHOTS = 200
RATE_WINDOW_SEC = 600
RATE_MAX_REQ = 10

TOO_LARGE_PAYLOAD = {"ok": False, "error": "payload_too_large"}

_rate_lock = threading.Lock()
_ip_hits = collections.defaultdict(collections.deque)


def _safe_token(value: str, fallback: str, max_len: int = 32) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9._-]+", "_", (value or "").strip()).strip("._-")
    return (cleaned[:max_len] or fallback)


def _allow_ip(ip: str) -> bool:
    now = time.monotonic()
    with _rate_lock:
        queue = _ip_hits[ip]
        while queue and now - queue[0] > RATE_WINDOW_SEC:
            queue.popleft()
        if len(queue) >= RATE_MAX_REQ:
            return False
        queue.append(now)
        return True


def _parse_multipart(content_type: str, body: bytes):
    """Return (fields, files) from a multipart body, both order-stable."""
    raw = (
        b"Content-Type: " + content_type.encode("latin-1")
        + b"\r\nMIME-Version: 1.0\r\n\r\n" + body
    )
    message = BytesParser().parsebytes(raw)
    if not message.is_multipart():
        raise ValueError("not multipart")
    fields: dict[str, str] = {}
    files: list[tuple[str, bytes]] = []
    for part in message.get_payload():
        disposition = part.get("Content-Disposition", "") or ""
        filename = part.get_filename()
        payload = part.get_payload(decode=True) or b""
        if filename is not None:
            files.append((filename, payload))
            continue
        name = part.get_param("name", header="content-disposition")
        if not name:
            continue
        fields[name] = payload.decode("utf-8", "replace")
    return fields, files


class FeedbackHandler(http.server.BaseHTTPRequestHandler):
    server_version = "OpenMarginFeedback/2.0"

    def log_message(self, fmt, *args):
        return

    def _send_json(self, status: int, payload: dict):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/health":
            self._send_json(200, {"ok": True})
        else:
            self._send_json(404, {"ok": False, "error": "not_found"})

    def do_POST(self):
        if self.path != "/upload":
            self._send_json(404, {"ok": False, "error": "not_found"})
            return

        client_ip = (self.headers.get("X-Real-IP") or self.client_address[0] or "unknown").strip()
        if not _allow_ip(client_ip):
            self._send_json(429, {"ok": False, "error": "rate_limit_exceeded"})
            return

        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self._send_json(400, {"ok": False, "error": "invalid_content_length"})
            return

        if length > MAX_BODY_BYTES:
            # Do not read the body: the client is told at once and the
            # connection is dropped rather than drained.
            self.close_connection = True
            self._send_json(413, TOO_LARGE_PAYLOAD)
            return
        if length <= 0:
            self._send_json(400, {"ok": False, "error": "empty_body"})
            return

        raw = self.rfile.read(length)
        content_type = (self.headers.get("Content-Type") or "").split(";", 1)[0].strip().lower()

        shots: list[tuple[str, bytes]] = []
        if content_type == "multipart/form-data":
            try:
                fields, files = _parse_multipart(self.headers.get("Content-Type", ""), raw)
                data = json.loads(fields.get("payload", ""))
            except Exception:
                self._send_json(400, {"ok": False, "error": "invalid_multipart"})
                return
            if not isinstance(data, dict):
                self._send_json(400, {"ok": False, "error": "invalid_multipart"})
                return
            if len(files) > MAX_SHOTS:
                self._send_json(413, TOO_LARGE_PAYLOAD)
                return
            seen: set[str] = set()
            for name, payload in files:
                safe = feedback_store.safe_file_name(name)
                if safe is None or safe in seen:
                    self._send_json(400, {"ok": False, "error": "invalid_attachment_name"})
                    return
                seen.add(safe)
                shots.append((safe, payload))
        elif content_type in ("application/json", ""):
            try:
                data = json.loads(raw.decode("utf-8"))
            except Exception:
                self._send_json(400, {"ok": False, "error": "invalid_json"})
                return
            if not isinstance(data, dict):
                self._send_json(400, {"ok": False, "error": "invalid_json"})
                return
        else:
            self._send_json(415, {"ok": False, "error": "unsupported_media_type"})
            return

        log_text = data.get("log_text")
        if not isinstance(log_text, str) or not log_text.strip():
            self._send_json(400, {"ok": False, "error": "log_text_required"})
            return

        description = str(data.get("description") or "").strip()[:2000]
        contact = str(data.get("contact") or "").strip()[:200]
        app_version = str(data.get("app_version") or "unknown").strip()[:32]
        version_code = data.get("version_code")
        device_model = str(data.get("device_model") or "unknown").strip()[:64]
        android_version = str(data.get("android_version") or "unknown").strip()[:64]
        file_name = str(data.get("file_name") or "").strip()[:120]

        now = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8)))
        feedback_id = f"FB-{now.strftime('%m%d')}-{secrets.token_hex(2).upper()}"
        prefix = (
            f"{now.strftime('%Y%m%d-%H%M%S')}_{_safe_token(app_version, 'ver')}_"
            f"{_safe_token(device_model, 'dev')}_{feedback_id}"
        )

        header_lines = [
            f"反馈编号: {feedback_id}",
            f"提交时间: {now.isoformat()}",
            f"应用版本: {app_version} ({version_code})",
            f"设备型号: {device_model}",
            f"Android 版本: {android_version}",
            f"联系方式: {contact or '未填写'}",
            f"问题描述: {description or '未填写'}",
            f"原文件名: {file_name or '无'}",
            f"附件截图: {len(shots)} 张",
            "",
            "--- 诊断日志 ---",
            "",
        ]
        attachments = [
            {"name": name, "bytes": len(payload), "sha256": hashlib.sha256(payload).hexdigest()}
            for name, payload in shots
        ]
        meta = {
            "feedback_id": feedback_id,
            "submitted_at": now.isoformat(),
            "app_version": app_version,
            "version_code": version_code,
            "device_model": device_model,
            "android_version": android_version,
            "contact": contact,
            "description": description,
            "file_name": file_name,
            "log_bytes": len(log_text.encode("utf-8")),
            "attachments": attachments,
            "attachment_bytes": sum(entry["bytes"] for entry in attachments),
            "body_bytes": length,
            "client_ip": client_ip,
        }

        try:
            feedback_store.write_report(prefix, "\n".join(header_lines) + log_text, meta, shots, DATA_DIR)
        except FileExistsError:
            self._send_json(503, {"ok": False, "error": "storage_conflict"})
            return
        except OSError:
            self._send_json(507, {"ok": False, "error": "storage_unavailable"})
            return

        try:
            feedback_store.enforce_quota(keep=(prefix,), data_dir=DATA_DIR)
        except OSError:
            pass  # the report is already stored; the next upload retries the sweep

        self._send_json(200, {"ok": True, "feedback_id": feedback_id})


if __name__ == "__main__":
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 18791), FeedbackHandler)
    httpd.serve_forever()
