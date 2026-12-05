"""Storage layout, quota and status bookkeeping for the feedback receiver.

A report is one directory::

    <data_dir>/<prefix>/report.txt
    <data_dir>/<prefix>/meta.json
    <data_dir>/<prefix>/shots/<uploaded file>

Reports written before 1.49.2 are two flat files
(``<prefix>.txt`` + ``<prefix>.meta.json``).  Both layouts are listed,
pruned and deleted as one unit, so "delete the oldest report" never leaves
half a report behind.
"""
from __future__ import annotations

import json
import os
import re
import shutil
import tempfile
import uuid
from contextlib import contextmanager
from datetime import datetime

try:  # POSIX only; Windows dev boxes fall back to no cross-process lock.
    import fcntl
except ImportError:  # pragma: no cover - exercised on Windows only
    fcntl = None

EXPECTED_DIR = "/var/lib/open-margin-feedback"
DATA_DIR = os.environ.get("FEEDBACK_DATA_DIR", EXPECTED_DIR)

TEXT_NAME = "report.txt"
META_NAME = "meta.json"
SHOTS_DIR = "shots"
TMP_DIR = ".tmp"
HEARTBEAT_NAME = ".upload-heartbeat"
STORE_LOCK = ".store.lock"
STATUS_FILE = "processing-status.json"
STATUS_LOCK = "processing-status.json.lock"

MIB = 1024 * 1024

QUOTA_BYTES = int(os.environ.get("FEEDBACK_QUOTA_BYTES", str(512 * MIB)))
QUOTA_LOW_BYTES = int(os.environ.get("FEEDBACK_QUOTA_LOW_BYTES", str(256 * MIB)))
LOW_SPACE_BYTES = int(os.environ.get("FEEDBACK_LOW_SPACE_BYTES", str(2 * 1024 * MIB)))

SAFE_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,119}$")
RESERVED = {HEARTBEAT_NAME, STORE_LOCK, STATUS_FILE, STATUS_LOCK}


class Report:
    __slots__ = ("prefix", "kind", "path", "bytes", "created_ts")

    def __init__(self, prefix, kind, path, size, created_ts):
        self.prefix = prefix
        self.kind = kind  # "dir" or "legacy"
        self.path = path
        self.bytes = size
        self.created_ts = created_ts

    def __repr__(self):  # pragma: no cover - debugging aid
        return "Report(%r, %s, %d bytes)" % (self.prefix, self.kind, self.bytes)


def data_dir_path(data_dir: str | None = None) -> str:
    return os.path.abspath(data_dir or DATA_DIR)


def safe_file_name(name: str) -> str | None:
    """Return a bare, allow-listed file name, or None if it is unsafe."""
    base = os.path.basename((name or "").replace("\\", "/")).strip()
    if not base or base in (".", "..") or not SAFE_NAME_RE.match(base):
        return None
    return base


def current_quota(data_dir: str | None = None) -> int:
    """Quota for this moment: 512 MiB, or 256 MiB when the disk is tight."""
    path = data_dir_path(data_dir)
    try:
        usage = shutil.disk_usage(path)
    except OSError:
        return QUOTA_BYTES
    return QUOTA_LOW_BYTES if usage.free < LOW_SPACE_BYTES else QUOTA_BYTES


def directory_size(path: str) -> int:
    total = 0
    for root, _dirs, files in os.walk(path):
        for name in files:
            full = os.path.join(root, name)
            try:
                if os.path.islink(full):
                    continue
                total += os.lstat(full).st_size
            except OSError:
                continue
    return total


def _parse_ts(value) -> float | None:
    if not isinstance(value, str) or not value:
        return None
    try:
        return datetime.fromisoformat(value).timestamp()
    except ValueError:
        return None


def _dir_report(path: str) -> Report:
    meta = read_meta(os.path.join(path, META_NAME))
    created = _parse_ts(meta.get("submitted_at"))
    if created is None:
        created = os.lstat(path).st_mtime
    return Report(os.path.basename(path), "dir", path, directory_size(path), created)


def _legacy_report(data_dir: str, prefix: str, meta_path: str | None) -> Report:
    paths = [os.path.join(data_dir, prefix + ".txt")]
    if meta_path:
        paths.append(meta_path)
    size = 0
    created = None
    for path in paths:
        try:
            st = os.lstat(path)
        except OSError:
            continue
        size += st.st_size
        if path.endswith(".meta.json"):
            created = _parse_ts(read_meta(path).get("submitted_at")) or st.st_mtime
    if created is None:
        created = 0.0
    return Report(prefix, "legacy", data_dir, size, created)


