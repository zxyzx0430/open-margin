#!/usr/bin/env python3
"""Notify Orca when a new Open Margin feedback submission lands.

Run by systemd path unit on directory change. Reads the webhook URL from
/etc/open-margin-feedback/webhook.url; without it, exits quietly.
Sends only metadata (no log text, no contact, no screenshots).

Handles both report layouts: one directory per report (1.49.2+) and the
legacy flat ``<prefix>.meta.json`` files.
"""
import json
import os
import sys
import urllib.request

import feedback_store

DATA_DIR = os.environ.get("FEEDBACK_DATA_DIR", feedback_store.EXPECTED_DIR)
URL_FILE = "/etc/open-margin-feedback/webhook.url"
STATE_FILE = "/opt/open-margin-feedback/notify-seen.json"
FIELDS = (
    "feedback_id",
    "submitted_at",
    "app_version",
    "version_code",
    "device_model",
    "android_version",
    "description",
)


def load_seen():
    try:
        with open(STATE_FILE, encoding="utf-8") as f:
            return set(json.load(f).get("seen", []))
    except Exception:
        return set()


def save_seen(seen):
    tmp = STATE_FILE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump({"seen": sorted(seen)[-1000:]}, f)
    os.replace(tmp, STATE_FILE)


def pending_metas():
    """Yield (feedback_id, meta) for every report whose id has not been sent."""
    seen = load_seen()
    for report in feedback_store.list_reports(DATA_DIR):
        if report.kind == "dir":
            meta_path = os.path.join(report.path, feedback_store.META_NAME)
        else:
            meta_path = os.path.join(report.path, report.prefix + ".meta.json")
        if not os.path.isfile(meta_path):
            continue
        meta = feedback_store.read_meta(meta_path)
        feedback_id = meta.get("feedback_id") or report.prefix.rsplit("_", 1)[-1]
        if feedback_id in seen:
            continue
        yield feedback_id, meta


def main():
    try:
        with open(URL_FILE, encoding="utf-8") as f:
            url = f.read().strip()
    except Exception:
        return 0
    if not url.startswith("https://") and not url.startswith("http://"):
        return 0

    seen = load_seen()
    changed = False
    for feedback_id, meta in pending_metas():
        payload = {k: meta.get(k) for k in FIELDS}
        payload["source"] = "open-margin-feedback"
        req = urllib.request.Request(
            url,
            data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=5) as resp:
                ok = 200 <= resp.status < 300
        except Exception as exc:
            print("notify failed %s: %s" % (feedback_id, exc), file=sys.stderr)
            continue
        if ok:
            seen.add(feedback_id)
            changed = True
    if changed:
        save_seen(seen)
    return 0


if __name__ == "__main__":
    sys.exit(main())
