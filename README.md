# Outlands

A 1.12.2 mod loader. It replaces the old ForgeGradle based build with a self contained one: the MCP pipeline
(decompile, access transformers, cleanup, rename), the patch set, the loader sources, the binary patches, the
installer and the launcher pack are all produced from this repository.

`README-zh.md` is the Chinese version of this file.

## Requirements

* JDK 25 (`java -version`)
* Nothing else: the Gradle wrapper downloads Gradle itself, and the patch/decompile tooling comes from maven

## Building

```
./gradlew setup      # decompile + patch Minecraft (only needed once, and after patch changes)
./gradlew build      # compile the loader, reobfuscate, generate binary patches, package
```

Artifacts land in `projects/outlands/build/libs/`:

| File | What it is |
|---|---|
| `outlands-<version>.jar` | the loader ("universal") jar |
| `outlands-<version>-installer.jar` | Forge's installer program (GUI + `--installClient`/`--installServer`) carrying our `install_profile.json`, `version.json` and the universal jar |
| `outlands-<version>-sources.jar` | loader sources (what userdev consumers inject) |
| `outlands-<version>-userdev.jar` | userdev artifact for mod development setups |
| `outlands-<version>-srg.jar` | reobfuscated classes (consumed by userdev tooling) |
| `outlands-<version>.zip` / `outlands-<version>-local.zip` | MultiMC/Prism instance pack (`-local` carries the jar itself) |

`-Prelease` builds the launcher pack against the published maven URL instead of pointing at the local jar.

### Commit messages

Subjects are checked against `cliff.toml` before a commit is created: `type(scope): description`, with the types the
changelog groups or skips. The rules live in `.githooks/`, and `./gradlew installGitHooks` points `core.hooksPath` at
them - IntelliJ runs it as part of every Gradle sync, so opening the project is enough. CI checks the same rules for
what the hook cannot see (a `--no-verify` commit, and the PR title that GitHub turns into the squash message).

### Version

Outlands uses SemVer: `X.Y.Z`. The first SemVer release is `0.13.0`.

* Git tags use a `v` prefix: `v0.13.0`.
* Maven coordinates and R2 metadata use the plain version: `0.13.0`.
* `main` releases new major/minor versions only.
* Stable `X.Y.0` releases create a `release/X.Y` maintenance branch.
* Maintenance branches release patch versions only.
* Prereleases use `alpha.N`, `beta.N` or `rc.N` and never create a maintenance branch.

Local builds use the nearest reachable `vX.Y.Z` tag and append `-local`, for example `0.13.0-local`. Before the first
SemVer tag exists the fallback is `0.13.0-local`. CI passes the exact release version with
`-PreleaseVersion=<version>`; publishing a `-local` version is rejected.

During `0.x`, a minor release may contain incompatible changes. Patch releases are reserved for crashes,
unplayable states and security fixes.

## Dev runs

```
./gradlew runOutlandsClient
./gradlew runOutlandsServer
```

Both run out of `projects/outlands/run/`. The classpath is the project's runtime classpath (the mcp config's
libraries plus its `extra` jar for the resources inside the client jar), and FML is booted directly through
`net.minecraftforge.boot.MainClient` - no launcher sits in between, so nothing would fetch the vanilla assets.
`runOutlandsClient` downloads them first: the asset index and its 1305 objects (sounds, the 105 languages besides
`en_us`, the realms icons) go into `$GRADLE_USER_HOME/caches/outlands/assets`. It is a cache - fetched once, reused
afterwards, untouched by `clean` - and only the client run depends on it.

