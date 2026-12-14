#!/usr/bin/env python3
"""Small SemVer implementation for Outlands release tooling.

Only tags with a leading ``v`` participate in the new release line.  That keeps the
pre-SemVer CalVer and 0.x tags in history without letting them affect allocation.
"""

from __future__ import annotations

import re
from dataclasses import dataclass
from functools import total_ordering
from typing import Iterable


SEMVER_RE = re.compile(
    r"^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)"
    r"(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$"
)
PRERELEASE_STAGES = {"alpha": 0, "beta": 1, "rc": 2}


@total_ordering
@dataclass(frozen=True)
class Version:
    major: int
    minor: int
    patch: int
    prerelease: tuple[str, ...] = ()

    @classmethod
    def parse(cls, text: str, *, require_v: bool = False) -> "Version":
        match = SEMVER_RE.fullmatch(text.strip())
        if not match:
            raise ValueError(f"not a SemVer version: {text!r}")
        if require_v and not text.strip().startswith("v"):
            raise ValueError(f"release tag must start with 'v': {text!r}")
        major, minor, patch = (int(value) for value in match.group(1, 2, 3))
        prerelease = tuple((match.group(4) or "").split(".")) if match.group(4) else ()
        for identifier in prerelease:
            if identifier.isdigit() and len(identifier) > 1 and identifier.startswith("0"):
                raise ValueError(f"numeric prerelease identifier has a leading zero: {text!r}")
        return cls(major, minor, patch, prerelease)

    @property
    def base(self) -> tuple[int, int, int]:
        return self.major, self.minor, self.patch

    @property
    def is_stable(self) -> bool:
        return not self.prerelease

    @property
    def tag(self) -> str:
        return "v" + str(self)

    def __str__(self) -> str:
        value = f"{self.major}.{self.minor}.{self.patch}"
        if self.prerelease:
            value += "-" + ".".join(self.prerelease)
        return value

    def _compare(self, other: "Version") -> int:
        if self.base != other.base:
            return -1 if self.base < other.base else 1
        if not self.prerelease and not other.prerelease:
            return 0
        if not self.prerelease:
            return 1
        if not other.prerelease:
            return -1
        for left, right in zip(self.prerelease, other.prerelease):
            if left == right:
                continue
            left_numeric = left.isdigit()
            right_numeric = right.isdigit()
            if left_numeric and right_numeric:
                return -1 if int(left) < int(right) else 1
            if left_numeric != right_numeric:
                return -1 if left_numeric else 1
            return -1 if left < right else 1
        if len(self.prerelease) == len(other.prerelease):
            return 0
        return -1 if len(self.prerelease) < len(other.prerelease) else 1

    def __lt__(self, other: object) -> bool:
        if not isinstance(other, Version):
            return NotImplemented
        return self._compare(other) < 0

    def __eq__(self, other: object) -> bool:
        if not isinstance(other, Version):
            return NotImplemented
        return self._compare(other) == 0


def parse_release_tag(tag: str) -> Version | None:
    """Parse only new-style ``vX.Y.Z[-pre]`` tags.

    Old tags intentionally have no ``v`` prefix and are ignored.
    """

    tag = tag.strip()
    if not tag.startswith("v"):
        return None
    try:
        return Version.parse(tag, require_v=True)
    except ValueError:
        return None


def parse_stage(version: Version) -> tuple[str, int] | None:
    if not version.prerelease:
        return None
    if len(version.prerelease) != 2:
        return None
    stage, number = version.prerelease
    if stage not in PRERELEASE_STAGES or not number.isdigit():
        return None
    return stage, int(number)


def sorted_versions(versions: Iterable[Version]) -> list[Version]:
    return sorted(set(versions))


def next_stable(latest: Version | None, release_type: str, *, first_baseline: str = "0.13.0") -> Version:
    if release_type not in {"major", "minor"}:
        raise ValueError("stable main releases must be major or minor")
    if latest is None:
        if release_type != "minor":
            raise ValueError("the first SemVer release is 0.13.0; select minor")
        return Version.parse(first_baseline)
    if release_type == "major":
        return Version(latest.major + 1, 0, 0)
    return Version(latest.major, latest.minor + 1, 0)


def next_prerelease(
    latest_stable: Version | None,
    *,
    base_type: str,
    stage: str,
    existing: Iterable[Version],
    first_baseline: str = "0.13.0",
) -> Version:
    if base_type not in {"major", "minor"}:
        raise ValueError("prerelease base must be major or minor")
    if stage not in PRERELEASE_STAGES:
        raise ValueError(f"unsupported prerelease stage: {stage}")

    base = next_stable(latest_stable, base_type, first_baseline=first_baseline)
    matching = [version for version in existing if version.base == base.base and version.prerelease]
    if any(version.is_stable and version.base == base.base for version in existing):
        raise ValueError(f"{base} is already stable")

    same_base = sorted_versions(matching)
    if not same_base:
        return Version(*base.base, (stage, "1"))

    highest = same_base[-1]
    highest_stage = parse_stage(highest)
    if highest_stage is None:
        raise ValueError(f"unsupported prerelease version: {highest}")
    highest_name, highest_number = highest_stage
    if PRERELEASE_STAGES[stage] < PRERELEASE_STAGES[highest_name]:
        raise ValueError(f"cannot go backwards from {highest_name} to {stage}")
    if PRERELEASE_STAGES[stage] > PRERELEASE_STAGES[highest_name] + 1:
        raise ValueError(f"cannot skip prerelease stages: {highest_name} -> {stage}")
    if stage == highest_name:
        return Version(*base.base, (stage, str(highest_number + 1)))
    return Version(*base.base, (stage, "1"))
