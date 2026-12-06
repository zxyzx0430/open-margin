#!/usr/bin/env python3
"""Fail when backend runtime files are missing from a release manifest.

``backend/`` is the source of truth. A runtime file is everything
``deploy/windows/setup/lib/ReleaseIdentity.ps1`` hashes into the release
revision: ``Dockerfile``, ``requirements.txt`` and any ``*.py`` / ``*.js`` /
``*.html`` whose name does not start with ``test``, ``conftest`` or ``e2e_``.

Two explicit manifests must match that set exactly:

* ``deploy/windows/setup/installer/OpenMargin.iss`` packages the Windows
  install directory. A runtime module missing here changes the revision hash
  but is not installed, so the installer fails its own revision check and the
  container imports a module that is not on disk.
* ``backend/Dockerfile`` copies the container payload. A module missing here
  is absent from the image even though it sits in the Windows install
  directory, so the first request that imports it fails with ImportError.

The lists are intentionally explicit: a wildcard would silently change the
release revision when a new file appears, so the parsers reject one instead of
guessing. Run from anywhere:

    python scripts/check_backend_packaging.py

Exit code 0 means both manifests match ``backend/`` exactly.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

INSTALLER_REL = Path("deploy/windows/setup/installer/OpenMargin.iss")
DOCKERFILE_REL = Path("backend/Dockerfile")
RELEASE_IDENTITY_REL = Path("deploy/windows/setup/lib/ReleaseIdentity.ps1")

# Keep these two expressions byte-for-byte in step with ReleaseIdentity.ps1:
# they decide which backend files change the release revision.
RUNTIME_INCLUDE_RE = re.compile(r"^(Dockerfile|requirements\.txt)$|\.(py|js|html)$")
RUNTIME_EXCLUDE_RE = re.compile(r"^(test|conftest|e2e_)")

INSTALLER_BACKEND_PREFIX = "{#RepoRoot}" + "\\backend\\"
DOCKER_COPY_DESTINATIONS = ("/app", "/app/")


class CheckError(RuntimeError):
    """A manifest could not be parsed; guessing would hide drift."""


def runtime_backend_files(repo_root: Path = REPO_ROOT) -> list[str]:
    """Every backend file the release identity hashes, in stable order."""
    backend = repo_root / "backend"
    if not backend.is_dir():
        raise CheckError(f"backend directory not found: {backend}")
    return sorted(
        path.name
        for path in backend.iterdir()
        if path.is_file()
        and RUNTIME_INCLUDE_RE.search(path.name)
        and not RUNTIME_EXCLUDE_RE.match(path.name)
    )


def installer_backend_files(repo_root: Path = REPO_ROOT) -> list[str]:
    """Backend files packaged by the Windows installer's [Files] section."""
    path = repo_root / INSTALLER_REL
    if not path.is_file():
        raise CheckError(f"installer manifest not found: {path}")
    names: list[str] = []
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line.startswith("Source:"):
            continue
        if INSTALLER_BACKEND_PREFIX not in line:
            continue
        rest = line.split(INSTALLER_BACKEND_PREFIX, 1)[1]
        name = rest.split('"', 1)[0]
        if not name:
            raise CheckError(f"{path}: backend Source entry has no file name: {line}")
        if "\\" in name or "*" in name or "?" in name:
            raise CheckError(f"{path}: unsupported backend Source entry: {line}")
        names.append(name)
    if not names:
        raise CheckError(f"{path}: no backend Source entries found; refusing to pass")
    return names


def _docker_logical_lines(text: str) -> list[str]:
    """Join Dockerfile line continuations so one COPY is one logical line."""
    logical: list[str] = []
    buffer = ""
    for raw_line in text.splitlines():
        line = raw_line.rstrip()
        if line.endswith("\\"):
            buffer += line[:-1] + " "
            continue
        logical.append(buffer + line)
        buffer = ""
    if buffer.strip():
        logical.append(buffer)
    return logical