| Property | Meaning |
|---|---|
| `-PassetDirectory=<dir>` | Use an existing assets directory (a launcher's, for example) instead of downloading |
| `-PassetsRepo=<url>` | Object host, defaults to `https://resources.download.minecraft.net/` |
| `-PassetsConnections=<n>` | Parallel downloads, default 8 |

### GL pixel checks

After `setup`, run `./gradlew :outlands:glPixelChecks --args=4.6` for a real OpenGL compatibility context. This
opt-in check reads pixels from the window and a named render target; `test` and `build` need no GL driver. On
a headless Linux host with Mesa, set `SDL_VIDEO_DRIVER=offscreen EGL_PLATFORM=surfaceless LIBGL_ALWAYS_SOFTWARE=1`.
To exercise the minimum context on Mesa, also set `MESA_GL_VERSION_OVERRIDE=2.1 MESA_GLSL_VERSION_OVERRIDE=120`
and pass `--args=2.1`. To test the 2.1 path without sampler objects, add
`JAVA_TOOL_OPTIONS=-Dorg.lwjgl.opengl.extensionFilter=GL_ARB_sampler_objects` to that invocation. To exercise
3D GUI icons without packed 32-bit depth and stencil, filter `GL_ARB_depth_buffer_float` instead. On that path
the driver must provide 32-bit depth or explicitly reject the attachment combination. A missing or different
context fails rather than being skipped.

## Repository layout

| Path | Contents |
|---|---|
| `projects/mcpbase` | MCP layer: decompile, access transformers, mcpcleanup, patch application. Generates the two source trees below `projects/mcpbase/minecraft` and `.../patched` |
| `projects/outlands` | loader sources (compiled against the patched Minecraft), reobf, binary patches, packaging, userdev, installer, launcher pack |
| `patches/minecraft` | the patched Minecraft sources, as git-applyable patches |
| `templates` | `LoaderVersion.java`, filled in with the current version at build time |
| `buildSrc` | the build plugins/tasks (`top.outlands.gradle.*`) |
| `legacy/fg6` | the previous ForgeGradle 6 build scripts, kept for reference only |

Published coordinates for mod developers: `top.outlands:outlands:<version>` (plus the `userdev`, `installer`,
`sources`, `srg`, `dev-sources`, `devenv` and `mmc` classifiers), from `https://maven.outlands.top/releases`.
The `mmc` classifier is the launcher pack (`outlands-<version>-mmc.zip`), i.e. the same zip a release attaches.

## Maintaining patches

Minecraft sources are modified through `patches/minecraft/**.java.patch`. They are plain unified diffs with
`before/` + `after/` prefixes and full hunk headers, so `git apply -p2`, `patch -p2` and IDE tooling all understand
them.

* `./gradlew :outlands:checkPatches` verifies that every patch still applies
* `:mcpbase:makePatches` regenerates the patch set from `projects/mcpbase/patched`

The unpatched base is materialized next to the patched tree, both MCP named, both generated (gitignored) and both
removed by `:mcpbase:clean`:

| Path | Contents |
|---|---|
| `projects/mcpbase/minecraft` | the base, no patches applied (`:mcpbase:extractBase`) |
| `projects/mcpbase/patched` | `patches/minecraft` applied (`:mcpbase:applyPatches`) |

So a patch can be read as a diff without any tooling: `diff -ru projects/mcpbase/minecraft projects/mcpbase/patched`,
or the two directories can be compared side by side in an IDE. `:outlands` compiles the patched tree directly.

The base tree is registered as a source set of `:mcpbase` so IDEs index it (`compileMinecraftJava` is disabled -
nothing compiles it, `:outlands` already compiles the patched tree); that is also what gives its imports a
classpath to resolve against.

## Releasing (maintainers)

> Local builds resolve `mavenLocal()` before anything else, CI does not. Anything this build takes from the
> `top.outlands` fork (the ForgeDev plugin, the mavenizer, ...) has to be published to `maven.outlands.top`, or the
> release build will fail where a local one succeeds. `--init-script` with `mavenLocal` removed is a good way to
> reproduce CI locally.

Releases are created only through the **Release** workflow's **Workflow Dispatch** UI. Users need repository
`Write` permission or higher. There is no local `release` task and pushing a tag does not publish anything.

### Inputs

| Input | Meaning |
|---|---|
| `target_branch` | `main` or an existing `release/X.Y` branch |
| `release_type` | `major`, `minor`, `patch` or `prerelease` |
| `prerelease_stage` | `alpha`, `beta` or `rc` when `release_type=prerelease` |
| `prerelease_base` | `major` or `minor` when `release_type=prerelease` |
| `dry_run` | Validate and print the plan without building or publishing; defaults to `true` |
| `resume_version` | Continue an incomplete release, for example `0.13.1` |

The workflow runs from `main`, resolves `target_branch` to an exact commit, validates the version and sequence,
builds that commit, publishes Maven, creates the annotated tag, uploads R2 metadata and creates the GitHub Release.
Tags are never moved or deleted automatically.

### Branch policy

* `main`: `major` and `minor` stable releases, plus prereleases for the upcoming major/minor.
* `release/X.Y`: patch releases for that exact `X.Y` line only.
* A stable `X.Y.0` release creates `release/X.Y` at the tag commit.
* Prereleases and patch releases never create a branch.
* Official maintenance actively targets the newest stable line. Older lines remain open for community PRs.

Before a new main-line stable release, CI rejects the release if any maintenance-branch fixes are missing from
`main`. Maintenance releases also open a forward-port PR automatically; all forward-port PRs require human review.

### Changelog and update metadata

Release notes are generated entirely by [git-cliff](https://git-cliff.org) from conventional commits. The same
Markdown is used for the GitHub Release body and the versioned R2 object:

```text
https://updates.arcseekers.com/changelog/<version>.md
```

The existing `CHANGELOG.md` is frozen as a historical snapshot and is no longer updated by CI. Update-checker and
channel metadata are generated in CI and uploaded to R2; they are not stored in this repository.

### CI secrets and variables

* `OUTLANDS_MAVEN_TOKEN` — Maven publishing token. The user name `fg` is not secret.
* `MDK_DISPATCH_TOKEN` — fine-grained PAT for `Project-Outlands/MDK-Unimined`; used by the final release step.
* `AWS_ACCESS_KEY_ID` — R2 S3 access key.
* `AWS_SECRET_ACCESS_KEY` — R2 S3 secret key.
* `AWS_ENDPOINT_URL` — R2 S3 endpoint URL.

The R2 bucket is `outlands-manifest`.

### Resuming a failed release

If a release fails after Maven publication or tag creation, rerun the same workflow with `resume_version` set to
the plain SemVer version. The workflow is idempotent: existing artifacts and tags are verified rather than moved,
and completed steps are skipped. Never delete a tag to retry a release.
