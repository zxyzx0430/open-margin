#!/usr/bin/env python3
"""Verify the signed release APK before it is published.

The site updater trusts package name, versionCode and versionName, and Android
refuses an in-place upgrade signed by a different key. Both mistakes are
invisible after upload: a stale versionCode means no installed app is offered
the update, and a different signer fails with
INSTALL_FAILED_UPDATE_INCOMPATIBLE, which cannot be repaired without
uninstalling and losing the local ledger.

Expected package/version values default to android/app/build.gradle.kts, so the
APK cannot silently drift from the source version. The certificate default is
the permanent release key used since v1.49.0.

Usage (build-tools are found through --build-tools, ANDROID_HOME/SDK_ROOT, or
PATH):

    python3 deploy/installer/verify_release_apk.py \
        --apk open-margin-1.49.4-<sha8>.apk

Every mismatch exits non-zero.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Optional, Sequence

REPO_ROOT = Path(__file__).resolve().parents[2]
GRADLE_REL = Path("android/app/build.gradle.kts")

# Permanent release certificate (SHA-256 of the signing certificate, not the
# APK). Every published APK since v1.49.0 must carry this exact digest.
RELEASE_CERT_SHA256 = "0029505dc7dde6eff220b37e9db8cbe467235dfc9d3a948519f3f5b722c354ad"

PACKAGE_RE = re.compile(
    r"(?m)^package: name='([^']+)' versionCode='([^']*)' versionName='([^']*)'"
)
SDK_RE = re.compile(r"(?m)^sdkVersion:'([^']+)'")
TARGET_SDK_RE = re.compile(r"(?m)^targetSdkVersion:'([^']+)'")
CERT_RE = re.compile(
    r"(?m)^Signer #(\d+) certificate SHA-256 digest:\s*([0-9A-Fa-f:]+)\s*$"
)
CERT_DN_RE = re.compile(r"(?m)^Signer #1 certificate DN:\s*(.+?)\s*$")


class VerifyError(RuntimeError):
    """Anything that stops the check before it can judge the APK."""


@dataclass(frozen=True)
class Expectations:
    package: str
    version_code: int
    version_name: str


def sha256_file(path: Path, chunk: int = 1 << 20) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(chunk), b""):
            digest.update(block)
    return digest.hexdigest()


def read_gradle_expectations(path: Path) -> Expectations:
    """Read the single version source; refuse ambiguity instead of guessing."""
    if not path.is_file():
        raise VerifyError(f"Gradle file not found: {path}")
    text = path.read_text(encoding="utf-8")

    def exactly_one(pattern: str, label: str) -> str:
        matches = re.findall(pattern, text, re.MULTILINE)
        if len(matches) != 1:
            raise VerifyError(
                f"{path}: expected exactly one {label}, found {len(matches)}"
            )
        return matches[0]

    version_code = exactly_one(r"^\s*versionCode\s*=\s*(\d+)\s*$", "versionCode")
    version_name = exactly_one(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', "versionName")
    package = exactly_one(r'^\s*applicationId\s*=\s*"([^"]+)"\s*$', "applicationId")
    return Expectations(package=package, version_code=int(version_code), version_name=version_name)


def parse_badging(text: str) -> dict:
    """Parse the fields of ``aapt dump badging`` this release depends on."""
    match = PACKAGE_RE.search(text)
    if not match:
        raise VerifyError("aapt output has no package/version line")
    sdk = SDK_RE.search(text)
    target_sdk = TARGET_SDK_RE.search(text)
    return {
        "package": match.group(1),
        "version_code": match.group(2),
        "version_name": match.group(3),
        "min_sdk": sdk.group(1) if sdk else "",
        "target_sdk": target_sdk.group(1) if target_sdk else "",
        "debuggable": "application-debuggable" in text,
    }


def parse_certificates(text: str) -> tuple[dict, str]:
    """Return {signer number: lowercase SHA-256} and the first signer DN."""
    certificates = {
        int(match.group(1)): match.group(2).replace(":", "").lower()
        for match in CERT_RE.finditer(text)
    }
    dn = CERT_DN_RE.search(text)
    return certificates, dn.group(1) if dn else ""


def tool_command(path: Path) -> list[str]:
    """Batch files need cmd.exe on Windows; executables run directly."""
    if os.name == "nt" and path.suffix.lower() in (".bat", ".cmd"):
        return [os.environ.get("COMSPEC", "cmd.exe"), "/c", str(path)]
    return [str(path)]


def _version_key(path: Path) -> tuple:
    match = re.match(r"(\d+)\.(\d+)\.(\d+)", path.name)
    return tuple(int(part) for part in match.groups()) if match else (0, 0, 0)


def find_build_tools(explicit: Optional[str]) -> Path:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit))
    else:
        for variable in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            root = os.environ.get(variable)
            if not root:
                continue
            build_tools = Path(root) / "build-tools"
            if build_tools.is_dir():
                candidates.extend(sorted(build_tools.iterdir(), key=_version_key, reverse=True))
    for candidate in candidates:
        if (candidate / "aapt").is_file() or (candidate / "aapt.exe").is_file():
            return candidate
    raise VerifyError(
        "Android build-tools not found; pass --build-tools <dir> or set ANDROID_HOME"
    )


def tool_in(directory: Path, name: str) -> Path:
    for candidate in (name, name + ".exe", name + ".bat", name + ".cmd"):
        path = directory / candidate
        if path.is_file():
            return path
    raise VerifyError(f"{name} not found in {directory}")


def _explicit_tool(value: Optional[str], label: str) -> Optional[Path]:
    if not value:
        return None
    path = Path(value)
    if not path.is_file():
        raise VerifyError(f"{label} not found: {path}")
    return path


def _tool_directory(args, tools: Sequence[Optional[Path]]) -> Path:
    if args.build_tools:
        directory = Path(args.build_tools)
        if not directory.is_dir():
            raise VerifyError(f"build-tools directory not found: {directory}")
        return directory
    for tool in tools:
        if tool is not None and tool.parent.is_dir():
            return tool.parent
    return find_build_tools(None)


def resolve_tools(args) -> tuple[Path, Path, Optional[Path]]:
    aapt = _explicit_tool(args.aapt, "aapt")
    apksigner = _explicit_tool(args.apksigner, "apksigner")
    zipalign = _explicit_tool(args.zipalign, "zipalign")
    if args.no_zipalign:
        zipalign = None

    # zipalign is part of the release gate: resolve it independently of the
    # other two tools, and fail when it is missing instead of silently
    # reporting verify=OK without the alignment check.
    needs_directory = (
        aapt is None
        or apksigner is None
        or (zipalign is None and not args.no_zipalign)
    )
    if needs_directory:
        directory = _tool_directory(args, (aapt, apksigner, zipalign))
        aapt = aapt or tool_in(directory, "aapt")
        apksigner = apksigner or tool_in(directory, "apksigner")
        if zipalign is None and not args.no_zipalign:
            zipalign = tool_in(directory, "zipalign")
    return aapt, apksigner, zipalign


def _tail(text: str, limit: int = 500) -> str:
    text = (text or "").strip().replace("\r", "")
    return text[-limit:] if text else "(no output)"


def check_apk(
    apk: Path,
    expectations: Expectations,
    expected_cert: str,
    aapt: Path,
    apksigner: Path,
    zipalign: Optional[Path] = None,
    runner: Optional[Callable] = None,
) -> tuple[list[str], dict]:
    """Return (problems, info); an empty problem list means the APK is usable."""
    if not apk.is_file():
        raise VerifyError(f"APK not found: {apk}")
    # Resolve at call time so tests (and future callers) can inject a runner.
    runner = runner or subprocess.run
    problems: list[str] = []
    info = {"sha256": sha256_file(apk), "size": apk.stat().st_size}

    badging = runner(
        tool_command(aapt) + ["dump", "badging", str(apk)],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if badging.returncode != 0:
        problems.append(
            f"aapt dump badging failed (exit {badging.returncode}): {_tail(badging.stderr)}"
        )
    else:
        try:
            parsed = parse_badging(badging.stdout)
        except VerifyError as error:
            problems.append(str(error))
        else:
            info.update(parsed)
            if parsed["package"] != expectations.package:
                problems.append(
                    f"package is {parsed['package']!r}, expected {expectations.package!r}"
                )
            if parsed["version_code"] != str(expectations.version_code):
                problems.append(
                    f"versionCode is {parsed['version_code']!r}, "
                    f"expected {expectations.version_code}"
                )
            if parsed["version_name"] != expectations.version_name:
                problems.append(
                    f"versionName is {parsed['version_name']!r}, "
                    f"expected {expectations.version_name!r}"
                )
            if parsed["debuggable"]:
                problems.append("APK is debuggable; a release update must not be")

    signed = runner(
        tool_command(apksigner) + ["verify", "--print-certs", str(apk)],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    expected_digest = expected_cert.replace(":", "").lower()
    if signed.returncode != 0:
        problems.append(
            f"apksigner verify failed (exit {signed.returncode}): {_tail(signed.stderr)}"
        )
    else:
        certificates, dn = parse_certificates(signed.stdout)
        info["signer_dn"] = dn
        if not certificates:
            problems.append("apksigner printed no certificate SHA-256 digest")
        elif len(certificates) != 1:
            problems.append(
                f"expected one signer, found {len(certificates)} "
                f"(signer numbers {sorted(certificates)})"
            )
        elif expected_digest not in certificates.values():
            problems.append(
                f"signer SHA-256 is {next(iter(certificates.values()))}, "
                f"expected {expected_digest}"
            )

    if zipalign is not None:
        aligned = runner(
            tool_command(zipalign) + ["-c", "-v", "4", str(apk)],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if aligned.returncode != 0:
            problems.append(
                f"zipalign check failed (exit {aligned.returncode}): {_tail(aligned.stdout)}"
            )
    return problems, info


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--apk", required=True)
    parser.add_argument(
        "--gradle",
        default=str(REPO_ROOT / GRADLE_REL),
        help="source of the expected package/version (default: android/app/build.gradle.kts)",
    )
    parser.add_argument("--build-tools", help="Android build-tools directory")
    parser.add_argument("--aapt", help="explicit aapt path")
    parser.add_argument("--apksigner", help="explicit apksigner path")
    parser.add_argument("--zipalign", help="explicit zipalign path")
    parser.add_argument("--no-zipalign", action="store_true", help="skip the alignment check")
    parser.add_argument("--expected-version-code", type=int)
    parser.add_argument("--expected-version-name")
    parser.add_argument("--expected-package")
    parser.add_argument(
        "--expected-cert-sha256",
        default=RELEASE_CERT_SHA256,
        help="signing certificate SHA-256 (not the APK hash)",
    )
    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        gradle = read_gradle_expectations(Path(args.gradle))
        expectations = Expectations(
            package=args.expected_package or gradle.package,
            version_code=args.expected_version_code or gradle.version_code,
            version_name=args.expected_version_name or gradle.version_name,
        )
        aapt, apksigner, zipalign = resolve_tools(args)
        apk = Path(args.apk)
        problems, info = check_apk(
            apk,
            expectations,
            args.expected_cert_sha256,
            aapt,
            apksigner,
            zipalign,
        )
    except VerifyError as error:
        print(f"error={error}", file=sys.stderr)
        return 1

    print(f"apk={apk}")
    print(f"size={info.get('size')} sha256={info.get('sha256')}")
    if info.get("package"):
        print(
            f"package={info['package']} versionCode={info['version_code']} "
            f"versionName={info['version_name']} "
            f"minSdk={info.get('min_sdk')} targetSdk={info.get('target_sdk')}"
        )
    if info.get("signer_dn"):
        print(f"signer_dn={info['signer_dn']}")
    print("zipalign=" + ("checked" if zipalign is not None else "skipped"))
    if problems:
        for problem in problems:
            print(f"verify_problem={problem}", file=sys.stderr)
        return 1
    print(
        "verify=OK "
        f"versionCode={expectations.version_code} "
        f"versionName={expectations.version_name} "
        f"cert_sha256={args.expected_cert_sha256.replace(':', '').lower()}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
