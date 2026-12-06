"""The Windows installer and the Docker image must ship every runtime module.

``scripts/check_backend_packaging.py`` is the release gate; these tests pin it
to the real checkout and prove it fails when either explicit manifest drifts.
The previous two releases missed a new module each time, which only surfaced
after the package was built.
"""

from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
CHECKER_PATH = REPO_ROOT / "scripts" / "check_backend_packaging.py"
RELEASE_IDENTITY_PATH = REPO_ROOT / "deploy/windows/setup/lib/ReleaseIdentity.ps1"


def load_checker():
    spec = importlib.util.spec_from_file_location("check_backend_packaging", CHECKER_PATH)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


checker = load_checker()


def write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def installer_entry(name: str) -> str:
    return (
        'Source: "{#RepoRoot}'
        + "\\backend\\"
        + name
        + '"; DestDir: "{app}\\backend"; Flags: ignoreversion'
    )


def installer_manifest(*names: str) -> str:
    return "[Files]\n" + "\n".join(installer_entry(name) for name in names) + "\n"


def dockerfile_manifest(*names: str) -> str:
    sources = " ".join("backend/" + name for name in names)
    return f"FROM python:3.11-slim\nCOPY {sources} /app/\n"


class PackagingManifestTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        write(self.root / "backend/app.py", "VALUE = 1\n")
        write(self.root / "backend/requirements.txt", "fastapi\n")
        write(self.root / "backend/Dockerfile", dockerfile_manifest("app.py", "requirements.txt"))
        write(
            self.root / "deploy/windows/setup/installer/OpenMargin.iss",
            installer_manifest("Dockerfile", "app.py", "requirements.txt"),
        )

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def problems(self) -> list[str]:
        return checker.check_packaging(self.root)

    def test_real_repository_is_aligned(self) -> None:
        self.assertEqual([], checker.check_packaging(REPO_ROOT))

    def test_checker_mirrors_release_identity_filters(self) -> None:
        text = RELEASE_IDENTITY_PATH.read_text(encoding="utf-8")
        self.assertIn("'^(test|conftest|e2e_)'", text)
        self.assertIn("'^(Dockerfile|requirements.txt)$|\\.(py|js|html)$'", text)

    def test_missing_installer_entry_is_reported(self) -> None:
        write(self.root / "backend/mcp_batch.py", "VALUE = 2\n")
        write(
            self.root / "backend/Dockerfile",
            dockerfile_manifest("app.py", "mcp_batch.py", "requirements.txt"),
        )
        problems = self.problems()
        self.assertEqual(1, len(problems), problems)
        self.assertIn("OpenMargin.iss", problems[0])
        self.assertIn("mcp_batch.py", problems[0])
        self.assertIn("missing", problems[0])

    def test_missing_dockerfile_entry_is_reported(self) -> None:
        write(self.root / "backend/mcp_batch.py", "VALUE = 2\n")
        write(
            self.root / "deploy/windows/setup/installer/OpenMargin.iss",
            installer_manifest("Dockerfile", "app.py", "mcp_batch.py", "requirements.txt"),
        )
        problems = self.problems()
        self.assertEqual(1, len(problems), problems)
        self.assertIn("backend/Dockerfile", problems[0])
        self.assertIn("mcp_batch.py", problems[0])
        self.assertIn("missing", problems[0])

    def test_stale_installer_entry_is_reported(self) -> None:
        write(
            self.root / "deploy/windows/setup/installer/OpenMargin.iss",
            installer_manifest("Dockerfile", "app.py", "removed.py", "requirements.txt"),
        )
        problems = self.problems()
        self.assertEqual(1, len(problems), problems)
        self.assertIn("OpenMargin.iss", problems[0])
        self.assertIn("removed.py", problems[0])
        self.assertIn("not backend runtime files", problems[0])

    def test_duplicate_installer_entry_is_reported(self) -> None:
        write(
            self.root / "deploy/windows/setup/installer/OpenMargin.iss",
            installer_manifest("Dockerfile", "app.py", "app.py", "requirements.txt"),
        )
        problems = self.problems()
        self.assertEqual(1, len(problems), problems)
        self.assertIn("more than once", problems[0])
        self.assertIn("app.py", problems[0])

    def test_test_helpers_are_not_runtime(self) -> None:
        write(self.root / "backend/test_new.py", "def test_x():\n    pass\n")
        write(self.root / "backend/testutil.py", "VALUE = 3\n")
        write(self.root / "backend/conftest.py", "VALUE = 4\n")
        write(self.root / "backend/e2e_smoke.py", "VALUE = 5\n")
        write(self.root / "backend/notes.txt", "not packaged\n")
        self.assertEqual([], self.problems())

    def test_wildcard_dockerfile_copy_is_rejected(self) -> None:
        write(self.root / "backend/Dockerfile", "FROM python:3.11-slim\nCOPY backend/*.py /app/\n")
        with self.assertRaises(checker.CheckError):
            checker.dockerfile_backend_files(self.root)

    def test_installer_without_backend_entries_is_rejected(self) -> None:
        write(self.root / "deploy/windows/setup/installer/OpenMargin.iss", "[Files]\n")
        with self.assertRaises(checker.CheckError):
            checker.installer_backend_files(self.root)

    def test_dockerfile_without_backend_entries_is_rejected(self) -> None:
        write(self.root / "backend/Dockerfile", "FROM python:3.11-slim\n")
        with self.assertRaises(checker.CheckError):
            checker.dockerfile_backend_files(self.root)

    def test_line_continuations_are_read_as_one_copy(self) -> None:
        write(
            self.root / "backend/Dockerfile",
            "FROM python:3.11-slim\nCOPY backend/app.py \\\n     backend/requirements.txt /app/\n",
        )
        self.assertEqual(
            ["app.py", "requirements.txt"],
            checker.dockerfile_backend_files(self.root),
        )


if __name__ == "__main__":
    unittest.main()
