"""Tests for the installer manifest publisher.

The point of the script is that no field a client trusts is typed by hand:
every assertion here compares latest.json with the bytes of the APK that was
actually copied into the installer directory.
"""

from __future__ import annotations

import contextlib
import io
import json
import os
import tempfile
import unittest
import urllib.error
from pathlib import Path
from unittest import mock

import publish_latest

BASE_URL = "https://zxyzx.me/open-margin/installer"
RELEASE_TAG = "v1.49.4"
ASSET_NAME = "open-margin-1.49.4-deadbeef.apk"


def release_state(**overrides) -> dict:
    state = {
        "tag": RELEASE_TAG,
        "found": True,
        "draft": False,
        "prerelease": False,
        "latest_tag": RELEASE_TAG,
        "assets": [{"name": ASSET_NAME, "size": 4096, "digest": None}],
    }
    state.update(overrides)
    return state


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

    def publish(self, apk: Path, version_name="1.49.3", version_code=73, extra=None, skip_gate=True) -> tuple[int, str]:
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
        if skip_gate:
            argv.append("--skip-github-gate")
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

    # -- GitHub Release gate ---------------------------------------------- #

    def test_publish_is_refused_while_the_release_is_prerelease(self):
        apk = self.make_apk(ASSET_NAME)
        state = release_state(
            prerelease=True,
            latest_tag=None,
            assets=[{"name": apk.name, "size": apk.stat().st_size, "digest": None}],
        )
        with mock.patch.object(publish_latest, "fetch_release_state", return_value=state):
            code, output = self.publish(
                apk,
                version_name="1.49.4",
                version_code=74,
                extra=["--apk-name", apk.name],
                skip_gate=False,
            )
        self.assertEqual(1, code, output)
        self.assertIn("pre-release", output)
        # A refused publish must not leave anything behind.
        self.assertFalse((self.installer / "latest.json").exists())
        self.assertEqual([], list(self.installer.glob("*.apk")))

    def test_publish_proceeds_when_the_release_is_stable_latest_and_carries_the_apk(self):
        apk = self.make_apk(ASSET_NAME)
        state = release_state(
            assets=[{"name": apk.name, "size": apk.stat().st_size, "digest": None}]
        )
        with mock.patch.object(publish_latest, "fetch_release_state", return_value=state) as fetch:
            code, output = self.publish(
                apk,
                version_name="1.49.4",
                version_code=74,
                extra=["--apk-name", apk.name],
                skip_gate=False,
            )
        self.assertEqual(0, code, output)
        self.assertIn("github_release=OK tag=v1.49.4", output)
        self.assertTrue((self.installer / "latest.json").exists())
        fetch.assert_called_once()
        self.assertEqual("zxyzx0430/open-margin", fetch.call_args.args[0])
        self.assertEqual("v1.49.4", fetch.call_args.args[1])

    def test_gate_uses_the_v_version_tag_by_default(self):
        apk = self.make_apk(ASSET_NAME)
        state = release_state(
            assets=[{"name": apk.name, "size": apk.stat().st_size, "digest": None}]
        )
        with mock.patch.object(publish_latest, "fetch_release_state", return_value=state) as fetch:
            code, output = self.publish(
                apk,
                version_name="1.49.4",
                version_code=74,
                extra=["--apk-name", apk.name],
                skip_gate=False,
            )
        self.assertEqual(0, code, output)
        self.assertEqual("v1.49.4", fetch.call_args.args[1])

    def test_publish_refuses_when_the_release_state_cannot_be_read(self):
        apk = self.make_apk(ASSET_NAME)
        with mock.patch.object(
            publish_latest,
            "fetch_release_state",
            side_effect=publish_latest.PublishError("api.github.com: connection refused"),
        ):
            code, output = self.publish(
                apk,
                version_name="1.49.4",
                version_code=74,
                extra=["--apk-name", apk.name],
                skip_gate=False,
            )
        self.assertEqual(1, code)
        self.assertIn("connection refused", output)
        self.assertFalse((self.installer / "latest.json").exists())

    def test_verify_only_does_not_consult_the_release_gate(self):
        self.publish(self.make_apk())
        with mock.patch.object(publish_latest, "fetch_release_state") as fetch:
            code, output = self.run_main([
                "--verify-only",
                "--installer-dir", str(self.installer),
                "--base-url", BASE_URL,
                "--skip-verify",
            ])
        self.assertEqual(0, code, output)
        fetch.assert_not_called()

    def test_purge_without_cloudflare_credentials_writes_nothing(self):
        environment = {
            key: value
            for key, value in os.environ.items()
            if key not in ("CLOUDFLARE_API_TOKEN", "CLOUDFLARE_ZONE_ID")
        }
        with mock.patch.dict(os.environ, environment, clear=True):
            code, output = self.publish(self.make_apk(), extra=["--purge"])
        self.assertEqual(1, code)
        self.assertIn("CLOUDFLARE_API_TOKEN", output)
        self.assertFalse((self.installer / "latest.json").exists())
        self.assertEqual([], list(self.installer.glob("*.apk")))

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


