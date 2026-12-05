# Feedback receiver (self-hosted)

The endpoint the app posts diagnostic feedback to:
`POST https://zxyzx.me/open-margin/feedback/upload`.

This directory is the source of truth for what runs on the VPS in
`/opt/open-margin-feedback/`. Files are copied there verbatim, so
`sha256sum` of a file here and its deployed copy must match.

## Files

| file | role |
|------|------|
| `server.py` | HTTP receiver on `127.0.0.1:18791`, systemd `open-margin-feedback.service` |
| `feedback_store.py` | report layout, quota sweep, status bookkeeping |
| `cleanup_feedback.py` | 7-day retention, run daily by `om-feedback-cleanup.timer` |
| `notify.py` | posts new-report metadata to the Orca webhook (path unit) |
| `nginx-feedback.conf.example` | the nginx `location` + the 413 answer |
| `systemd/*.example` | the four units and the timer |
| `test_feedback_server.py` | stdlib `unittest`, no third-party packages |

## Storage layout

One directory per report:

```
/var/lib/open-margin-feedback/<prefix>/
    report.txt        header lines + diagnostic log
    meta.json         feedback_id, versions, device, attachments[{name,bytes,sha256}]
    shots/<name>      uploaded screenshots, names sanitised to a bare file name
```

Reports written before 1.49.2 are two flat files (`<prefix>.txt` +
`<prefix>.meta.json`). `feedback_store.list_reports()` returns both layouts as
one report each, so retention and quota always delete a report whole. The old
files are **not** migrated.

`.upload-heartbeat` is replaced on every successful upload: with one directory
per report the parent directory's mtime no longer changes, and systemd's
`PathModified=` in `open-margin-feedback-notify.path` needs it to fire.
`.store.lock` and `processing-status.json*` are bookkeeping and are never
counted as reports.

## Request formats

* `application/json` — what shipped clients up to 1.49.1 send. Kept forever.
* `multipart/form-data` — 1.49.2+. Field `payload` holds the same JSON as
  before; each screenshot is a part under field name `shots`.

Responses: `200 {"ok":true,"feedback_id":"FB-MMDD-XXXX"}`; `400` for bad input;
`413 {"ok":false,"error":"payload_too_large"}` for a body over the limit;
`415` for an unknown content type; `429` over 10 requests / 10 minutes per IP;
`507` if the report cannot be written.

## Limits and quota

| knob | default | meaning |
|------|---------|---------|
| `FEEDBACK_MAX_BODY_BYTES` | 8 MiB | request body cap; nginx caps at the same 8 MiB |
| `FEEDBACK_QUOTA_BYTES` | 512 MiB | total size of stored reports allowed |
| `FEEDBACK_QUOTA_LOW_BYTES` | 256 MiB | the quota used when free disk is short |
| `FEEDBACK_LOW_SPACE_BYTES` | 2 GiB | free-space threshold that selects the low quota |
| `FEEDBACK_DATA_DIR` | `/var/lib/open-margin-feedback` | storage root |
| `FEEDBACK_RETENTION_DAYS` | 7 | retention used by `cleanup_feedback.py` |

After each stored report `enforce_quota()` deletes the **oldest whole reports**
until the store fits the current quota, never the report just written. Free
space is read with `shutil.disk_usage()` on every upload.

## Deploy

```sh
install -m 0755 server.py feedback_store.py cleanup_feedback.py notify.py \
    /opt/open-margin-feedback/
systemctl restart open-margin-feedback
cp systemd/*.example /etc/systemd/system/   # drop the .example suffix
systemctl daemon-reload
systemctl restart om-feedback-cleanup.timer open-margin-feedback-notify.path
```

Then paste `nginx-feedback.conf.example` into the HTTPS `server {}` block,
`nginx -t && systemctl reload nginx`.

Verify the deployed copy matches this directory:

```sh
for f in server.py feedback_store.py cleanup_feedback.py notify.py; do
  sha256sum /opt/open-margin-feedback/$f
done
sha256sum deploy/feedback-server/*.py
```

## Tests

```sh
cd deploy/feedback-server && python -m unittest discover -p 'test_*.py' -v
```

The backend CI job also runs them on every push that touches `deploy/**`.
