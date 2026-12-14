#!/usr/bin/env python3
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from semver import Version, next_prerelease, next_stable, parse_release_tag, parse_stage


class SemVerTests(unittest.TestCase):
    def test_only_v_prefixed_tags_are_new_style(self) -> None:
        self.assertIsNone(parse_release_tag("2026.12.12"))
        self.assertIsNone(parse_release_tag("0.6.13-alpha"))
        self.assertEqual(parse_release_tag("v0.13.0"), Version(0, 13, 0))

    def test_semver_precedence(self) -> None:
        ordered = [
            "0.13.0-alpha.1",
            "0.13.0-alpha.2",
            "0.13.0-beta.1",
            "0.13.0-rc.1",
            "0.13.0",
            "0.13.1",
            "0.14.0",
            "1.0.0",
        ]
        versions = [Version.parse(value) for value in ordered]
        self.assertEqual(versions, sorted(versions))

    def test_first_stable_baseline(self) -> None:
        self.assertEqual(next_stable(None, "minor"), Version(0, 13, 0))
        with self.assertRaises(ValueError):
            next_stable(None, "major")

    def test_next_stable(self) -> None:
        self.assertEqual(next_stable(Version(0, 13, 2), "minor"), Version(0, 14, 0))
        self.assertEqual(next_stable(Version(0, 13, 2), "major"), Version(1, 0, 0))
        with self.assertRaises(ValueError):
            next_stable(Version(0, 13, 2), "patch")

    def test_prerelease_stage_progression(self) -> None:
        existing = [Version.parse("0.14.0-alpha.1")]
        self.assertEqual(
            next_prerelease(Version(0, 13, 0), base_type="minor", stage="alpha", existing=existing),
            Version(0, 14, 0, ("alpha", "2")),
        )
        self.assertEqual(
            next_prerelease(Version(0, 13, 0), base_type="minor", stage="beta", existing=existing),
            Version(0, 14, 0, ("beta", "1")),
        )
        with self.assertRaises(ValueError):
            next_prerelease(Version(0, 13, 0), base_type="minor", stage="rc", existing=existing)

    def test_cannot_prerelease_after_stable(self) -> None:
        with self.assertRaises(ValueError):
            next_prerelease(
                Version(0, 13, 0),
                base_type="minor",
                stage="alpha",
                existing=[Version(0, 14, 0)],
            )

    def test_parse_stage(self) -> None:
        self.assertEqual(parse_stage(Version.parse("0.14.0-rc.2")), ("rc", 2))
        self.assertIsNone(parse_stage(Version.parse("0.14.0")))
        self.assertIsNone(parse_stage(Version.parse("0.14.0-snapshot.1")))


if __name__ == "__main__":
    unittest.main()