def dockerfile_backend_files(repo_root: Path = REPO_ROOT) -> list[str]:
    """Backend files copied into the image by backend/Dockerfile."""
    path = repo_root / DOCKERFILE_REL
    if not path.is_file():
        raise CheckError(f"Dockerfile not found: {path}")
    names: list[str] = []
    for raw_line in _docker_logical_lines(path.read_text(encoding="utf-8")):
        line = raw_line.strip()
        if not line.upper().startswith("COPY "):
            continue
        tokens = [token for token in line.split()[1:] if not token.startswith("--")]
        if len(tokens) < 2:
            raise CheckError(f"{path}: COPY needs a source and a destination: {line}")
        sources, destination = tokens[:-1], tokens[-1]
        for source in sources:
            if any(marker in source for marker in "*?["):
                raise CheckError(
                    f"{path}: wildcard COPY source is not allowed because it would "
                    f"change the release revision silently: {source}"
                )
        if destination in DOCKER_COPY_DESTINATIONS:
            copied = sources
        elif destination.startswith("/app/"):
            if len(sources) != 1:
                raise CheckError(
                    f"{path}: several sources copied to one file destination: {line}"
                )
            copied = sources
        else:
            continue
        for source in copied:
            if source.startswith("backend/"):
                names.append(source.split("/", 1)[1])
    if not names:
        raise CheckError(f"{path}: no backend COPY entries found; refusing to pass")
    return names


def _set_difference_problems(
    label: str,
    expected: set[str],
    actual: list[str],
    missing_hint: str,
    extra_hint: str,
) -> list[str]:
    problems: list[str] = []
    actual_set = set(actual)
    missing = sorted(expected - actual_set)
    extra = sorted(actual_set - expected)
    if missing:
        problems.append(
            f"{label} is missing {len(missing)} runtime file(s): "
            f"{', '.join(missing)}. {missing_hint}"
        )
    if extra:
        problems.append(
            f"{label} lists {len(extra)} file(s) that are not backend runtime files: "
            f"{', '.join(extra)}. {extra_hint}"
        )
    duplicates = sorted({name for name in actual if actual.count(name) > 1})
    if duplicates:
        problems.append(f"{label} lists these files more than once: {', '.join(duplicates)}")
    return problems


def check_packaging(repo_root: Path = REPO_ROOT) -> list[str]:
    """Return every manifest mismatch; an empty list means aligned."""
    runtime = set(runtime_backend_files(repo_root))
    installer = installer_backend_files(repo_root)
    dockerfile = dockerfile_backend_files(repo_root)

    problems = _set_difference_problems(
        str(INSTALLER_REL),
        runtime,
        installer,
        'Add Source: "{#RepoRoot}\\backend\\<name>"; DestDir: "{app}\\backend".',
        "Remove the stale Source line.",
    )
    # Dockerfile is the recipe, not image content; requirements.txt is copied
    # by its own COPY line and is still part of the expected payload.
    problems += _set_difference_problems(
        str(DOCKERFILE_REL),
        runtime - {"Dockerfile"},
        dockerfile,
        "Add the file to the backend/ COPY line in backend/Dockerfile.",
        "Remove the stale COPY entry.",
    )
    return problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--repo-root",
        default=str(REPO_ROOT),
        help="repository root (default: the checkout this script lives in)",
    )
    args = parser.parse_args(argv)
    root = Path(args.repo_root).resolve()
    try:
        runtime = runtime_backend_files(root)
        problems = check_packaging(root)
    except CheckError as error:
        print(f"error={error}", file=sys.stderr)
        return 1
    if problems:
        for problem in problems:
            print(f"packaging_problem={problem}", file=sys.stderr)
        return 1
    print(
        f"packaging=OK runtime={len(runtime)} "
        f"installer={len(installer_backend_files(root))} "
        f"dockerfile={len(dockerfile_backend_files(root))}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
