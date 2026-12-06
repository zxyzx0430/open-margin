#!/usr/bin/env python3
"""Publish the self-hosted update manifest for the Android app.

Why this exists
---------------
Until 1.49.2 `latest.json` was edited by hand on the VPS. 1.49.2 shipped with
the manifest still pointing at 1.49.0 (versionCode 71), so every installed app
reported "no update" for a release that was already published. The five fields
a client trusts -- channel, versionCode, versionName, apkUrl, size, sha256 --
must be derived from the signed APK that is actually being served, never typed.

Usage (on the VPS; nothing secret on the command line):

    python3 deploy/installer/publish_latest.py \
        --apk /root/open-margin-release/open-margin-1.49.3-<commit8>.apk \
        --apk-name open-margin-1.49.3-<commit8>.apk \
        --installer-dir /var/www/open-margin/installer \
        --version-name 1.49.3 --version-code 73 \
        --notes-file notes.json \
        --base-url https://zxyzx.me/open-margin/installer \
        --purge

`--purge` reads CLOUDFLARE_API_TOKEN and CLOUDFLARE_ZONE_ID from the
environment and fails loudly when either is missing, instead of writing a
manifest Cloudflare will keep serving the old copy of.

A publish is refused unless the GitHub Release `v<versionName>` is already
published, not a pre-release, marked Latest, and carries the exact APK being
published (name, size, and digest when GitHub reports one). That is the
two-phase release rule: phase 1 publishes the release as a pre-release so the
owner can install it by direct link without every phone being told an update
exists; phase 2, only after the owner approves, sets it as Latest and runs
this script.

Re-verify a published release without writing anything:

    python3 deploy/installer/publish_latest.py --verify-only \
        --installer-dir /var/www/open-margin/installer \
        --base-url https://zxyzx.me/open-margin/installer

`--skip-verify` exists for offline runs and tests; a real release must not use
it. `--skip-github-gate` is the same kind of switch for the GitHub Release
gate; a real release must not use it either.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

CHANNEL = "stable"
MANIFEST_NAME = "latest.json"
ALIAS_NAME = "open-margin-latest.apk"
MAX_NOTES = 5  # SiteUpdatePolicy.MAX_NOTES; the client ignores the rest.
USER_AGENT = "open-margin-release/1"
GITHUB_API = "https://api.github.com"
DEFAULT_GITHUB_REPO = "zxyzx0430/open-margin"


class PublishError(RuntimeError):
    """Anything that should stop the publish before or after writing."""


# --------------------------------------------------------------------------- #
# Pure helpers
# --------------------------------------------------------------------------- #


def sha256_file(path: Path, chunk: int = 1 << 20) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(chunk), b""):
            digest.update(block)
    return digest.hexdigest()


def apk_name(version_name: str, sha256: str) -> str:
    """Immutable APK name: version plus the first 8 hex of its own hash."""
    return f"open-margin-{version_name}-{sha256[:8]}.apk"


def validate_release(version_name: str, version_code: int, base_url: str, notes: list, notes_en: list) -> None:
    """Rules copied from SiteUpdatePolicy: a manifest that breaks one is dropped
    by the client without an error dialog, so the publish must fail here."""
    if not version_name.strip():
        raise PublishError("version name is empty")
    if version_code <= 0:
        raise PublishError(f"version code must be positive, got {version_code}")
    lowered = version_name.lower()
    if "-rc" in lowered or "rc." in lowered:
        raise PublishError(f"{version_name}: release candidates are never served as stable")
    if any(ch.isspace() for ch in version_name):
        raise PublishError(f"{version_name}: version name must not contain whitespace")
    if not base_url.startswith("https://"):
        raise PublishError(f"{base_url}: the client only trusts https URLs")
    if base_url.endswith("/"):
        raise PublishError(f"{base_url}: drop the trailing slash")
    if not 1 <= len(notes) <= MAX_NOTES:
        raise PublishError(f"notes must hold 1..{MAX_NOTES} lines, got {len(notes)}")
    if notes_en and not 1 <= len(notes_en) <= MAX_NOTES:
        raise PublishError(f"notesEn must hold 1..{MAX_NOTES} lines, got {len(notes_en)}")
    if any(not line.strip() for line in notes):
        raise PublishError("notes must not contain empty lines")


def build_manifest(
    *,
    version_name: str,
    version_code: int,
    base_url: str,
    apk_file_name: str,
    size: int,
    sha256: str,
    published_at: str,
    notes: list,
    notes_en: list,
) -> dict:
    manifest = {
        "channel": CHANNEL,
        "versionCode": version_code,
        "versionName": version_name,
        "apkUrl": f"{base_url}/{apk_file_name}",
        "size": size,
        "sha256": sha256,
        "publishedAt": published_at,
        "notes": notes,
    }
    if notes_en:
        manifest["notesEn"] = notes_en
    return manifest


def check_manifest_against_apk(manifest: dict, apk: Path) -> list:
    """Compare every field the client trusts with the file on disk."""
    problems = []
    if manifest.get("channel") != CHANNEL:
        problems.append(f"channel is {manifest.get('channel')!r}, expected {CHANNEL!r}")
    int_code = manifest.get("versionCode")
    if not isinstance(int_code, int) or int_code <= 0:
        problems.append(f"versionCode is {int_code!r}, expected a positive integer")
    if not str(manifest.get("versionName", "")).strip():
        problems.append("versionName is empty")
    apk_url = str(manifest.get("apkUrl", ""))
    if not apk_url.startswith("https://") or not apk_url.endswith(".apk"):
        problems.append(f"apkUrl is {apk_url!r}")
    if not apk.exists():
        problems.append(f"APK missing: {apk}")
        return problems
    actual_size = apk.stat().st_size
    if manifest.get("size") != actual_size:
        problems.append(f"size is {manifest.get('size')!r}, file has {actual_size}")
    actual_sha = sha256_file(apk)
    if manifest.get("sha256") != actual_sha:
        problems.append(f"sha256 is {str(manifest.get('sha256'))[:12]}…, file has {actual_sha[:12]}…")
    return problems


# --------------------------------------------------------------------------- #
# Filesystem steps
# --------------------------------------------------------------------------- #


def write_manifest(installer_dir: Path, manifest: dict) -> Path:
    """Atomic write, with the previous manifest kept next to it."""
    target = installer_dir / MANIFEST_NAME
    if target.exists():
        backup = installer_dir / f"{MANIFEST_NAME}.bak-{time.strftime('%Y%m%d-%H%M%S')}"
        shutil.copy2(target, backup)
    tmp = installer_dir / f".{MANIFEST_NAME}.tmp-{os.getpid()}"
    tmp.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(tmp, target)
    return target


def point_alias(installer_dir: Path, apk_file_name: str) -> Path:
    """Repoint open-margin-latest.apk at the new APK in one rename.

    A relative symlink is what the VPS serves. Where the process may not create
    one (Windows without Developer Mode), a same-directory hard link is the
    same thing to nginx: identical bytes, no second copy on disk.
    """
    alias = installer_dir / ALIAS_NAME
    tmp = installer_dir / f".{ALIAS_NAME}.tmp-{os.getpid()}"
    if tmp.exists() or tmp.is_symlink():
        tmp.unlink()
    try:
        os.symlink(apk_file_name, tmp)
    except OSError:
        os.link(installer_dir / apk_file_name, tmp)
    os.replace(tmp, alias)
    return alias


def install_apk(apk: Path, installer_dir: Path, apk_file_name: str) -> Path:
    dest = installer_dir / apk_file_name
    if dest.exists() and dest.stat().st_size == apk.stat().st_size and sha256_file(dest) == sha256_file(apk):
        return dest
    tmp = installer_dir / f".{apk_file_name}.tmp-{os.getpid()}"
    shutil.copy2(apk, tmp)
    os.replace(tmp, dest)
    return dest


# --------------------------------------------------------------------------- #
# Network steps
# --------------------------------------------------------------------------- #


def _request(url: str, method: str = "GET"):
    request = urllib.request.Request(url, method=method, headers={"User-Agent": USER_AGENT})
    return urllib.request.urlopen(request, timeout=60)


def http_get_json(url: str) -> dict:
    with _request(url) as response:
        if response.status != 200:
            raise PublishError(f"{url}: HTTP {response.status}")
        return json.loads(response.read().decode("utf-8"))


def http_head(url: str):
    try:
        with _request(url, method="HEAD") as response:
            return response.status, dict(response.headers)
    except urllib.error.HTTPError as error:
        return error.code, dict(error.headers or {})


def http_sha256(url: str):
    digest = hashlib.sha256()
    total = 0
    with _request(url) as response:
        if response.status != 200:
            raise PublishError(f"{url}: HTTP {response.status}")
        for block in iter(lambda: response.read(1 << 20), b""):
            digest.update(block)
            total += len(block)
    return total, digest.hexdigest()


# --------------------------------------------------------------------------- #
# GitHub Release gate
# --------------------------------------------------------------------------- #


def _github_get(url: str, token: str = ""):
    """GET a GitHub API URL; a 404 is returned as None, everything else fails."""
    headers = {"User-Agent": USER_AGENT, "Accept": "application/vnd.github+json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise PublishError(f"{url}: HTTP {error.code}") from error
    except urllib.error.URLError as error:
        raise PublishError(f"{url}: {error.reason}") from error


def fetch_release_state(repo: str, tag: str, token: str = "") -> dict:
    """Read the GitHub Release facts the publish gate depends on.

    Two calls: the release behind ``tag`` and the release GitHub currently
    marks as Latest. A 404 for either is data, not an error -- it means "no
    such release" or "no stable release yet".
    """
    release = _github_get(f"{GITHUB_API}/repos/{repo}/releases/tags/{tag}", token)
    latest = _github_get(f"{GITHUB_API}/repos/{repo}/releases/latest", token)
    latest_tag = (latest or {}).get("tag_name")
    if release is None:
        return {
            "tag": tag,
            "found": False,
            "draft": False,
            "prerelease": False,
            "latest_tag": latest_tag,
            "assets": [],
        }
    assets = [
        {"name": asset.get("name"), "size": asset.get("size"), "digest": asset.get("digest")}
        for asset in release.get("assets") or []
        if isinstance(asset, dict)
    ]
    return {
        "tag": tag,
        "found": True,
        "draft": bool(release.get("draft")),
        "prerelease": bool(release.get("prerelease")),
        "latest_tag": latest_tag,
        "assets": assets,
    }


def check_release_gate(
    state: dict,
    *,
    tag: str,
    expected_asset: str,
    expected_size: int,
    expected_sha256: str,
) -> list:
    """Problems that forbid publishing the manifest; an empty list allows it.

    Phase 1 publishes the release as a pre-release on purpose. Pushing
    latest.json while it still is one would offer every installed phone an
    unapproved build, so the gate demands a published, non-prerelease,
    Latest release carrying the exact APK being published.
    """
    problems = []
    if not state.get("found"):
        return [f"GitHub Release {tag} not found (create it as a pre-release first)"]
    if state.get("draft"):
        problems.append(f"GitHub Release {tag} is still a draft")
    if state.get("prerelease"):
        problems.append(
            f"GitHub Release {tag} is still marked pre-release; publish latest.json "
            "only after the owner approves and the release is set as Latest"
        )
    if not state.get("draft") and not state.get("prerelease"):
        latest_tag = state.get("latest_tag")
        if latest_tag != tag:
            problems.append(
                f"GitHub Release {tag} is not marked Latest "
                f"(GitHub's latest stable release is {latest_tag!r})"
            )

    assets = {asset.get("name"): asset for asset in state.get("assets") or []}
    asset = assets.get(expected_asset)
    if asset is None:
        names = ", ".join(sorted(str(name) for name in assets)) or "none"
        problems.append(
            f"GitHub Release {tag} has no asset named {expected_asset!r} "
            f"(assets: {names}); upload the signed APK to the release first"
        )
    else:
        size = asset.get("size")
        if isinstance(size, int) and size != expected_size:
            problems.append(
                f"release asset {expected_asset} is {size} bytes, "
                f"the APK to publish is {expected_size}"
            )
        digest = asset.get("digest")
        if isinstance(digest, str) and digest.lower().startswith("sha256:"):
            asset_sha = digest.split(":", 1)[1].strip().lower()
            if asset_sha != expected_sha256.strip().lower():
                problems.append(
                    f"release asset {expected_asset} has sha256 {asset_sha[:12]}…, "
                    f"the APK to publish has {expected_sha256[:12]}…"
                )
    return problems


def verify_published(manifest: dict, base_url: str, download: bool) -> list:
    """Read back what the public sees; every mismatch is a problem string."""
    problems = []
    served = http_get_json(f"{base_url}/{MANIFEST_NAME}")
    for key in ("channel", "versionCode", "versionName", "apkUrl", "size", "sha256"):
        if served.get(key) != manifest.get(key):
            problems.append(f"served {key}={served.get(key)!r}, published {manifest.get(key)!r}")

    status, headers = http_head(manifest["apkUrl"])
    if status != 200:
        problems.append(f"HEAD {manifest['apkUrl']} -> HTTP {status}")
    else:
        length = headers.get("Content-Length") or headers.get("content-length")
        if length is not None and int(length) != manifest["size"]:
            problems.append(f"Content-Length {length} != size {manifest['size']}")

    if download:
        total, digest = http_sha256(manifest["apkUrl"])
        if total != manifest["size"]:
            problems.append(f"downloaded {total} bytes, manifest says {manifest['size']}")
        if digest != manifest["sha256"]:
            problems.append(f"downloaded sha256 {digest[:12]}… != manifest {manifest['sha256'][:12]}…")
    return problems


def cloudflare_credentials() -> tuple:
    token = os.environ.get("CLOUDFLARE_API_TOKEN")
    zone = os.environ.get("CLOUDFLARE_ZONE_ID")
    if not token or not zone:
        raise PublishError("--purge needs CLOUDFLARE_API_TOKEN and CLOUDFLARE_ZONE_ID in the environment")
    return token, zone


def purge_cloudflare(urls: list) -> None:
    token, zone = cloudflare_credentials()
    body = json.dumps({"files": urls}).encode("utf-8")
    request = urllib.request.Request(
        f"https://api.cloudflare.com/client/v4/zones/{zone}/purge_cache",
        data=body,
        method="POST",
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
            "User-Agent": USER_AGENT,
        },
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        payload = json.loads(response.read().decode("utf-8"))
    if not payload.get("success"):
        raise PublishError(f"Cloudflare purge failed: {payload.get('errors')}")


# --------------------------------------------------------------------------- #
# Modes
# --------------------------------------------------------------------------- #


def load_notes(path: Path):
    data = json.loads(path.read_text(encoding="utf-8"))
    notes = data.get("notes") or []
    notes_en = data.get("notesEn") or []
    if not isinstance(notes, list) or not all(isinstance(line, str) for line in notes):
        raise PublishError(f"{path}: notes must be a list of strings")
    if not isinstance(notes_en, list) or not all(isinstance(line, str) for line in notes_en):
        raise PublishError(f"{path}: notesEn must be a list of strings")
    return notes, notes_en


def publish(args) -> int:
    apk = Path(args.apk)
    installer_dir = Path(args.installer_dir)
    if not apk.is_file():
        raise PublishError(f"APK not found: {apk}")
    if not installer_dir.is_dir():
        raise PublishError(f"installer dir not found: {installer_dir}")

    notes, notes_en = load_notes(Path(args.notes_file))
    validate_release(args.version_name, args.version_code, args.base_url, notes, notes_en)

    size = apk.stat().st_size
    sha256 = sha256_file(apk)
    apk_file_name = args.apk_name or apk_name(args.version_name, sha256)
    manifest = build_manifest(
        version_name=args.version_name,
        version_code=args.version_code,
        base_url=args.base_url,
        apk_file_name=apk_file_name,
        size=size,
        sha256=sha256,
        published_at=args.published_at or time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        notes=notes,
        notes_en=notes_en,
    )
    problems = check_manifest_against_apk(manifest, apk)
    if problems:
        raise PublishError("manifest does not match the APK: " + "; ".join(problems))

    current = installer_dir / MANIFEST_NAME
    if current.exists() and not args.allow_downgrade:
        try:
            previous = json.loads(current.read_text(encoding="utf-8"))
        except ValueError as error:
            raise PublishError(f"{current} is not valid JSON: {error}")
        previous_code = previous.get("versionCode")
        if isinstance(previous_code, int) and previous_code >= args.version_code:
            raise PublishError(
                f"published manifest is already versionCode {previous_code} "
                f"(new: {args.version_code}); pass --allow-downgrade to replace it"
            )

    # The gate and the purge credentials are checked before anything is
    # written: a refused publish must leave the installer directory as it was.
    if args.purge:
        cloudflare_credentials()
    gate_tag = args.github_tag or f"v{args.version_name}"
    if args.skip_github_gate:
        print("github_release=SKIPPED (offline run; not valid for a release)")
    else:
        state = fetch_release_state(
            args.github_repo, gate_tag, token=os.environ.get("GITHUB_TOKEN", "")
        )
        gate_problems = check_release_gate(
            state,
            tag=gate_tag,
            expected_asset=apk_file_name,
            expected_size=size,
            expected_sha256=sha256,
        )
        if gate_problems:
            raise PublishError(
                "GitHub Release gate refused the publish: "
                + "; ".join(gate_problems)
                + ". Keep the release as pre-release until the owner approves, then "
                "set it as Latest and rerun the same command."
            )
        print(
            f"github_release=OK tag={gate_tag} prerelease=false latest=true "
            f"asset={apk_file_name}"
        )

    installed = install_apk(apk, installer_dir, apk_file_name)
    if sha256_file(installed) != sha256:
        raise PublishError(f"{installed}: copy does not hash to {sha256}")
    point_alias(installer_dir, apk_file_name)
    target = write_manifest(installer_dir, manifest)

    print(f"apk={installed}")
    print(f"alias={ALIAS_NAME} -> {apk_file_name}")
    print(f"manifest={target}")
    print(f"versionCode={manifest['versionCode']} versionName={manifest['versionName']} size={size}")
    print(f"sha256={sha256}")

    if args.purge:
        urls = [
            f"{args.base_url}/{MANIFEST_NAME}",
            f"{args.base_url}/{apk_file_name}",
            f"{args.base_url}/{ALIAS_NAME}",
        ]
        purge_cloudflare(urls)
        print(f"purged={len(urls)} urls")

    if args.skip_verify:
        print("verify=SKIPPED (offline run; not valid for a release)")
        return 0

    problems = verify_published(manifest, args.base_url, download=not args.no_download)
    if problems:
        for problem in problems:
            print(f"verify_problem={problem}", file=sys.stderr)
        return 1
    print("verify=OK (manifest, HEAD size, downloaded sha256)")
    return 0


def verify_only(args) -> int:
    installer_dir = Path(args.installer_dir)
    manifest_path = installer_dir / MANIFEST_NAME
    if not manifest_path.exists():
        raise PublishError(f"manifest not found: {manifest_path}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    apk_file_name = str(manifest.get("apkUrl", "")).rsplit("/", 1)[-1]
    apk = installer_dir / apk_file_name
    problems = check_manifest_against_apk(manifest, apk)

    alias = installer_dir / ALIAS_NAME
    if alias.exists() and apk.exists() and not os.path.samefile(alias, apk):
        problems.append(f"{ALIAS_NAME} is not the APK the manifest names ({apk_file_name})")

    if not args.skip_verify:
        problems.extend(verify_published(manifest, args.base_url, download=not args.no_download))

    if problems:
        for problem in problems:
            print(f"verify_problem={problem}")
        return 1
    print(f"verify=OK versionCode={manifest.get('versionCode')} versionName={manifest.get('versionName')}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--installer-dir", required=True)
    parser.add_argument("--base-url", required=True, help="public https prefix, no trailing slash")
    parser.add_argument("--verify-only", action="store_true", help="check what is installed, write nothing")
    parser.add_argument("--apk")
    parser.add_argument("--apk-name", help="override the derived open-margin-<version>-<sha8>.apk")
    parser.add_argument("--version-name")
    parser.add_argument("--version-code", type=int)
    parser.add_argument("--notes-file")
    parser.add_argument("--published-at", help="ISO-8601; defaults to now")
    parser.add_argument("--allow-downgrade", action="store_true")
    parser.add_argument(
        "--github-repo",
        default=DEFAULT_GITHUB_REPO,
        help=f"owner/repo whose GitHub Release gates the publish (default: {DEFAULT_GITHUB_REPO})",
    )
    parser.add_argument("--github-tag", help="release tag; defaults to v<version-name>")
    parser.add_argument(
        "--skip-github-gate",
        action="store_true",
        help="offline/test runs only: do not check the GitHub Release state",
    )
    parser.add_argument("--purge", action="store_true", help="purge manifest, APK and alias through Cloudflare")
    parser.add_argument("--skip-verify", action="store_true", help="offline: no HTTP read-back")
    parser.add_argument("--no-download", action="store_true", help="skip downloading the APK to hash it")
    return parser


def main(argv=None) -> int:
    args = build_parser().parse_args(argv)
    try:
        if args.verify_only:
            return verify_only(args)
        missing = [flag for flag in ("apk", "version_name", "version_code", "notes_file") if not getattr(args, flag)]
        if missing:
            raise PublishError("missing for publish: " + ", ".join(missing))
        return publish(args)
    except PublishError as error:
        print(f"error={error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
