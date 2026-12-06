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

## Publish a release (on the VPS, after the APK is signed and the release is set as Latest)

```bash
python3 deploy/installer/publish_latest.py \
    --apk /root/open-margin-release/open-margin-1.49.3-<commit8>.apk \
    --apk-name open-margin-1.49.3-<commit8>.apk \
    --installer-dir /var/www/open-margin/installer \
    --version-name 1.49.3 --version-code 73 \
    --notes-file notes.json \
    --base-url https://zxyzx.me/open-margin/installer \
    --purge
```

`--apk-name` must be the name of the APK asset on the GitHub Release; the
gate refuses a name that is not attached to the release.

`notes.json` is `{"notes": ["…", …], "notesEn": ["…", …]}`; the client shows at
most five lines.

What it does, in order:

1. hashes the APK and derives `open-margin-<versionName>-<sha8>.apk`;
2. refuses to publish if the manifest already in place has the same or a newer
   `versionCode`. `--allow-downgrade` only lifts that local check: the GitHub
   gate still requires the release to be marked Latest, so a rollback is done
   by restoring the `latest.json.bak-*` backup, not by republishing an older
   release;
3. refuses to publish unless the GitHub Release `v<versionName>` is published,
   not a pre-release, marked Latest, and carries the exact APK being published
   (asset name, size, and digest when GitHub reports one). Nothing is written
   when this gate refuses;
4. copies the APK, repoints the `open-margin-latest.apk` alias in one rename;
5. backs up the old `latest.json` as `latest.json.bak-<timestamp>` and writes
   the new one atomically;
6. `--purge` clears the three public URLs through Cloudflare. It reads
   `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ZONE_ID` from the environment and
   fails without them — a stale cached manifest is the failure this guards
   against, so skipping the purge silently is not an option;
7. reads back what the public sees: the served `latest.json` against the local
   one, `HEAD` `Content-Length` against `size`, and a full download hashed
   against `sha256`.

The gate exists because the release is published in two phases. Phase 1
publishes the GitHub Release as a **pre-release** so the owner can install it
by direct link while every installed app still sees no update. Phase 2, only
after the owner approves, sets the release as Latest and then runs this
script. Publishing `latest.json` while the release is still a pre-release is
exactly the accident the gate makes impossible.

Any mismatch exits non-zero. `--skip-verify` exists for offline runs and the
tests; a real release must not use it. `--skip-github-gate` is the same kind of
offline switch for the release gate; a real release must not use it either.

## Verify the signed APK before publishing

`publish_latest.py` proves the manifest matches the bytes it serves; it does not
know whether those bytes are the right package, version or signer. Run the APK
check first:

```bash
python3 deploy/installer/verify_release_apk.py --apk open-margin-1.49.4-<sha8>.apk
```

Expected package/version come from `android/app/build.gradle.kts`; the signing
certificate must be the permanent release certificate
(`0029505dc7dde6eff220b37e9db8cbe467235dfc9d3a948519f3f5b722c354ad`). The script
rejects a debuggable APK, more than one signer and a failed zipalign check.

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
