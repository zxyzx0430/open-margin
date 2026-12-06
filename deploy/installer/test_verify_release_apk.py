"""Tests for the signed-APK release check.

The parsers are pinned to real aapt/apksigner output shapes, and the full check
runs against a synthetic APK with mocked tools so a wrong versionCode or a
different signer fails before anything is uploaded.
"""

from __future__ import annotations

import contextlib
import io
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import verify_release_apk as verify

BADGING = """package: name='com.qingheng.app' versionCode='74' versionName='1.49.4' compileSdkVersion='35' compileSdkVersionCodename='15'
sdkVersion:'24'
targetSdkVersion:'35'
uses-permission: name='android.permission.INTERNET'
"""

CERTIFICATES = """Signer #1 certificate DN: CN=Open Margin, O=Open Margin, C=CN
Signer #1 certificate SHA-256 digest: 0029505dc7dde6eff220b37e9db8cbe467235dfc9d3a948519f3f5b722c354ad
Signer #1 certificate SHA-1 digest: aabbccddeeff00112233445566778899aabbccdd
Signer #1 certificate MD5 digest: 00112233445566778899aabbccddeeff
"""

GRADLE = """android {
    defaultConfig {
        applicationId = "com.qingheng.app"
        versionCode = 74
        versionName = "1.49.4"
    }
}
"""


def completed(command, returncode=0, stdout="", stderr=""):
    return subprocess.CompletedProcess(command, returncode, stdout, stderr)


