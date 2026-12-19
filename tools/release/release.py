#!/usr/bin/env python3
"""CI release tooling for Outlands.

The workflow is the only release entry point.  This script deliberately keeps all
version policy in CI: local Gradle builds only need a readable development
version, while this tool allocates releases, validates tags and renders the R2
metadata consumed by the download page and update checker.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from semver import Version, next_prerelease, next_stable, parse_release_tag, parse_stage


DEFAULT_PUBLIC_BASE = "https://updates.arcseekers.com"
DEFAULT_MAVEN_METADATA = "https://maven.outlands.top/releases/top/outlands/outlands/maven-metadata.xml"
DEFAULT_MIRROR_BASE = "https://maven.arcseekers.com/releases/top/outlands/outlands"
DEFAULT_GITHUB_REPOSITORY = "Project-Outlands/Outlands"
FIRST_BASELINE = "0.13.0"


class ReleaseError(RuntimeError):
    pass


def run(command: list[str], *, cwd: Path | None = None, check: bool = True) -> subprocess.CompletedProcess[str]:
    result = subprocess.run(command, cwd=cwd, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check and result.returncode != 0:
        raise ReleaseError(f"command failed ({result.returncode}): {' '.join(command)}\n{result.stderr.strip()}")
    return result


def git(*args: str, cwd: Path | None = None, check: bool = True) -> subprocess.CompletedProcess[str]:
    return run(["git", *args], cwd=cwd, check=check)


def git_text(*args: str, cwd: Path | None = None) -> str:
    return git(*args, cwd=cwd).stdout.strip()


def fetch_json(url: str, *, missing_ok: bool = True) -> dict[str, Any] | None:
    request = urllib.request.Request(url, headers={"User-Agent": "Outlands-Release-CI/1.0"})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as error:
        if missing_ok and error.code == 404:
            return None
        raise ReleaseError(f"cannot read {url}: HTTP {error.code}") from error
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as error:
        raise ReleaseError(f"cannot read {url}: {error}") from error


def write_json(path: Path, value: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def read_json(path: str | Path | None, url: str | None = None) -> dict[str, Any] | None:
    if path:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    if url:
        return fetch_json(url)
    return None


def utc_now() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def parse_branch(branch: str) -> tuple[str, tuple[int, int] | None]:
    if branch == "main":
        return "main", None
    match = re.fullmatch(r"release/(0|[1-9]\d*)\.(0|[1-9]\d*)", branch)
    if not match:
        raise ReleaseError(f"unsupported release branch: {branch!r}; expected main or release/X.Y")
    return "release", (int(match.group(1)), int(match.group(2)))


def new_style_tags(sha: str) -> list[Version]:
    tags: list[Version] = []
    for tag in git_text("tag", "--merged", sha).splitlines():
        version = parse_release_tag(tag)
        if version is not None:
            tags.append(version)
    return tags


def all_new_style_tags() -> list[Version]:
    tags: list[Version] = []
    for tag in git_text("tag", "--list", "v*").splitlines():
        version = parse_release_tag(tag)
        if version is not None:
            tags.append(version)
    return tags


def index_releases(index: dict[str, Any] | None) -> list[dict[str, Any]]:
    if not index:
        return []
    releases = index.get("releases", [])
    if not isinstance(releases, list):
        raise ReleaseError("release-index.json has a non-list 'releases' field")
    return [entry for entry in releases if isinstance(entry, dict) and entry.get("version")]


def index_versions(index: dict[str, Any] | None, *, branch: str | None = None) -> list[Version]:
    versions: list[Version] = []
    for entry in index_releases(index):
        if branch is not None and entry.get("branch") != branch:
            continue
        try:
            versions.append(Version.parse(str(entry["version"])))
        except ValueError:
            continue
    return versions


def maven_versions(url: str) -> set[str]:
    request = urllib.request.Request(url, headers={"User-Agent": "Outlands-Release-CI/1.0"})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            root = ET.fromstring(response.read())
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return set()
        raise ReleaseError(f"cannot read Maven metadata: HTTP {error.code}") from error
    except (urllib.error.URLError, TimeoutError, ET.ParseError) as error:
        raise ReleaseError(f"cannot read Maven metadata: {error}") from error
    return {node.text.strip() for node in root.findall("./versioning/versions/version") if node.text}


def tag_commit(tag: str) -> str | None:
    result = git("rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}", check=False)
    return result.stdout.strip() if result.returncode == 0 else None


def is_ancestor(ancestor: str, descendant: str) -> bool:
    return git("merge-base", "--is-ancestor", ancestor, descendant, check=False).returncode == 0


def previous_release_tag(sha: str, current_tag: str, branch: str) -> str:
    line = parse_branch(branch)[1]
    new_candidates: list[Version] = []
    legacy_candidates: list[str] = []
    tags = git_text("tag", "--merged", sha, "--sort=-creatordate").splitlines()
    for tag in tags:
        if tag == current_tag:
            continue
        version = parse_release_tag(tag)
        if version is not None:
            if line is None or version.base[:2] == line:
                new_candidates.append(version)
        elif line is None and re.fullmatch(r"\d{4}\.\d{2}\.\d{2}(?:-\d+)?", tag):
            # The first SemVer release starts after the last CalVer release, not at the repository root.
            legacy_candidates.append(tag)
    if new_candidates:
        return max(new_candidates).tag
    if legacy_candidates:
        return legacy_candidates[0]
    return git_text("rev-list", "--max-parents=0", sha).splitlines()[0]


def validate_release(args: argparse.Namespace) -> dict[str, Any]:
    branch = args.target_branch
    branch_kind, line = parse_branch(branch)
    sha = args.sha or git_text("rev-parse", branch)
    if not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ReleaseError(f"invalid commit SHA: {sha!r}")

    index = read_json(args.index_file, args.index_url)
    remote_versions = index_versions(index)
    published_versions = set() if args.skip_maven else maven_versions(args.maven_metadata_url)
    reachable = new_style_tags(sha)
    all_tags = all_new_style_tags()

    known = set(remote_versions) | set(all_tags) | {
        Version.parse(value)
        for value in published_versions
        if value.startswith(tuple("0123456789"))
        and "+" not in value
        and not re.fullmatch(r"\d{4}\.\d{2}\.\d{2}(?:-\d+)?", value)
    }

    def allocate_version() -> Version:
        if branch_kind == "main":
            main_remote = index_versions(index, branch="main")
            existing = sorted(set(reachable + main_remote))
            latest_stable = max((entry for entry in existing if entry.is_stable), default=None)
            if args.release_type == "prerelease":
                version = next_prerelease(
                    latest_stable,
                    base_type=args.prerelease_base,
                    stage=args.prerelease_stage,
                    existing=existing,
                    first_baseline=FIRST_BASELINE,
                )
            else:
                version = next_stable(latest_stable, args.release_type, first_baseline=FIRST_BASELINE)
            if version.is_stable:
                base_prereleases = [entry for entry in existing if entry.base == version.base and entry.prerelease]
                if base_prereleases:
                    highest_prerelease = max(base_prereleases)
                    highest_stage = parse_stage(highest_prerelease)
                    if highest_stage is None or highest_stage[0] != "rc":
                        raise ReleaseError(
                            f"cannot promote {highest_prerelease} to stable; the prerelease line must reach rc first"
                        )
            return version

        if line is None:
            raise ReleaseError("release branch line was not resolved")
        if args.release_type != "patch":
            raise ReleaseError(f"{branch} can only publish patch releases")
        major, minor = line
        baseline_tag = f"v{major}.{minor}.0"
        baseline_commit = tag_commit(baseline_tag)
        if baseline_commit is None:
            raise ReleaseError(f"{branch} has no baseline tag {baseline_tag}")
        if not is_ancestor(baseline_commit, sha):
            raise ReleaseError(f"{baseline_tag} is not an ancestor of {sha}")
        line_versions = [
            entry
            for entry in set(reachable + index_versions(index, branch=branch))
            if entry.major == major and entry.minor == minor
        ]
        stable = [entry for entry in line_versions if entry.is_stable]
        if not stable:
            raise ReleaseError(f"no stable {major}.{minor}.x release found for {branch}")
        latest = max(stable)
        return Version(major, minor, latest.patch + 1)

    resume = (args.resume_version or "").strip()
    if resume:
        version = Version.parse(resume)
        if version not in known:
            expected = allocate_version()
            if version != expected:
                raise ReleaseError(
                    f"resume version {version} is not the next expected version {expected}; "
                    "use resume only for an incomplete release"
                )
    else:
        version = allocate_version()

    if version.prerelease:
        stage = parse_stage(version)
        if stage is None:
            raise ReleaseError(f"unsupported prerelease version: {version}")
        if stage[0] not in {"alpha", "beta", "rc"}:
            raise ReleaseError(f"unsupported prerelease stage: {stage[0]}")

    if branch_kind == "main":
        if version.patch != 0:
            raise ReleaseError(f"main cannot publish patch version {version}; use release/{version.major}.{version.minor}")
    else:
        if line is None or version.base[:2] != line:
            raise ReleaseError(f"{version} does not belong to {branch}")
        if version.prerelease:
            raise ReleaseError(f"{branch} cannot publish prereleases; prereleases are main-only")

    if not resume and version in known:
        raise ReleaseError(f"version {version} is already tagged or published")
    if resume:
        existing_commit = tag_commit(version.tag)
        if existing_commit is not None and existing_commit != sha:
            raise ReleaseError(f"{version.tag} points at {existing_commit}, not {sha}")

    channel = "prerelease" if version.prerelease else "stable"
    create_branch = bool(branch_kind == "main" and version.is_stable)
    result = {
        "version": str(version),
        "tag": version.tag,
        "branch": branch,
        "sha": sha,
        "channel": channel,
        "release_type": args.release_type,
        "resume": bool(resume),
        "create_branch": create_branch,
        "maintenance_branch": f"release/{version.major}.{version.minor}" if create_branch else "",
        "previous_tag": previous_release_tag(sha, version.tag, branch),
    }
    return result


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def artifact_entry(url: str, path: Path) -> dict[str, Any]:
    return {"url": url, "size": path.stat().st_size, "sha256": sha256(path)}


def render_release(args: argparse.Namespace) -> dict[str, Any]:
    version = Version.parse(args.version)
    output = Path(args.output_dir)
    mirror = args.mirror_base.rstrip("/")
    version_path = f"{version}/{Path(args.universal_jar).name}"
    artifacts: dict[str, Any] = {
        "universal": artifact_entry(f"{mirror}/{version_path}", Path(args.universal_jar)),
        "installer": artifact_entry(
            f"{mirror}/{version}/outlands-{version}-installer.jar", Path(args.installer_jar)
        ),
        "mmc": artifact_entry(f"{mirror}/{version}/outlands-{version}-mmc.zip", Path(args.mmc_zip)),
    }
    manifest = {
        "schema": 1,
        "version": str(version),
        "tag": version.tag,
        "channel": args.channel,
        "releasedAt": args.released_at or utc_now(),
        "minecraft": args.minecraft,
        "branch": args.branch,
        "commit": args.sha,
        "changelog": f"{args.public_base.rstrip('/')}/changelog/{version}.md",
        "artifacts": artifacts,
        "githubRelease": f"https://github.com/{args.github_repository}/releases/tag/{version.tag}",
    }
    write_json(output / "versions" / f"{version}.json", manifest)
    changelog_target = output / "changelog" / f"{version}.md"
    changelog_target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(args.changelog, changelog_target)
    return manifest


def verify_maven(args: argparse.Namespace) -> None:
    version = Version.parse(args.version)
    base = args.mirror_base.rstrip("/")
    artifacts = [
        ("universal", Path(args.universal_jar), f"{base}/{version}/{Path(args.universal_jar).name}"),
        ("installer", Path(args.installer_jar), f"{base}/{version}/outlands-{version}-installer.jar"),
        ("mmc", Path(args.mmc_zip), f"{base}/{version}/outlands-{version}-mmc.zip"),
    ]
    for name, local_path, url in artifacts:
        request = urllib.request.Request(url, headers={"User-Agent": "Outlands-Release-CI/1.0"})
        digest = hashlib.sha256()
        size = 0
        with urllib.request.urlopen(request, timeout=180) as response:
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                size += len(chunk)
                digest.update(chunk)
        local_size = local_path.stat().st_size
        local_digest = sha256(local_path)
        if size != local_size or digest.hexdigest() != local_digest:
            raise ReleaseError(
                f"Maven artifact mismatch for {name}: "
                f"local={local_size}/{local_digest}, maven={size}/{digest.hexdigest()}"
            )
        print(f"Maven {name} matches {local_size}/{local_digest}")


def update_index(args: argparse.Namespace) -> dict[str, Any]:
    current = read_json(args.current_index, args.index_url) or {"schema": 1, "releases": []}
    releases = index_releases(current)
    manifest = json.loads(Path(args.manifest).read_text(encoding="utf-8"))
    releases = [entry for entry in releases if entry.get("version") != manifest["version"]]
    releases.append(manifest)
    releases.sort(key=lambda entry: Version.parse(str(entry["version"])))
    result = {"schema": 1, "releases": releases}
    write_json(Path(args.output), result)
    return result


def channel_document(version: Version, *, updated_at: str | None = None) -> dict[str, Any]:
    return {"schema": 1, "version": str(version), "tag": version.tag, "updatedAt": updated_at or utc_now()}


def load_channel(path: str | None, url: str | None) -> Version | None:
    if path and not Path(path).exists():
        return None
    document = read_json(path, url)
    if not document or not document.get("version"):
        return None
    return Version.parse(str(document["version"]))


def update_channels(args: argparse.Namespace) -> dict[str, Any]:
    version = Version.parse(args.version)
    output = Path(args.output_dir)
    latest = load_channel(args.latest_file, args.latest_url)
    recommended = load_channel(args.recommended_file, args.recommended_url)
    prerelease = load_channel(args.prerelease_file, args.prerelease_url)

    if args.channel == "prerelease":
        if version.is_stable:
            raise ReleaseError("prerelease channel update requires a prerelease version")
        prerelease = max(prerelease, version) if prerelease else version
    else:
        if not version.is_stable:
            raise ReleaseError("stable channel update requires a stable version")
        latest = max(latest, version) if latest else version
        if recommended is not None and recommended.base[:2] == version.base[:2]:
            recommended = max(recommended, version)

    documents = {
        "latest": channel_document(latest) if latest else None,
        "recommended": channel_document(recommended) if recommended else None,
        "prerelease": channel_document(prerelease) if prerelease else None,
    }
    for name, document in documents.items():
        if document is not None:
            write_json(output / f"{name}.json", document)
    return documents


def promote_recommended(args: argparse.Namespace) -> dict[str, Any]:
    version = Version.parse(args.tag)
    if not version.is_stable:
        raise ReleaseError(f"cannot recommend prerelease {version}")
    current = load_channel(args.recommended_file, args.recommended_url)
    if current is not None and version <= current:
        raise ReleaseError(f"{version} is not newer than current recommended {current}")
    document = channel_document(version)
    write_json(Path(args.output), document)
    return document


def render_forge(args: argparse.Namespace) -> dict[str, Any]:
    latest = load_channel(args.latest_file, args.latest_url)
    recommended = load_channel(args.recommended_file, args.recommended_url)
    if latest is None:
        raise ReleaseError("latest channel is empty")
    promos = {f"{args.minecraft}-latest": str(latest)}
    if recommended is not None:
        promos[f"{args.minecraft}-recommended"] = str(recommended)
    releases: dict[str, str] = {}
    index = read_json(args.index_file, args.index_url)
    for entry in index_releases(index):
        try:
            version = Version.parse(str(entry["version"]))
        except ValueError:
            continue
        if version.is_stable:
            releases[str(version)] = str(entry.get("changelog", ""))
    document = {
        "homepage": args.homepage,
        "promos": promos,
        args.minecraft: releases,
    }
    write_json(Path(args.output), document)
    return document


def normalize_r2_endpoint(value: str | None) -> str:
    endpoint = (value or "").strip().strip("\"'")
    if not endpoint:
        raise ReleaseError("R2_ENDPOINT or AWS_ENDPOINT_URL is not set")
    if re.fullmatch(r"[0-9a-fA-F]{32}", endpoint):
        endpoint = f"https://{endpoint}.r2.cloudflarestorage.com"
    elif not endpoint.startswith(("http://", "https://")):
        endpoint = "https://" + endpoint
    parsed = urlparse(endpoint)
    if (
        parsed.scheme != "https"
        or not re.fullmatch(r"[a-z0-9-]+\.r2\.cloudflarestorage\.com", parsed.hostname or "")
        or parsed.path not in {"", "/"}
        or parsed.params
        or parsed.query
        or parsed.fragment
    ):
        raise ReleaseError(
            "R2 endpoint must be the S3 API URL https://<ACCOUNT_ID>.r2.cloudflarestorage.com; "
            f"got {endpoint!r}"
        )
    return endpoint.rstrip("/")


def normalize_content_type(content_type: str) -> str:
    """Declare UTF-8 for text uploads unless the caller selected a charset."""
    media_type, *parameters = content_type.split(";", 1)
    if media_type.strip().lower().startswith("text/") and not any(
        parameter.strip().lower().startswith("charset=") for parameter in parameters
    ):
        return f"{content_type.strip()}; charset=utf-8"
    return content_type


def r2_client():
    try:
        import boto3  # type: ignore
    except ImportError as error:
        raise ReleaseError("boto3 is required for R2 operations; install it with 'python3 -m pip install boto3'") from error
    bucket = os.environ.get("R2_BUCKET")
    if not bucket:
        raise ReleaseError("R2_BUCKET is not set")
    endpoint = normalize_r2_endpoint(os.environ.get("R2_ENDPOINT") or os.environ.get("AWS_ENDPOINT_URL"))
    return boto3.client(
        "s3",
        endpoint_url=endpoint,
        region_name=os.environ.get("AWS_REGION", "auto"),
        aws_access_key_id=os.environ.get("AWS_ACCESS_KEY_ID"),
        aws_secret_access_key=os.environ.get("AWS_SECRET_ACCESS_KEY"),
    ), bucket


def r2_check(args: argparse.Namespace) -> None:
    client, bucket = r2_client()
    client.head_bucket(Bucket=bucket)
    print(f"R2 bucket {bucket} is reachable")


def r2_put(args: argparse.Namespace) -> None:
    client, bucket = r2_client()
    extra: dict[str, str] = {}
    if args.content_type:
        extra["ContentType"] = normalize_content_type(args.content_type)
    if args.cache_control:
        extra["CacheControl"] = args.cache_control
    client.upload_file(str(Path(args.file).resolve()), bucket, args.key, ExtraArgs=extra or None)


def r2_get(args: argparse.Namespace) -> None:
    client, bucket = r2_client()
    target = Path(args.output)
    target.parent.mkdir(parents=True, exist_ok=True)
    try:
        client.download_file(bucket, args.key, str(target))
    except Exception as error:
        response = getattr(error, "response", {})
        if response.get("Error", {}).get("Code") in {"404", "NoSuchKey", "NotFound"}:
            raise SystemExit(1)
        raise


def r2_exists(args: argparse.Namespace) -> None:
    client, bucket = r2_client()
    try:
        client.head_object(Bucket=bucket, Key=args.key)
    except Exception as error:
        response = getattr(error, "response", {})
        if response.get("Error", {}).get("Code") in {"404", "NoSuchKey", "NotFound"}:
            raise SystemExit(1)
        raise
    print("present")


def r2_set_cors(args: argparse.Namespace) -> None:
    client, bucket = r2_client()
    rules = json.loads(Path(args.file).read_text(encoding="utf-8"))
    client.put_bucket_cors(Bucket=bucket, CORSConfiguration={"CORSRules": rules})
    print(f"CORS updated for {bucket}")


def emit_github_outputs(values: dict[str, Any], path: str | None) -> None:
    if not path:
        return
    with Path(path).open("a", encoding="utf-8") as handle:
        for key, value in values.items():
            if isinstance(value, bool):
                value = "true" if value else "false"
            handle.write(f"{key}={value}\n")


def validate_command(args: argparse.Namespace) -> dict[str, Any]:
    result = validate_release(args)
    emit_github_outputs(result, args.github_output)
    return result


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    validate = sub.add_parser("validate", help="allocate and validate a release version")
    validate.add_argument("--target-branch", required=True)
    validate.add_argument("--sha")
    validate.add_argument("--release-type", required=True, choices=["major", "minor", "patch", "prerelease"])
    validate.add_argument("--prerelease-stage", choices=["alpha", "beta", "rc"])
    validate.add_argument("--prerelease-base", choices=["major", "minor"])
    validate.add_argument("--resume-version", default="")
    validate.add_argument("--index-file")
    validate.add_argument("--index-url", default=f"{DEFAULT_PUBLIC_BASE}/release-index.json")
    validate.add_argument("--maven-metadata-url", default=DEFAULT_MAVEN_METADATA)
    validate.add_argument("--skip-maven", action="store_true")
    validate.add_argument("--github-output")
    validate.set_defaults(func=validate_command)

    render = sub.add_parser("render-release", help="render an immutable version manifest and changelog")
    render.add_argument("--version", required=True)
    render.add_argument("--branch", required=True)
    render.add_argument("--sha", required=True)
    render.add_argument("--channel", required=True, choices=["stable", "prerelease"])
    render.add_argument("--released-at")
    render.add_argument("--minecraft", default="1.12.2")
    render.add_argument("--universal-jar", required=True)
    render.add_argument("--installer-jar", required=True)
    render.add_argument("--mmc-zip", required=True)
    render.add_argument("--changelog", required=True)
    render.add_argument("--output-dir", required=True)
    render.add_argument("--public-base", default=DEFAULT_PUBLIC_BASE)
    render.add_argument("--mirror-base", default=DEFAULT_MIRROR_BASE)
    render.add_argument("--github-repository", default=DEFAULT_GITHUB_REPOSITORY)
    render.set_defaults(func=render_release)

    verify = sub.add_parser("verify-maven", help="verify Maven artifacts match the local build by size and SHA256")
    verify.add_argument("--version", required=True)
    verify.add_argument("--universal-jar", required=True)
    verify.add_argument("--installer-jar", required=True)
    verify.add_argument("--mmc-zip", required=True)
    verify.add_argument("--mirror-base", default=DEFAULT_MIRROR_BASE)
    verify.set_defaults(func=verify_maven)

    index = sub.add_parser("update-index", help="add a release to release-index.json")
    index.add_argument("--manifest", required=True)
    index.add_argument("--current-index")
    index.add_argument("--index-url", default=f"{DEFAULT_PUBLIC_BASE}/release-index.json")
    index.add_argument("--output", required=True)
    index.set_defaults(func=update_index)

    channels = sub.add_parser("update-channels", help="update latest/recommended/prerelease pointers")
    channels.add_argument("--version", required=True)
    channels.add_argument("--channel", required=True, choices=["stable", "prerelease"])
    channels.add_argument("--output-dir", required=True)
    channels.add_argument("--latest-file")
    channels.add_argument("--latest-url", default=f"{DEFAULT_PUBLIC_BASE}/channels/latest.json")
    channels.add_argument("--recommended-file")
    channels.add_argument("--recommended-url", default=f"{DEFAULT_PUBLIC_BASE}/channels/recommended.json")
    channels.add_argument("--prerelease-file")
    channels.add_argument("--prerelease-url", default=f"{DEFAULT_PUBLIC_BASE}/channels/prerelease.json")
    channels.set_defaults(func=update_channels)

    promote = sub.add_parser("promote", help="promote an existing stable tag to recommended")
    promote.add_argument("--tag", required=True)
    promote.add_argument("--recommended-file")
    promote.add_argument("--recommended-url", default=f"{DEFAULT_PUBLIC_BASE}/channels/recommended.json")
    promote.add_argument("--output", required=True)
    promote.set_defaults(func=promote_recommended)

    forge = sub.add_parser("render-forge", help="render the Forge-compatible update JSON")
    forge.add_argument("--minecraft", default="1.12.2")
    forge.add_argument("--homepage", default="https://github.com/Project-Outlands/Outlands")
    forge.add_argument("--latest-file")
    forge.add_argument("--latest-url", default=f"{DEFAULT_PUBLIC_BASE}/channels/latest.json")
    forge.add_argument("--recommended-file")
    forge.add_argument("--recommended-url", default=f"{DEFAULT_PUBLIC_BASE}/channels/recommended.json")
    forge.add_argument("--index-file")
    forge.add_argument("--index-url", default=f"{DEFAULT_PUBLIC_BASE}/release-index.json")
    forge.add_argument("--output", required=True)
    forge.set_defaults(func=render_forge)

    put = sub.add_parser("r2-put", help="upload a file to R2")
    put.add_argument("--key", required=True)
    put.add_argument("--file", required=True)
    put.add_argument("--content-type")
    put.add_argument("--cache-control")
    put.set_defaults(func=r2_put)

    get = sub.add_parser("r2-get", help="download a file from R2")
    get.add_argument("--key", required=True)
    get.add_argument("--output", required=True)
    get.set_defaults(func=r2_get)

    exists = sub.add_parser("r2-exists", help="check whether an R2 object exists")
    exists.add_argument("--key", required=True)
    exists.set_defaults(func=r2_exists)

    check = sub.add_parser("r2-check", help="validate R2 endpoint, credentials and bucket access")
    check.set_defaults(func=r2_check)

    cors = sub.add_parser("r2-set-cors", help="apply a bucket CORS configuration")
    cors.add_argument("--file", required=True)
    cors.set_defaults(func=r2_set_cors)
    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    try:
        result = args.func(args)
        if result is not None:
            print(json.dumps(result, indent=2, ensure_ascii=False))
        return 0
    except (ReleaseError, ValueError, OSError, KeyError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