def read_meta(path: str) -> dict:
    try:
        with open(path, encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def list_reports(data_dir: str | None = None) -> list[Report]:
    """Every report in the directory, oldest first, both layouts."""
    base = data_dir_path(data_dir)
    try:
        names = sorted(os.listdir(base))
    except OSError:
        return []
    reports: list[Report] = []
    legacy: dict[str, str | None] = {}
    for name in names:
        if name in RESERVED or name.startswith("."):
            continue
        path = os.path.join(base, name)
        if os.path.islink(path):
            continue
        if os.path.isdir(path):
            reports.append(_dir_report(path))
        elif os.path.isfile(path) and name.endswith(".meta.json"):
            legacy[name[: -len(".meta.json")]] = path
        elif os.path.isfile(path) and name.endswith(".txt"):
            legacy.setdefault(name[: -len(".txt")], None)
    for prefix, meta_path in legacy.items():
        reports.append(_legacy_report(base, prefix, meta_path))
    reports.sort(key=lambda report: (report.created_ts, report.prefix))
    return reports


def delete_report(report: Report) -> int:
    """Delete one whole report. Returns the bytes freed."""
    freed = 0
    if report.kind == "dir":
        if os.path.isdir(report.path) and not os.path.islink(report.path):
            freed = directory_size(report.path)
            shutil.rmtree(report.path)
        return freed
    base = report.path
    for suffix in (".txt", ".meta.json"):
        path = os.path.join(base, report.prefix + suffix)
        try:
            freed += os.lstat(path).st_size
            os.unlink(path)
        except OSError:
            continue
    return freed


@contextmanager
def store_lock(data_dir: str | None = None):
    base = data_dir_path(data_dir)
    os.makedirs(base, exist_ok=True)
    path = os.path.join(base, STORE_LOCK)
    with open(path, "a+") as handle:
        if fcntl is not None:
            fcntl.flock(handle.fileno(), fcntl.LOCK_EX)
        try:
            yield
        finally:
            if fcntl is not None:
                fcntl.flock(handle.fileno(), fcntl.LOCK_UN)


def touch_heartbeat(data_dir: str | None = None) -> None:
    """Replace the heartbeat file so systemd's PathModified fires.

    With one directory per report the parent directory's mtime no longer
    changes on every upload; renaming this file into place does.
    """
    base = data_dir_path(data_dir)
    fd, tmp = tempfile.mkstemp(dir=base, prefix=".hb.", suffix=".tmp")
    try:
        os.close(fd)
        os.replace(tmp, os.path.join(base, HEARTBEAT_NAME))
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def write_report(prefix, text, meta, shots, data_dir=None) -> str:
    """Write a report atomically: build in .tmp/, then rename into place."""
    base = data_dir_path(data_dir)
    os.makedirs(base, exist_ok=True)
    tmp_root = os.path.join(base, TMP_DIR)
    os.makedirs(tmp_root, exist_ok=True)
    staging = os.path.join(tmp_root, uuid.uuid4().hex)
    final = os.path.join(base, prefix)
    if os.path.exists(final):
        raise FileExistsError(prefix)
    os.makedirs(os.path.join(staging, SHOTS_DIR), exist_ok=True)
    with open(os.path.join(staging, TEXT_NAME), "w", encoding="utf-8") as handle:
        handle.write(text)
    with open(os.path.join(staging, META_NAME), "w", encoding="utf-8") as handle:
        json.dump(meta, handle, ensure_ascii=False, indent=2)
    for name, payload in shots:
        with open(os.path.join(staging, SHOTS_DIR, name), "wb") as handle:
            handle.write(payload)
    os.rename(staging, final)
    touch_heartbeat(base)
    return final


def prune_status(report_ids, data_dir=None, apply=True, log=print) -> int:
    """Drop processing-status entries of reports that no longer exist."""
    base = data_dir_path(data_dir)
    status_path = os.path.join(base, STATUS_FILE)
    ids = {rid for rid in report_ids if rid}
    if not ids or not os.path.isfile(status_path):
        return 0
    with open(os.path.join(base, STATUS_LOCK), "a+") as lock:
        if fcntl is not None:
            fcntl.flock(lock.fileno(), fcntl.LOCK_EX)
        try:
            with open(status_path, encoding="utf-8") as handle:
                data = json.load(handle)
            items = data.get("items") if isinstance(data, dict) else None
            if not isinstance(items, dict):
                log("status: unexpected shape, left untouched")
                return 0
            stale = sorted(key for key in items if key in ids)
            if not stale:
                return 0
            log("status: drop %d entries: %s" % (len(stale), ", ".join(stale)))
            if not apply:
                return len(stale)
            for key in stale:
                del items[key]
            mode = os.stat(status_path).st_mode & 0o777
            fd, tmp = tempfile.mkstemp(dir=base, prefix=".processing-status.", suffix=".tmp")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as handle:
                    json.dump(data, handle, ensure_ascii=False, indent=2)
                    handle.write("\n")
                os.chmod(tmp, mode)
                os.replace(tmp, status_path)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)
            return len(stale)
        finally:
            if fcntl is not None:
                fcntl.flock(lock.fileno(), fcntl.LOCK_UN)


def enforce_quota(keep=(), data_dir=None, quota=None, log=print):
    """Delete whole oldest reports until the store fits its quota.

    Returns a list of (prefix, bytes_freed). The reports named in ``keep``
    are never deleted, so the upload that triggered the sweep always lands.
    """
    base = data_dir_path(data_dir)
    keep = {prefix for prefix in keep if prefix}
    deleted = []
    with store_lock(base):
        limit = current_quota(base) if quota is None else quota
        reports = list_reports(base)
        total = sum(report.bytes for report in reports)
        if total <= limit:
            return deleted
        log("quota: %d bytes over %d, pruning oldest reports" % (total - limit, limit))
        for report in reports:  # oldest first
            if total <= limit:
                break
            if report.prefix in keep:
                continue
            freed = delete_report(report)
            total -= freed
            deleted.append((report.prefix, freed))
            log("quota: deleted whole report %s (%d bytes)" % (report.prefix, freed))
    if deleted:
        prune_status([prefix.rsplit("_", 1)[-1] for prefix, _ in deleted], base, log=log)
    return deleted