class ParserTest(unittest.TestCase):
    def test_parse_badging_reads_package_and_versions(self) -> None:
        parsed = verify.parse_badging(BADGING)
        self.assertEqual("com.qingheng.app", parsed["package"])
        self.assertEqual("74", parsed["version_code"])
        self.assertEqual("1.49.4", parsed["version_name"])
        self.assertEqual("24", parsed["min_sdk"])
        self.assertEqual("35", parsed["target_sdk"])
        self.assertFalse(parsed["debuggable"])

    def test_parse_badging_flags_debuggable(self) -> None:
        parsed = verify.parse_badging(BADGING + "application-debuggable\n")
        self.assertTrue(parsed["debuggable"])

    def test_parse_badging_without_package_line_is_an_error(self) -> None:
        with self.assertRaises(verify.VerifyError):
            verify.parse_badging("not an aapt dump\n")

    def test_parse_certificates_reads_digest_and_dn(self) -> None:
        certificates, dn = verify.parse_certificates(CERTIFICATES)
        self.assertEqual(1, len(certificates))
        self.assertEqual(verify.RELEASE_CERT_SHA256, certificates[1])
        self.assertIn("Open Margin", dn)

    def test_parse_certificates_keeps_multiple_signers_visible(self) -> None:
        second = CERTIFICATES.replace("Signer #1", "Signer #2")
        certificates, _ = verify.parse_certificates(CERTIFICATES + second)
        self.assertEqual({1, 2}, set(certificates))

    def test_read_gradle_expectations_requires_one_value(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "build.gradle.kts"
            path.write_text(GRADLE, encoding="utf-8")
            expected = verify.read_gradle_expectations(path)
            self.assertEqual("com.qingheng.app", expected.package)
            self.assertEqual(74, expected.version_code)
            self.assertEqual("1.49.4", expected.version_name)

            path.write_text(GRADLE + GRADLE.replace("74", "75"), encoding="utf-8")
            with self.assertRaises(verify.VerifyError):
                verify.read_gradle_expectations(path)


class CheckApkTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.apk = self.root / "open-margin-1.49.4-test.apk"
        self.apk.write_bytes(b"synthetic apk bytes")
        self.aapt = self.root / "aapt"
        self.apksigner = self.root / "apksigner"
        self.aapt.write_bytes(b"")
        self.apksigner.write_bytes(b"")
        self.expectations = verify.Expectations("com.qingheng.app", 74, "1.49.4")

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def runner(self, badging=BADGING, certificates=CERTIFICATES, signed_code=0):
        def run(command, **kwargs):
            executable = Path(command[0]).name.lower()
            if executable.startswith("aapt"):
                return completed(command, 0, badging, "")
            if executable.startswith("apksigner"):
                return completed(command, signed_code, certificates, "" if signed_code == 0 else "ERROR: not signed")
            raise AssertionError(f"unexpected command: {command}")

        return run

    def check(self, runner):
        return verify.check_apk(
            self.apk,
            self.expectations,
            verify.RELEASE_CERT_SHA256,
            self.aapt,
            self.apksigner,
            runner=runner,
        )

    def test_accepts_the_expected_release(self) -> None:
        problems, info = self.check(self.runner())
        self.assertEqual([], problems)
        self.assertEqual("74", info["version_code"])
        self.assertEqual(verify.RELEASE_CERT_SHA256, verify.parse_certificates(CERTIFICATES)[0][1])

    def test_rejects_wrong_version_code(self) -> None:
        problems, _ = self.check(self.runner(badging=BADGING.replace("versionCode='74'", "versionCode='73'")))
        self.assertEqual(1, len(problems))
        self.assertIn("versionCode", problems[0])

    def test_rejects_wrong_version_name(self) -> None:
        problems, _ = self.check(self.runner(badging=BADGING.replace("1.49.4", "1.49.3")))
        self.assertEqual(1, len(problems))
        self.assertIn("versionName", problems[0])

    def test_rejects_wrong_package(self) -> None:
        problems, _ = self.check(self.runner(badging=BADGING.replace("com.qingheng.app", "com.qingheng.app.sync3")))
        self.assertEqual(1, len(problems))
        self.assertIn("package", problems[0])

    def test_rejects_debuggable_apk(self) -> None:
        problems, _ = self.check(self.runner(badging=BADGING + "application-debuggable\n"))
        self.assertEqual(1, len(problems))
        self.assertIn("debuggable", problems[0])

    def test_rejects_a_different_signer(self) -> None:
        other = CERTIFICATES.replace(verify.RELEASE_CERT_SHA256, "11" * 32)
        problems, _ = self.check(self.runner(certificates=other))
        self.assertEqual(1, len(problems))
        self.assertIn("signer SHA-256", problems[0])

    def test_rejects_two_signers(self) -> None:
        second = CERTIFICATES.replace("Signer #1", "Signer #2")
        problems, _ = self.check(self.runner(certificates=CERTIFICATES + second))
        self.assertEqual(1, len(problems))
        self.assertIn("one signer", problems[0])

    def test_rejects_unsigned_apk(self) -> None:
        problems, _ = self.check(self.runner(signed_code=1))
        self.assertEqual(1, len(problems))
        self.assertIn("apksigner verify failed", problems[0])

    def test_main_returns_zero_for_the_expected_apk(self) -> None:
        with mock.patch.object(verify.subprocess, "run", side_effect=self.runner()):
            code, output = self.run_main()
        self.assertEqual(0, code, output)
        self.assertIn("verify=OK", output)

    def test_main_returns_nonzero_and_prints_the_problem(self) -> None:
        runner = self.runner(badging=BADGING.replace("versionCode='74'", "versionCode='73'"))
        with mock.patch.object(verify.subprocess, "run", side_effect=runner):
            code, output = self.run_main()
        self.assertEqual(1, code)
        self.assertIn("verify_problem=versionCode", output)

    def run_main(self) -> tuple[int, str]:
        gradle = self.root / "build.gradle.kts"
        gradle.write_text(GRADLE, encoding="utf-8")
        buffer = io.StringIO()
        with contextlib.redirect_stdout(buffer), contextlib.redirect_stderr(buffer):
            code = verify.main(
                [
                    "--apk",
                    str(self.apk),
                    "--gradle",
                    str(gradle),
                    "--aapt",
                    str(self.aapt),
                    "--apksigner",
                    str(self.apksigner),
                    "--no-zipalign",
                ]
            )
        return code, buffer.getvalue()


class ResolveToolsTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.build_tools = self.root / "build-tools"
        self.build_tools.mkdir()
        for name in ("aapt", "apksigner", "zipalign"):
            (self.build_tools / name).write_bytes(b"")
        self.explicit = self.root / "explicit"
        self.explicit.mkdir()
        self.aapt = self.explicit / "aapt"
        self.apksigner = self.explicit / "apksigner"
        self.aapt.write_bytes(b"")
        self.apksigner.write_bytes(b"")

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def parse(self, *args):
        return verify.build_parser().parse_args(["--apk", "synthetic.apk", *args])

    def test_explicit_tools_still_find_zipalign_in_build_tools(self) -> None:
        args = self.parse(
            "--aapt", str(self.aapt),
            "--apksigner", str(self.apksigner),
            "--build-tools", str(self.build_tools),
        )
        _, _, zipalign = verify.resolve_tools(args)
        self.assertEqual(self.build_tools / "zipalign", zipalign)

    def test_zipalign_is_found_next_to_explicit_tools(self) -> None:
        (self.explicit / "zipalign").write_bytes(b"")
        args = self.parse("--aapt", str(self.aapt), "--apksigner", str(self.apksigner))
        _, _, zipalign = verify.resolve_tools(args)
        self.assertEqual(self.explicit / "zipalign", zipalign)

    def test_missing_zipalign_fails_unless_explicitly_disabled(self) -> None:
        empty = self.root / "empty"
        empty.mkdir()
        args = self.parse(
            "--aapt", str(self.aapt),
            "--apksigner", str(self.apksigner),
            "--build-tools", str(empty),
        )
        with self.assertRaises(verify.VerifyError):
            verify.resolve_tools(args)

        disabled = self.parse(
            "--aapt", str(self.aapt),
            "--apksigner", str(self.apksigner),
            "--build-tools", str(empty),
            "--no-zipalign",
        )
        _, _, zipalign = verify.resolve_tools(disabled)
        self.assertIsNone(zipalign)

    def test_explicit_tool_must_exist(self) -> None:
        args = self.parse(
            "--aapt", str(self.root / "missing-aapt"),
            "--apksigner", str(self.apksigner),
            "--no-zipalign",
        )
        with self.assertRaises(verify.VerifyError):
            verify.resolve_tools(args)


if __name__ == "__main__":
    unittest.main()
