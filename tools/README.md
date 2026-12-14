# tools

## `jfr-startup.py` + `startup.jfc`

Breaks a startup down into the phases that produced its wall clock: how much time went to mod
discovery, construct / preInit / init, model loading and texture stitching, how much of each
phase was spent inside class transformers, how much of the wall clock was the loading screen
waiting for the display, and which other threads were working at the same time.

The recording is cut at the first main-loop sample, so a recording that runs until the game is
closed does not get dominated by gameplay.

```bash
# record (the settings file must be an absolute path for launchers)
-XX:StartFlightRecording=filename=/tmp/startup.jfr,settings=/home/gba/workspace/Outlands/tools/startup.jfc,dumponexit=true,maxsize=512m
-XX:+UnlockDiagnosticVMOptions -XX:+DebugNonSafepoints

# report
tools/jfr-startup.py /tmp/startup.jfr
tools/jfr-startup.py /tmp/startup.jfr --classes      # where the defined classes came from
tools/jfr-startup.py /tmp/startup.jfr --leaf 12      # more frames per phase
tools/jfr-startup.py /tmp/startup.jfr --timeline 0   # no per-second timeline
```

What the output means:

* **composition** — the window is split into `on CPU`, `GC pauses`, and the off-CPU states
  `sleeping` / `parking` / `waiting` / `blocked`. On-CPU time comes from `jdk.ThreadCPULoad` (the
  OS's thread clocks), which is why it is a real number and not `samples * period`: the method
  sampler drops most of its ticks once several threads are runnable at once, so a raw sample
  count under-reports by 20-30% on a real startup. The phase split is then scaled onto that
  measured CPU time.

  One trap: `ThreadCPULoad` reports load relative to the whole machine, not to one core — a
  thread burning one core flat reports `8.3%` on a 12-core box — so the percentages are scaled by
  the CPU count (from `jdk.CPUInformation`, or `--cores`). Without that the report claims the main
  thread used 2 s of CPU across a 33 s startup.
* **off-CPU, by label and site** — where the thread slept, parked, waited or blocked, with the
  leaf frame of each event, because "the main thread slept 12 s" is only useful with the call site.
* **on-CPU time by phase** — `transform` is the share of that phase's CPU that was inside a class
  transformer.
* **every thread, by phase** — anything besides the main thread above 0.2 s is parallel work:
  parallel jar parsing, the splash thread, the integrated server, resource reload workers.
* **GC / file read / file write** are taken from their own events, not inferred from samples.

Phases are matched by frame name as the runtime spells it. Forge/Cleanroom code keeps its source
names in a production launch, vanilla code does not (`Minecraft.runGameLoop` is
`Minecraft.func_71411_J`), so the marker table carries both spellings for vanilla methods and only
the class name for vanilla classes. If a phase shows up as `other` or `unclassified` with real
time in it, the top frames under it say which marker is missing.

Read the totals, not the per-frame shares. JFR's method sampler takes its sample when the target
thread reaches a safepoint poll, so short methods that are called very often collect more samples
than the time they hold: `-XX:+DebugNonSafepoints` makes the *stack* accurate, it does not move the
sample point. A measured example - removing `ClassValue` lookups from event dispatch deleted 3.4 s
of sampled time (12.4% -> 0.6% of samples) while the startup's CPU time moved by 0.3 s and its wall
clock by about 1 s. Per-frame numbers compare one build against another; the CPU total from
`ThreadCPULoad` and the window clock are what a change is actually worth.

Sampling: 5 ms for both the Java and the native method sampler. The two are complementary — a
thread in Java produces `jdk.ExecutionSample`, a thread inside a native method produces
`jdk.NativeMethodSample`, so `samples * period` per thread adds up to its lifetime. The period is
measured back out of the recording rather than assumed.

`startup.jfc` also records `jdk.ClassLoad` with stacks, which is what makes `--classes` useful
and can produce a file of tens of MB. To drop it, append `,jdk.ClassLoad#enabled=false` to the
`StartFlightRecording` options.

The class and method names come out as the runtime spells them: `func_110993_a` rather than
`uploadTextureImageSubImpl` unless the recording was made in a development run. `tools/mc-srg-lookup`
(the skill of the same name) or the `srg2mcp.tsrg` under `projects/outlands/build/mappings/`
translate them.

## `jfr-alloc.py`

Sums a JFR recording's allocation samples into three tables: what was allocated, where, and — for one class — who
asked for it. The numbers are sampled and weighted by JFR, so they compare runs of the same settings; they are not a
heap measurement.

```bash
# the three tables
tools/jfr-alloc.py /tmp/outlands.jfr

# one class, broken down by its callers (the shape used to find EnderIO and IC2 in ItemStack allocations)
tools/jfr-alloc.py /tmp/outlands.jfr --class net.minecraft.item.ItemStack

# GC instead: pause percentiles and heap configuration
tools/jfr-alloc.py /tmp/outlands.jfr --gc
```

Make the recording with:

```
-XX:StartFlightRecording=filename=/tmp/outlands.jfr,settings=profile,dumponexit=true
```

`profile` is what samples allocations; `dumponexit=true` is what makes the file appear when the game is closed
normally. The `jfr` tool from the same JDK must be on `PATH` or under `JAVA_HOME/bin`.

## `scan-state-api.py`

Scans mod jars for references to the block-state / meta / id APIs and reports how many call sites
and how many mods use each. It sizes the blast radius of changing how states are identified.

```bash
tools/scan-state-api.py                       # every Prism instance found
tools/scan-state-api.py ~/.local/share/PrismLauncher/instances/SoS-TD
```

## `release/`

CI-only release tooling. The workflow is the only release entry point; these scripts allocate SemVer versions,
validate branch/tag policy, render R2 metadata and upload objects.

```bash
# run the unit/integration tests
python3 -m unittest discover -s tools/release -p 'test_*.py' -v

# inspect the next main-line release without touching remote state
python3 tools/release/release.py validate \
  --target-branch main --release-type minor --skip-maven

# validate R2 endpoint, credentials and bucket access before a release
python3 tools/release/release.py r2-check

# verify the published Maven files match the local build
python3 tools/release/release.py verify-maven --help

# render a version manifest from built artifacts
python3 tools/release/release.py render-release --help
```

R2 operations require `boto3` plus `R2_BUCKET`, `R2_ENDPOINT`, `AWS_ACCESS_KEY_ID` and
`AWS_SECRET_ACCESS_KEY`. `AWS_REGION` defaults to `auto`. CI uses the `outlands-manifest` bucket and maps the
`AWS_ENDPOINT_URL` secret to `R2_ENDPOINT` for the script. The endpoint may be a bare 32-character account ID, an
S3 hostname, or the full HTTPS URL; the script normalizes all three forms.
