"""Tests for the installer manifest publisher.

The point of the script is that no field a client trusts is typed by hand:
every assertion here compares latest.json with the bytes of the APK that was
actually copied into the installer directory.
"""

from __future__ import annotations

import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

import publish_latest

BASE_URL = "https://zxyzx.me/open-margin/installer"


class PublishLatestTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.installer = self.root / "installer"
        self.installer.mkdir()
        self.notes = self.root / "notes.json"
        self.write_notes(["第一条"], ["first"])

    def tearDown(self) -> None:
        self._tmp.cleanup()

    # -- helpers ---------------------------------------------------------- #

    def write_notes(self, notes, notes_en=None):
        payload = {"notes": notes}
        if notes_en is not None:
            payload["notesEn"] = notes_en
        self.notes.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")

    def make_apk(self, name="signed.apk", size=4096) -> Path:
        apk = self.root / name
        apk.write_bytes(bytes((index * 7) % 251 for index in range(size)))
        return apk

    def run_main(self, argv) -> tuple[int, str]:
        buffer = io.StringIO()
        with contextlib.redirect_stdout(buffer), contextlib.redirect_stderr(buffer):
            code = publish_latest.main(argv)
        return code, buffer.getvalue()

    def publish(self, apk: Path, version_name="1.49.3", version_code=73, extra=None) -> tuple[int, str]:
        argv = [
            "--apk", str(apk),
            "--installer-dir", str(self.installer),
            "--version-name", version_name,
            "--version-code", str(version_code),
            "--notes-file", str(self.notes),
            "--published-at", "2026-12-06T10:00:00+08:00",
            "--base-url", BASE_URL,
            "--skip-verify",
        ]
        return self.run_main(argv + (extra or []))

    def read_manifest(self) -> dict:
        return json.loads((self.installer / "latest.json").read_text(encoding="utf-8"))

    # -- publish ---------------------------------------------------------- #

    def test_publish_derives_every_trusted_field_from_the_apk(self):
        apk = self.make_apk()
        code, output = self.publish(apk)
        self.assertEqual(0, code, output)

        manifest = self.read_manifest()
        served = self.installer / publish_latest.apk_name("1.49.3", publish_latest.sha256_file(apk))
        self.assertTrue(served.is_file(), "APK was not copied into the installer dir")
        self.assertEqual("stable", manifest["channel"])
        self.assertEqual(73, manifest["versionCode"])
        self.assertEqual("1.49.3", manifest["versionName"])
        self.assertEqual(f"{BASE_URL}/{served.name}", manifest["apkUrl"])
        self.assertEqual(served.stat().st_size, manifest["size"])
        self.assertEqual(publish_latest.sha256_file(served), manifest["sha256"])
        self.assertEqual(["第一条"], manifest["notes"])
        self.assertEqual(["first"], manifest["notesEn"])

    def test_alias_moves_to_the_new_apk_on_a_second_release(self):
        self.publish(self.make_apk("first.apk"))
        first_served = self.installer / self.read_manifest()["apkUrl"].rsplit("/", 1)[-1]
        self.assertTrue((self.installer / publish_latest.ALIAS_NAME).samefile(first_served))

        second = self.make_apk("second.apk", size=8192)
        code, output = self.publish(second, version_name="1.49.4", version_code=74)
        self.assertEqual(0, code, output)

        second_served = self.installer / self.read_manifest()["apkUrl"].rsplit("/", 1)[-1]
        alias = self.installer / publish_latest.ALIAS_NAME
        self.assertNotEqual(first_served.name, second_served.name)
        self.assertTrue(alias.samefile(second_served), "the alias must serve the new APK")
        self.assertFalse(alias.samefile(first_served))
        backups = list(self.installer.glob("latest.json.bak-*"))
        self.assertEqual(1, len(backups), "the previous manifest must be kept")
        self.assertEqual(73, json.loads(backups[0].read_text(encoding="utf-8"))["versionCode"])

    def test_refuses_to_publish_over_a_same_or_newer_manifest(self):
        self.publish(self.make_apk("first.apk"), version_name="1.49.4", version_code=74)
        code, output = self.publish(self.make_apk("second.apk"))
        self.assertEqual(1, code)
        self.assertIn("already versionCode 74", output)
        self.assertEqual(74, self.read_manifest()["versionCode"])

    def test_allow_downgrade_replaces_a_newer_manifest(self):
        self.publish(self.make_apk("first.apk"), version_name="1.49.4", version_code=74)
        code, output = self.publish(
            self.make_apk("second.apk"), version_name="1.49.3", version_code=73, extra=["--allow-downgrade"]
        )
        self.assertEqual(0, code, output)
        self.assertEqual(73, self.read_manifest()["versionCode"])

    def test_rejects_a_release_candidate_version_name(self):
        code, output = self.publish(self.make_apk(), version_name="1.49.3-rc.1")
        self.assertEqual(1, code)
        self.assertIn("release candidates", output)
        self.assertFalse((self.installer / "latest.json").exists())

    def test_rejects_more_than_five_notes(self):
        self.write_notes([f"line {index}" for index in range(6)], ["line"] * 6)
        code, output = self.publish(self.make_apk())
        self.assertEqual(1, code)
        self.assertIn("1..5", output)

    def test_rejects_a_plain_http_base_url(self):
        code, output = self.run_main([
            "--apk", str(self.make_apk()),
            "--installer-dir", str(self.installer),
            "--version-name", "1.49.3",
            "--version-code", "73",
            "--notes-file", str(self.notes),
            "--base-url", "http://zxyzx.me/open-margin/installer",
            "--skip-verify",
        ])
        self.assertEqual(1, code)
        self.assertIn("https", output)

    # -- verify-only ------------------------------------------------------ #

    def test_verify_only_accepts_a_consistent_installer_dir(self):
        self.publish(self.make_apk())
        code, output = self.run_main([
            "--verify-only",
            "--installer-dir", str(self.installer),
            "--base-url", BASE_URL,
            "--skip-verify",
        ])
        self.assertEqual(0, code, output)

    def test_verify_only_catches_an_apk_replaced_after_publishing(self):
        apk = self.make_apk()
        self.publish(apk)
        manifest = self.read_manifest()
        served = self.installer / manifest["apkUrl"].rsplit("/", 1)[-1]
        served.write_bytes(b"different bytes")

        code, output = self.run_main([
            "--verify-only",
            "--installer-dir", str(self.installer),
            "--base-url", BASE_URL,
            "--skip-verify",
        ])
        self.assertEqual(1, code)
        self.assertIn("sha256", output)

    def test_verify_only_reports_a_missing_apk(self):
        self.publish(self.make_apk())
        manifest = self.read_manifest()
        (self.installer / manifest["apkUrl"].rsplit("/", 1)[-1]).unlink()

        code, output = self.run_main([
            "--verify-only",
            "--installer-dir", str(self.installer),
            "--base-url", BASE_URL,
            "--skip-verify",
        ])
        self.assertEqual(1, code)
        self.assertIn("APK missing", output)


if __name__ == "__main__":
    unittest.main()
