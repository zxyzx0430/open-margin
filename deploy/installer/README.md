# Android update manifest (`installer/latest.json`)

The file the app's in-place updater reads:
`https://zxyzx.me/open-margin/installer/latest.json`.
It is a plain static file on the VPS; there is no server code behind it, which
is exactly why 1.49.2 shipped with the manifest still pointing at 1.49.0
(versionCode 71) while 1.49.2 was already on GitHub: the file was edited by
hand and the step was missed. The app then told every user "no update" for a
release that was out.

`publish_latest.py` makes the five fields a client trusts impossible to type:
`versionCode`, `versionName`, `size`, `sha256` and `apkUrl` come from the signed
APK that is actually copied into the directory.

## Files

| file | role |
|------|------|
| `publish_latest.py` | write `latest.json`, copy the APK, repoint `open-margin-latest.apk`, purge Cloudflare, read the result back |
| `test_publish_latest.py` | stdlib `unittest`, no third-party packages |

## Publish a release (on the VPS, after the APK is signed)

```bash
python3 deploy/installer/publish_latest.py \
    --apk /root/open-margin-release/open-margin-1.49.3-<sha8>.apk \
    --installer-dir /var/www/open-margin/installer \
    --version-name 1.49.3 --version-code 73 \
    --notes-file notes.json \
    --base-url https://zxyzx.me/open-margin/installer \
    --purge
```

`notes.json` is `{"notes": ["…", …], "notesEn": ["…", …]}`; the client shows at
most five lines.

What it does, in order:

1. hashes the APK and derives `open-margin-<versionName>-<sha8>.apk`;
2. refuses to publish if the manifest already in place has the same or a newer
   `versionCode` (pass `--allow-downgrade` only for a deliberate rollback);
3. copies the APK, repoints the `open-margin-latest.apk` alias in one rename;
4. backs up the old `latest.json` as `latest.json.bak-<timestamp>` and writes
   the new one atomically;
5. `--purge` clears the three public URLs through Cloudflare. It reads
   `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ZONE_ID` from the environment and
   fails without them — a stale cached manifest is the failure this guards
   against, so skipping the purge silently is not an option;
6. reads back what the public sees: the served `latest.json` against the local
   one, `HEAD` `Content-Length` against `size`, and a full download hashed
   against `sha256`.

Any mismatch exits non-zero. `--skip-verify` exists for offline runs and the
tests; a real release must not use it.

## Check a published release

```bash
python3 deploy/installer/publish_latest.py --verify-only \
    --installer-dir /var/www/open-margin/installer \
    --base-url https://zxyzx.me/open-margin/installer
```

It re-reads `latest.json`, hashes the APK it names, compares the alias, and
(when online) repeats the public read-back above. Add `--skip-verify` to check
only what is on disk.

## Tests

```bash
cd deploy/installer && python -m unittest discover -p 'test_*.py' -v
```

`backend-tests.yml` runs the same command from CI.
