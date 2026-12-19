#!/usr/bin/env python3
from __future__ import annotations

import json
import subprocess
import tempfile
import unittest
from pathlib import Path

from release import ReleaseError, normalize_content_type, normalize_r2_endpoint


SCRIPT = Path(__file__).with_name("release.py")


class ReleaseValidationTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.git("init", "-q")
        self.git("branch", "-M", "main")
        self.git("config", "user.email", "test@example.com")
        self.git("config", "user.name", "Release Test")
        (self.repo / "file").write_text("one\n", encoding="utf-8")
        self.git("add", "file")
        self.git("commit", "-qm", "feat: initial")
        self.index = self.root / "index.json"
        self.index.write_text('{"schema": 1, "releases": []}\n', encoding="utf-8")

    def tearDown(self) -> None:
        self.temp.cleanup()

    def git(self, *args: str) -> str:
        return subprocess.run(
            ["git", *args], cwd=self.repo, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True
        ).stdout.strip()

    def validate(self, branch: str, release_type: str, *extra: str) -> dict:
        result = subprocess.run(
            [
                "python3",
                str(SCRIPT),
                "validate",
                "--target-branch",
                branch,
                "--release-type",
                release_type,
                "--index-file",
                str(self.index),
                "--skip-maven",
                *extra,
            ],
            cwd=self.repo,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    def test_first_release_is_0_13_0(self) -> None:
        result = self.validate("main", "minor")
        self.assertEqual(result["version"], "0.13.0")
        self.assertEqual(result["tag"], "v0.13.0")
        self.assertEqual(result["maintenance_branch"], "release/0.13")

    def test_prerelease_progression(self) -> None:
        self.git("tag", "v0.13.0")
        self.git("tag", "v0.14.0-alpha.1")
        result = self.validate("main", "prerelease", "--prerelease-base", "minor", "--prerelease-stage", "beta")
        self.assertEqual(result["version"], "0.14.0-beta.1")
        skipped = subprocess.run(
            [
                "python3",
                str(SCRIPT),
                "validate",
                "--target-branch",
                "main",
                "--release-type",
                "prerelease",
                "--prerelease-base",
                "minor",
                "--prerelease-stage",
                "rc",
                "--index-file",
                str(self.index),
                "--skip-maven",
            ],
            cwd=self.repo,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        self.assertNotEqual(skipped.returncode, 0)
        self.assertIn("cannot skip prerelease stages", skipped.stderr)

    def test_maintenance_patch_and_changelog_range(self) -> None:
        self.git("tag", "v0.13.0")
        self.git("tag", "v0.14.0-alpha.1")
        self.git("branch", "release/0.13")
        self.git("checkout", "-q", "release/0.13")
        (self.repo / "file").write_text("one\nfix\n", encoding="utf-8")
        self.git("commit", "-qam", "fix: crash")
        result = self.validate("release/0.13", "patch")
        self.assertEqual(result["version"], "0.13.1")
        self.assertEqual(result["previous_tag"], "v0.13.0")

    def test_first_release_uses_last_legacy_tag_for_changelog(self) -> None:
        self.git("tag", "2026.12.12")
        result = self.validate("main", "minor")
        self.assertEqual(result["previous_tag"], "2026.12.12")

    def test_resume_rejects_skipped_version(self) -> None:
        self.git("tag", "v0.13.0")
        result = subprocess.run(
            [
                "python3",
                str(SCRIPT),
                "validate",
                "--target-branch",
                "main",
                "--release-type",
                "minor",
                "--resume-version",
                "0.15.0",
                "--index-file",
                str(self.index),
                "--skip-maven",
            ],
            cwd=self.repo,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("not the next expected version", result.stderr)

    def test_r2_endpoint_normalization(self) -> None:
        account_id = "0123456789abcdef0123456789abcdef"
        self.assertEqual(
            normalize_r2_endpoint(account_id),
            f"https://{account_id}.r2.cloudflarestorage.com",
        )
        self.assertEqual(
            normalize_r2_endpoint("abc.r2.cloudflarestorage.com"),
            "https://abc.r2.cloudflarestorage.com",
        )
        self.assertEqual(
            normalize_r2_endpoint(' "https://abc.r2.cloudflarestorage.com/" '),
            "https://abc.r2.cloudflarestorage.com",
        )
        with self.assertRaises(ReleaseError):
            normalize_r2_endpoint("https://updates.arcseekers.com")
        with self.assertRaises(ReleaseError):
            normalize_r2_endpoint("https://abc.r2.cloudflarestorage.com/outlands-manifest")

    def test_text_content_type_defaults_to_utf8(self) -> None:
        self.assertEqual(normalize_content_type("text/markdown"), "text/markdown; charset=utf-8")
        self.assertEqual(normalize_content_type("text/plain; charset=iso-8859-1"), "text/plain; charset=iso-8859-1")
        self.assertEqual(normalize_content_type("application/json"), "application/json")

    def test_main_rejects_patch(self) -> None:
        self.git("tag", "v0.13.0")
        result = subprocess.run(
            [
                "python3",
                str(SCRIPT),
                "validate",
                "--target-branch",
                "main",
                "--release-type",
                "patch",
                "--index-file",
                str(self.index),
                "--skip-maven",
            ],
            cwd=self.repo,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("stable main releases must be major or minor", result.stderr)


if __name__ == "__main__":
    unittest.main()
