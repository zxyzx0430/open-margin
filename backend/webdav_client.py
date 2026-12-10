"""Small dependency-free WebDAV client for backup list/upload/download.

Credentials come from ``FINANCE_WEBDAV_URL`` / ``FINANCE_WEBDAV_USERNAME`` /
``FINANCE_WEBDAV_PASSWORD`` and are never accepted as tool arguments, never
placed in a URL and never written to a response or log. HTTP Basic auth is
sent only in the request header. Cross-host redirects are refused so the
Authorization header cannot be forwarded to another origin.
"""
from __future__ import annotations

import base64
import os
import re
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime

BACKUP_NAME = re.compile(r"^open-margin-backup-\d{8}-\d{6}\.zip$")
PROPFIND_BODY = b"""<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:displayname/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:resourcetype/>
  </d:prop>
</d:propfind>"""
MAX_LIST_BYTES = 2 * 1024 * 1024
MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024
TIMEOUT_SECONDS = 30


class WebDavError(RuntimeError):
    """A WebDAV operation failed without exposing credentials."""


class WebDavConfigurationError(WebDavError):
    """The configured backup destination is missing or invalid."""


class WebDavInvalidName(WebDavError):
    """The supplied archive name is invalid."""


class WebDavBackupNotFound(WebDavError):
    """The requested archive is absent on the remote server."""


class WebDavPublishUnknown(WebDavError):
    """A request to publish the final archive could not be confirmed."""


@dataclass(frozen=True)
class WebDavConfig:
    base_url: str
    username: str
    password: str


def config_from_env() -> WebDavConfig:
    url = os.getenv("FINANCE_WEBDAV_URL", "").strip()
    username = os.getenv("FINANCE_WEBDAV_USERNAME", "")
    password = os.getenv("FINANCE_WEBDAV_PASSWORD", "")
    if not url or not username or not password:
        raise WebDavConfigurationError("WebDAV is not configured "
                                       "(FINANCE_WEBDAV_URL/USERNAME/PASSWORD)")
    return validate_config(WebDavConfig(url, username, password))


def validate_config(config: WebDavConfig) -> WebDavConfig:
    parsed = urllib.parse.urlsplit(config.base_url.strip())
    if parsed.scheme not in ("https", "http") or not parsed.netloc:
        raise WebDavConfigurationError("WebDAV URL must be an http(s) URL")
    if parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise WebDavConfigurationError("WebDAV URL must not contain credentials, a query or a fragment")
    if parsed.scheme == "http":
        loopback = parsed.hostname in ("127.0.0.1", "::1", "localhost")
        if not loopback and os.getenv("FINANCE_WEBDAV_ALLOW_HTTP") != "1":
            raise WebDavConfigurationError("WebDAV URL must use HTTPS")
    base = config.base_url.strip()
    if not base.endswith("/"):
        base += "/"
    return WebDavConfig(base, config.username, config.password)


def backup_name(now: datetime | None = None) -> str:
    stamp = (now or datetime.now(timezone.utc)).strftime("%Y%m%d-%H%M%S")
    return f"open-margin-backup-{stamp}.zip"


def list_backups(config: WebDavConfig, *, ensure: bool = False) -> list[dict]:
    config = validate_config(config)
    if ensure:
        ensure_collection(config)
    status, body = _request(config, "PROPFIND", config.base_url,
                            data=PROPFIND_BODY,
                            headers={"Depth": "1",
                                     "Content-Type": "application/xml; charset=utf-8"},
                            max_bytes=MAX_LIST_BYTES)
    if status == 404:
        return []
    if status not in range(200, 300):
        raise WebDavError(f"WebDAV list failed with HTTP {status}")
    return _parse_propfind(body)


def upload_backup(config: WebDavConfig, name: str, data: bytes) -> None:
    config = validate_config(config)
    _require_backup_name(name)
    ensure_collection(config)
    final_url = urllib.parse.urljoin(config.base_url, name)
    temporary_url = final_url + ".tmp"
    status, _ = _request(config, "PUT", temporary_url, data=data,
                         headers={"Content-Type": "application/zip"},
                         max_bytes=MAX_LIST_BYTES)
    if status not in range(200, 300):
        raise WebDavError(f"WebDAV temporary upload failed with HTTP {status}")
    try:
        status, _ = _request(config, "MOVE", temporary_url,
                             headers={"Destination": final_url, "Overwrite": "T"},
                             max_bytes=MAX_LIST_BYTES)
        if status in range(200, 300):
            return
        # Lightweight servers sometimes do not implement MOVE. Fall back to a
        # direct PUT and clean up the temporary object.
        status, _ = _request(config, "PUT", final_url, data=data,
                             headers={"Content-Type": "application/zip"},
                             max_bytes=MAX_LIST_BYTES)
        _request(config, "DELETE", temporary_url, max_bytes=MAX_LIST_BYTES)
    except WebDavError as exc:
        raise WebDavPublishUnknown(str(exc)) from exc
    if status not in range(200, 300):
        raise WebDavError(f"WebDAV upload failed with HTTP {status}")