class ReleaseGateTest(unittest.TestCase):
    """The gate is what keeps phase 1 (pre-release) from shipping updates."""

    def check(self, state, asset=ASSET_NAME, size=4096, sha="ab" * 32) -> list:
        return publish_latest.check_release_gate(
            state,
            tag=RELEASE_TAG,
            expected_asset=asset,
            expected_size=size,
            expected_sha256=sha,
        )

    def test_accepts_a_published_latest_release_with_the_apk(self):
        self.assertEqual([], self.check(release_state()))

    def test_accepts_the_sha256_github_reports_for_the_asset(self):
        sha = "ab" * 32
        state = release_state(
            assets=[{"name": ASSET_NAME, "size": 4096, "digest": f"sha256:{sha}"}]
        )
        self.assertEqual([], self.check(state, sha=sha))

    def test_missing_release_is_refused(self):
        problems = self.check(release_state(found=False, assets=[], latest_tag=None))
        self.assertEqual(1, len(problems))
        self.assertIn("not found", problems[0])

    def test_draft_is_refused(self):
        problems = self.check(release_state(draft=True))
        self.assertTrue(any("still a draft" in problem for problem in problems), problems)

    def test_prerelease_is_refused_even_when_everything_else_matches(self):
        problems = self.check(release_state(prerelease=True, latest_tag=None))
        self.assertEqual(1, len(problems), problems)
        self.assertIn("pre-release", problems[0])

    def test_stable_but_not_marked_latest_is_refused(self):
        problems = self.check(release_state(latest_tag="v1.49.3"))
        self.assertEqual(1, len(problems), problems)
        self.assertIn("not marked Latest", problems[0])
        self.assertIn("v1.49.3", problems[0])

    def test_missing_asset_is_refused_and_names_the_expected_file(self):
        state = release_state(assets=[{"name": "other.apk", "size": 1, "digest": None}])
        problems = self.check(state)
        self.assertEqual(1, len(problems), problems)
        self.assertIn(ASSET_NAME, problems[0])
        self.assertIn("other.apk", problems[0])

    def test_asset_size_mismatch_is_refused(self):
        state = release_state(assets=[{"name": ASSET_NAME, "size": 1, "digest": None}])
        problems = self.check(state)
        self.assertEqual(1, len(problems), problems)
        self.assertIn("4096", problems[0])

    def test_asset_digest_mismatch_is_refused_when_github_reports_one(self):
        state = release_state(
            assets=[{"name": ASSET_NAME, "size": 4096, "digest": "sha256:" + "cd" * 32}]
        )
        problems = self.check(state)
        self.assertEqual(1, len(problems), problems)
        self.assertIn("sha256", problems[0])


class FetchReleaseStateTest(unittest.TestCase):
    def fake_get(self, responses):
        def get(url, token=""):
            for suffix, payload in responses.items():
                if url.endswith(suffix):
                    return payload
            raise AssertionError(f"unexpected URL: {url}")

        return get

    def test_builds_the_state_from_the_tag_and_latest_endpoints(self):
        responses = {
            f"/repos/zxyzx0430/open-margin/releases/tags/{RELEASE_TAG}": {
                "draft": False,
                "prerelease": True,
                "assets": [{"name": ASSET_NAME, "size": 4096, "digest": "sha256:ff"}],
            },
            "/repos/zxyzx0430/open-margin/releases/latest": {"tag_name": "v1.49.3"},
        }
        with mock.patch.object(publish_latest, "_github_get", side_effect=self.fake_get(responses)):
            state = publish_latest.fetch_release_state("zxyzx0430/open-margin", RELEASE_TAG)
        self.assertTrue(state["found"])
        self.assertFalse(state["draft"])
        self.assertTrue(state["prerelease"])
        self.assertEqual("v1.49.3", state["latest_tag"])
        self.assertEqual(
            [{"name": ASSET_NAME, "size": 4096, "digest": "sha256:ff"}], state["assets"]
        )

    def test_missing_release_is_reported_as_not_found(self):
        responses = {
            f"/releases/tags/{RELEASE_TAG}": None,
            "/releases/latest": {"tag_name": "v1.49.3"},
        }
        with mock.patch.object(publish_latest, "_github_get", side_effect=self.fake_get(responses)):
            state = publish_latest.fetch_release_state("zxyzx0430/open-margin", RELEASE_TAG)
        self.assertFalse(state["found"])
        self.assertEqual([], state["assets"])
        self.assertEqual("v1.49.3", state["latest_tag"])

    def test_github_404_is_data_but_other_errors_fail(self):
        not_found = urllib.error.HTTPError("https://api.github.com/x", 404, "Not Found", {}, None)
        with mock.patch.object(publish_latest.urllib.request, "urlopen", side_effect=not_found):
            self.assertIsNone(publish_latest._github_get("https://api.github.com/x"))

        forbidden = urllib.error.HTTPError("https://api.github.com/x", 403, "Forbidden", {}, None)
        with mock.patch.object(publish_latest.urllib.request, "urlopen", side_effect=forbidden):
            with self.assertRaises(publish_latest.PublishError):
                publish_latest._github_get("https://api.github.com/x")


if __name__ == "__main__":
    unittest.main()