def download_backup(config: WebDavConfig, name: str) -> bytes:
    config = validate_config(config)
    _require_backup_name(name)
    url = urllib.parse.urljoin(config.base_url, name)
    status, body = _request(config, "GET", url, max_bytes=MAX_DOWNLOAD_BYTES)
    if status == 404:
        raise WebDavBackupNotFound(f"WebDAV download failed with HTTP {status}")
    if status not in range(200, 300):
        raise WebDavError(f"WebDAV download failed with HTTP {status}")
    return body


def prune_backups(config: WebDavConfig, keep: int = 10) -> int:
    if keep < 1:
        raise WebDavError("keep must be at least 1")
    files = list_backups(config)
    deleted = 0
    for entry in files[keep:]:
        url = urllib.parse.urljoin(config.base_url, entry["name"])
        status, _ = _request(config, "DELETE", url, max_bytes=MAX_LIST_BYTES)
        if status in range(200, 300) or status == 404:
            deleted += 1
    return deleted


def ensure_collection(config: WebDavConfig) -> None:
    status, _ = _request(config, "MKCOL", config.base_url, max_bytes=MAX_LIST_BYTES)
    # 405 = already exists; some servers redirect the collection URL.
    if status in (200, 201, 204, 301, 302, 405):
        return
    raise WebDavError(f"WebDAV collection is not accessible (HTTP {status})")


def _request(config: WebDavConfig, method: str, url: str, *,
             data: bytes | None = None, headers: dict | None = None,
             max_bytes: int) -> tuple[int, bytes]:
    config = validate_config(config)
    parsed = urllib.parse.urlsplit(url)
    base = urllib.parse.urlsplit(config.base_url)
    if (parsed.scheme, parsed.netloc) != (base.scheme, base.netloc):
        raise WebDavError("Refusing a WebDAV request to a different host")
    token = base64.b64encode(
        f"{config.username}:{config.password}".encode("utf-8")).decode("ascii")
    request = urllib.request.Request(url, data=data, method=method,
                                     headers={"Authorization": "Basic " + token,
                                              **(headers or {})})
    opener = urllib.request.build_opener(_SameHostRedirects())
    try:
        with opener.open(request, timeout=TIMEOUT_SECONDS) as response:
            return response.status, _read_limited(response, max_bytes)
    except urllib.error.HTTPError as exc:
        with exc:
            body = _read_limited(exc, max_bytes)
        return exc.code, body
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        reason = getattr(exc, "reason", exc)
        raise WebDavError(f"WebDAV request failed: {reason}") from None


def _read_limited(stream, max_bytes: int) -> bytes:
    body = stream.read(max_bytes + 1)
    if len(body) > max_bytes:
        raise WebDavError("WebDAV response is larger than the allowed limit")
    return body


class _SameHostRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        old = urllib.parse.urlsplit(req.full_url)
        new = urllib.parse.urlsplit(newurl)
        if (old.scheme, old.netloc) != (new.scheme, new.netloc):
            raise WebDavError("Refusing a WebDAV redirect to a different host")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _parse_propfind(body: bytes) -> list[dict]:
    try:
        root = ET.fromstring(body)
    except ET.ParseError as exc:
        raise WebDavError("WebDAV list returned malformed XML") from exc
    items: list[dict] = []
    for response in root.iter():
        if _local(response.tag) != "response":
            continue
        href = _first_text(response, "href")
        if not href:
            continue
        name = urllib.parse.unquote(
            urllib.parse.urlsplit(href).path.rstrip("/").rsplit("/", 1)[-1])
        if not BACKUP_NAME.match(name):
            continue
        if _has_collection(response):
            continue
        size = _first_text(response, "getcontentlength").strip()
        modified = _first_text(response, "getlastmodified").strip()
        items.append({
            "name": name,
            "size_bytes": int(size) if size.isdigit() else 0,
            "modified_ms": _http_date_ms(modified),
        })
    return sorted(items, key=lambda item: (item["modified_ms"], item["name"]),
                  reverse=True)


def _has_collection(response: ET.Element) -> bool:
    for node in response.iter():
        if _local(node.tag) == "collection":
            return True
    return False


def _first_text(element: ET.Element, local: str) -> str:
    for child in element.iter():
        if _local(child.tag) == local:
            return child.text or ""
    return ""


def _http_date_ms(value: str) -> int:
    if not value:
        return 0
    try:
        parsed = parsedate_to_datetime(value)
    except (TypeError, ValueError):
        return 0
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return int(parsed.timestamp() * 1000)


def _local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def _require_backup_name(name: str) -> None:
    if not isinstance(name, str) or not BACKUP_NAME.match(name):
        raise WebDavInvalidName("Backup name must match open-margin-backup-YYYYMMDD-HHMMSS.zip")
