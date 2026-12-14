#!/usr/bin/env python3
"""Break a startup JFR recording down into the phases that produced its wall clock.

Usage:
  tools/jfr-startup.py /tmp/startup.jfr
  tools/jfr-startup.py /tmp/startup.jfr --thread main --leaf 10
  tools/jfr-startup.py /tmp/startup.jfr --classes
  tools/jfr-startup.py /tmp/startup.jfr --timeline 0

Record with tools/startup.jfc; the exact JVM arguments are in tools/README.md. The tool reads the
text output of `jfr print`, so the `jfr` binary from the same JDK must be on PATH or under
JAVA_HOME.

Three sources are combined, and they answer different questions:

  * jdk.ExecutionSample + jdk.NativeMethodSample say *where* the thread was. Their samples are
    proportional to time but the sampler cannot keep up when several threads are runnable, so
    their total is a lower bound.
  * jdk.ThreadCPULoad says *how much* CPU the thread actually used, per second. That is the
    denominator: the samples are scaled to it, which keeps the phase split and fixes the
    absolute seconds.
  * jdk.ThreadSleep / ThreadPark / JavaMonitorWait / JavaMonitorEnter say what the rest of the
    window was. The sampler never sees those, because it only samples threads that are running.

The window ends at the first runGameLoop/runTick sample, so a recording that runs until the game
is closed does not end up dominated by gameplay.
"""

from __future__ import annotations

import argparse
import collections
import os
import re
import shutil
import subprocess
import sys

# --- phases -------------------------------------------------------------------------------------
#
# Names are matched as the runtime spells them. Forge/Cleanroom code keeps its source names in a
# production launch, vanilla code does not: `Minecraft.runGameLoop` is `Minecraft.func_71411_J`
# there, so vanilla methods need both spellings while vanilla classes only need the class name.
#
# A sample is attributed to the innermost frame matching a tier-1 rule. Tier 2 and 3 apply only
# when no tier-1 frame is on the stack, so "preInit spent time inside a transformer" stays preInit
# with the transformer share in its own column, instead of fragmenting the phase.

TIER1 = [
    ("model/texture", (
        "ModelLoader.", "ModelLoaderRegistry.", "ModelBakery.", "ModelManager.",
        "BlockModelShapes.", "TextureMap.", "TextureUtil.", "Stitcher", "VariantLoader.",
        "OBJModel.", "MultiModel.", "ItemModelMesher",
    )),
    ("preInit", ("Loader.preinitializeMods",)),
    ("init", ("Loader.initializeMods",)),
    ("postInit", ("Loader.postInitializeMods", "Loader.loadingComplete")),
    # LoadController is deliberately absent: it dispatches preInit and init too, and being the
    # innermost frame it would swallow both phases into "construct".
    ("construct", (
        "Loader.loadMods", "FMLModContainer.constructMod", "Loader.initializeLoader",
        "ModAPIManager.", "Loader.sortModList", "Loader.identifyDuplicates",
        "Loader.setupTestHarness",
    )),
    ("discovery", (
        "ModDiscoverer", "LoadIndex", "RecordFile", "JarScan", "ParallelJarParse",
        "ASMModParser", "ASMDataTable", "JarDiscoverer", "ModCandidate", "ArchiveIndex",
        "JarFingerprint", "ModClassLoader", "LibraryManager", "ModList",
    )),
]

TIER2 = [
    ("transform", (
        "CoreModManager", "DeobfuscationTransformer", "FMLDeobfuscatingRemapper",
        "ClassPatchManager", "SideTransformer", "TransformerDelegate", "ModAccessTransformer",
        "MixinProcessor", "MixinConfig", "org.spongepowered.asm",
    )),
    ("class loading", ("ActualClassLoader", "ClassLoader.loadClass", "defineClass")),
]

TIER3 = [
    ("client setup", (
        "FMLClientHandler", "SplashProgress", "Minecraft.func_71384_a", "Minecraft.init",
        "Minecraft.startGame", "TextureManager", "ResourcePackRepository", "LanguageManager",
        "RenderManager",
    )),
    ("server", ("FMLServerHandler", "IntegratedServer", "DedicatedServer")),
    ("network", ("NetworkDispatcher", "NetHandlerPlay", "io.netty")),
]

# Minecraft.run is the root of every client stack, so it has to come last or it would swallow
# the whole report.
TIER4 = [
    ("unclassified", ("Minecraft.func_99999_d", "Minecraft.run")),
]

# The loops that only exist after the loading screen is gone; this is where the window ends.
MAIN_LOOP = ("Minecraft.runGameLoop", "Minecraft.func_71411_J", "Minecraft.runTick",
             "Minecraft.func_71407_l")

# A transformer on the stack is counted as a share of the phase, not as its own phase.
TRANSFORM_MARKERS = (
    "DeobfuscationTransformer", "FMLDeobfuscatingRemapper", "ClassPatchManager",
    "SideTransformer", "TransformerDelegate", "ModAccessTransformer", "CoreModManager",
)

# Leaf frames that mean "waiting for the display", not "working".
PACING_MARKERS = (
    "Display.swapBuffers", "Display.sync", "SDL_GL_SwapWindow", "nglSwapBuffers",
    "GL11C.nglSwapBuffers", "yield0", "Net.poll", "SDL_PollEvent",
)

BLOCKING_EVENTS = {
    "jdk.ThreadSleep": ("sleeping", "time"),
    "jdk.ThreadPark": ("parking", "duration"),
    "jdk.JavaMonitorWait": ("waiting", "duration"),
    "jdk.JavaMonitorEnter": ("blocked", "duration"),
}

EVENT_HEADER = re.compile(r"^(jdk\.[A-Za-z0-9]+) \{$")


# --- reading a recording ------------------------------------------------------------------------

def jfr_binary() -> str:
    found = shutil.which("jfr")
    if found:
        return found
    home = os.environ.get("JAVA_HOME")
    if home:
        candidate = os.path.join(home, "bin", "jfr")
        if os.path.exists(candidate):
            return candidate
    sys.exit("jfr not found: put the JDK's bin directory on PATH or set JAVA_HOME")


def jfr_print(path: str, events: str, depth: int) -> list[dict]:
    cmd = [jfr_binary(), "print", "--events", events, "--stack-depth", str(depth), path]
    out = subprocess.run(cmd, capture_output=True, text=True)
    if out.returncode != 0:
        sys.exit(f"jfr print failed: {out.stderr.strip()}")
    return parse_events(out.stdout)


def parse_events(text: str) -> list[dict]:
    events: list[dict] = []
    current: dict | None = None
    in_stack = False
    for line in text.splitlines():
        line = line.strip()
        if not line:
            continue
        if in_stack:
            if line == "]":
                in_stack = False
            elif not line.startswith("..."):
                current["frames"].append(line)
            continue
        header = EVENT_HEADER.match(line)
        if header:
            current = {"type": header.group(1), "fields": {}, "frames": []}
            events.append(current)
            continue
        if line == "}":
            current = None
            continue
        if current is None:
            continue
        if line.startswith("stackTrace = ["):
            in_stack = True
            continue
        key, sep, value = line.partition(" = ")
        if sep:
            current["fields"][key] = value
    return events


def seconds(field: str) -> float:
    """'20:13:42.818 (2026-12-05)' -> seconds since midnight."""
    text = field.split(" (")[0]
    hours, minutes, rest = text.split(":")
    return int(hours) * 3600 + int(minutes) * 60 + float(rest)


def millis(field: str) -> float:
    """'0.00378 ms' | '1.2 s' -> milliseconds."""
    number, _, unit = field.partition(" ")
    value = float(number)
    return value * 1000 if unit.startswith("s") else value


def file_bytes(field: str) -> int:
    """'1.0 kB' | '565 bytes' | '2.5 MB' -> bytes."""
    number, _, unit = field.partition(" ")
    scale = {"bytes": 1, "kB": 1000, "MB": 1000 ** 2, "GB": 1000 ** 3}.get(unit.strip(), 1)
    return int(float(number) * scale)


def percent(field: str) -> float:
    return float(field.rstrip("%"))


def thread_name(fields: dict) -> str:
    for key in ("sampledThread", "eventThread", "thread"):
        if key in fields:
            match = re.match(r'"([^"]*)"', fields[key])
            if match:
                return match.group(1)
    return "?"


def frame_name(frame: str) -> str:
    return frame.split("(")[0].strip()


def estimate_period(events: list[dict], explicit: float | None) -> float:
    """The period the sampler actually achieved, read back from the busiest thread: the recording
    does not echo the settings file, and a wrong period would skew every second in the report."""
    if explicit:
        return explicit
    by_thread = collections.defaultdict(list)
    for event in events:
        by_thread[event["thread"]].append(event["time"])
    if not by_thread:
        return 10.0
    times = sorted(max(by_thread.values(), key=len))
    gaps = sorted(b - a for a, b in zip(times, times[1:]) if 0 < b - a < 1.0)
    return gaps[len(gaps) // 2] * 1000 if len(gaps) >= 10 else 10.0


# --- attribution ---------------------------------------------------------------------------------

def phase_of(frames: list[str]) -> tuple[str, bool]:
    transformed = any(marker in frame for frame in frames for marker in TRANSFORM_MARKERS)
    for tier in (TIER1, TIER2, TIER3, TIER4):
        for frame in frames:  # innermost first
            for name, markers in tier:
                if any(marker in frame for marker in markers):
                    return name, transformed
    return "other", transformed


def leaf_of(frames: list[str]) -> str:
    return frame_name(frames[0]) if frames else "?"


def is_pacing(frame: str) -> bool:
    return any(marker in frame for marker in PACING_MARKERS)


def in_main_loop(frames: list[str]) -> bool:
    return any(marker in frame for frame in frames for marker in MAIN_LOOP)


def load_sites(path: str, depth: int) -> tuple[list[dict], list[dict], float]:
    java = jfr_print(path, "jdk.ExecutionSample", depth)
    native = jfr_print(path, "jdk.NativeMethodSample", depth)
    for event, kind in [(e, "java") for e in java] + [(e, "native") for e in native]:
        event["time"] = seconds(event["fields"]["startTime"])
        event["thread"] = thread_name(event["fields"])
        event["phase"], event["transformed"] = phase_of(event["frames"])
        event["pacing"] = bool(event["frames"]) and is_pacing(event["frames"][0])
        event["main_loop"] = in_main_loop(event["frames"])
        event["kind"] = kind
    return java, native, estimate_period(java + native, None)


def off_cpu(path: str, thread: str) -> list[dict]:
    """The thread's blocking events. The sampler cannot see these: it only samples threads that
    are running, so without them the time would silently go missing."""
    out = []
    for event_name, (label, field) in BLOCKING_EVENTS.items():
        for event in jfr_print(path, event_name, 8):
            if thread_name(event["fields"]) != thread:
                continue
            out.append({
                "time": seconds(event["fields"]["startTime"]),
                "seconds": millis(event["fields"].get(field, "0 ms")) / 1000,
                "label": label,
                "frames": event["frames"],
            })
    return out


def cores(path: str, override: int | None) -> int:
    """ThreadCPULoad reports load relative to the whole machine, not to one core: a thread
    burning one core flat reports 8.3% on a 12-core box. So the percentages have to be scaled."""
    if override:
        return override
    for event in jfr_print(path, "jdk.CPUInformation", 0):
        for key in ("cores", "hwThreads"):
            value = event["fields"].get(key, "0")
            if value.isdigit() and int(value) > 0:
                return int(value)
    return os.cpu_count() or 1


def cpu_load(path: str, thread: str, start: float, cut: float, ncpu: int) -> float | None:
    """CPU seconds of the thread in the window, from the OS's thread clocks."""
    events = jfr_print(path, "jdk.ThreadCPULoad", 0)
    total = 0.0
    seen = False
    for event in events:
        if thread_name(event["fields"]) != thread:
            continue
        if not (start <= seconds(event["fields"]["startTime"]) < cut):
            continue
        total += (percent(event["fields"].get("user", "0%"))
                  + percent(event["fields"].get("system", "0%"))) / 100 * ncpu
        seen = True
    return total if seen else None


# --- report --------------------------------------------------------------------------------------

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("recording")
    parser.add_argument("--thread", help="thread to break down (default: the one with most samples)")
    parser.add_argument("--leaf", type=int, default=6, help="leaf frames per phase (default 6)")
    parser.add_argument("--classes", action="store_true", help="also report where classes came from")
    parser.add_argument("--depth", type=int, default=48, help="stack depth to ask jfr for (default 48)")
    parser.add_argument("--timeline", type=int, default=1, help="timeline bucket in seconds, 0 off")
    parser.add_argument("--period", type=float, help="sampling period in ms (default: measured)")
    parser.add_argument("--cores", type=int, help="CPU count for ThreadCPULoad scaling (default: from the recording)")
    args = parser.parse_args()

    java, native, period = load_sites(args.recording, args.depth)
    if args.period:
        period = args.period
    if not java and not native:
        sys.exit("no samples: was the recording started with tools/startup.jfc?")

    every = java + native
    start = min(e["time"] for e in every)
    end = max(e["time"] for e in every)
    per_thread = collections.Counter(e["thread"] for e in every)
    main_thread = args.thread or per_thread.most_common(1)[0][0]

    mine_all = [e for e in every if e["thread"] == main_thread]
    loop = [e["time"] for e in mine_all if e["main_loop"]]
    cut = min(loop) if loop else end
    window = cut - start

    mine = [e for e in mine_all if e["time"] < cut]
    blocks = [b for b in off_cpu(args.recording, main_thread) if start <= b["time"] < cut]
    blocked = collections.defaultdict(float)
    for block in blocks:
        blocked[block["label"]] += block["seconds"]

    print(f"# {args.recording}")
    print(f"# {len(java)} java + {len(native)} native samples at {period:g} ms, "
          f"{len(per_thread)} threads, {end - start:.1f} s recorded")
    print(f"# startup window: 0.0 s -> {window:.1f} s "
          f"({'first runGameLoop sample' if loop else 'end of recording, main loop never seen'})")
    print(f"# main thread: {main_thread!r}")
    print()

    # --- composition ---------------------------------------------------------------------------
    sampled_cpu = len(mine) * period / 1000
    # Pacing samples are CPU time too (Display.sync spins in Thread.yield), so they stay in the
    # phase split; they are reported separately because they are not work the launcher chose to do.
    pacing = [e for e in mine if e["pacing"]]
    ncpu = cores(args.recording, args.cores)
    load = cpu_load(args.recording, main_thread, start, cut, ncpu)
    if load is not None:
        on_cpu = load
        source = "jdk.ThreadCPULoad"
    else:
        # No CPU-load events: assume the thread was runnable whenever it was not blocked.
        on_cpu = max(0.0, window - sum(blocked.values()))
        source = "window minus blocking events"

    gc = [dict(e, time=seconds(e["fields"]["startTime"]))
          for e in jfr_print(args.recording, "jdk.GCPhasePause", 0)]
    gc = [e for e in gc if start <= e["time"] < cut]
    gc_s = sum(millis(e["fields"].get("duration", "0 ms")) for e in gc) / 1000

    print(f"## composition of {window:.1f} s")
    parts = [("on CPU", on_cpu)] + sorted(blocked.items(), key=lambda kv: -kv[1])
    if gc_s > 0.01:
        parts.append(("GC pauses", gc_s))
    accounted = sum(value for _, value in parts)
    parts.append(("not attributed", max(0.0, window - accounted)))
    for label, value in parts:
        share = 100 * value / max(window, 0.001)
        note = f" ({len(gc)} pauses)" if label == "GC pauses" else ""
        print(f"   {label:26} {value:6.2f} s {share:5.1f}% {'#' * int(share / 2)}{note}")
    print(f"   on-CPU time from {source} ({ncpu} CPUs); {len(mine)} samples = {sampled_cpu:.2f} s "
          f"(sampling yield {100 * sampled_cpu / max(on_cpu, 0.001):.0f}%)")
    if pacing:
        pace = len(pacing) * period / 1000 * (on_cpu / max(sampled_cpu, 0.001))
        print(f"   {pace:.2f} s of that ({100 * pace / max(on_cpu, 0.001):.0f}%) is the frame "
              f"limiter: Display.sync spins in Thread.yield")
    print(f"   the phase split below is scaled to the {on_cpu:.2f} s of CPU time")
    print()

    # --- CPU by phase --------------------------------------------------------------------------
    scale = on_cpu / sampled_cpu if sampled_cpu else 0.0
    by_phase = collections.Counter(e["phase"] for e in mine)
    print(f"## on-CPU time by phase ({on_cpu:.2f} s)")
    for name, count in by_phase.most_common():
        span = [e["time"] for e in mine if e["phase"] == name]
        transformed = sum(1 for e in mine if e["phase"] == name and e["transformed"])
        print(f"   {name:16} {count * period / 1000 * scale:6.2f} s  "
              f"{100 * count / max(1, len(mine)):5.1f}%  "
              f"window {min(span) - start:5.1f}-{max(span) - start:5.1f}s  "
              f"transform {100 * transformed / max(1, count):3.0f}%")
    print()

    # --- leaves --------------------------------------------------------------------------------
    print("## top frames per phase (java + native, main thread)")
    for name, count in by_phase.most_common():
        if count * period / 1000 * scale < 0.05:
            continue
        leaves = collections.Counter(leaf_of(e["frames"]) for e in mine if e["phase"] == name)
        print(f"   {name}  ({count * period / 1000 * scale:.2f} s)")
        for leaf, hits in leaves.most_common(args.leaf):
            print(f"      {hits * period / 1000 * scale:6.2f} s  {leaf}")
    print()

    # --- off cpu -------------------------------------------------------------------------------
    if blocks:
        print("## off-CPU, by label and site")
        for label in sorted(blocked, key=lambda k: -blocked[k]):
            print(f"   {label}  ({blocked[label]:.2f} s)")
            sites = collections.Counter()
            for block in blocks:
                if block["label"] == label and block["frames"]:
                    sites[leaf_of(block["frames"])] += block["seconds"]
            for site, value in sites.most_common(4):
                print(f"      {value:6.2f} s  {site}")
        print()

    # --- parallelism ---------------------------------------------------------------------------
    threads = [t for t, _ in per_thread.most_common(7)]
    phases = [n for n, _ in collections.Counter(e["phase"] for e in every).most_common()]
    width = max((len(n) for n in phases), default=8)
    print("## every thread, by phase (all samples in the startup window)")
    print("   " + " " * width + "".join(f"{t[:13]:>14}" for t in threads))
    for name in phases:
        row = f"   {name:{width}}"
        for thread in threads:
            hits = sum(1 for e in every
                       if e["thread"] == thread and e["phase"] == name and e["time"] < cut)
            row += f"{hits * period / 1000:13.2f}s"
        print(row)
    other_busy = sum(1 for t in threads if t != main_thread and
                     sum(1 for e in every if e["thread"] == t and e["time"] < cut)
                     * period / 1000 > 0.2)
    print(f"   {other_busy} other thread(s) with more than 0.2 s in the window")
    print()

    # --- gc and io -----------------------------------------------------------------------------
    for event, label in (("jdk.FileRead", "read"), ("jdk.FileWrite", "write")):
        io = [dict(e, time=seconds(e["fields"]["startTime"]))
              for e in jfr_print(args.recording, event, 0)]
        io = [e for e in io if start <= e["time"] < cut]
        if io:
            total = sum(millis(e["fields"].get("duration", "0 ms")) for e in io)
            amount = sum(file_bytes(e["fields"].get("bytesRead",
                                                     e["fields"].get("bytesWritten", "0 bytes")))
                         for e in io)
            print(f"## file {label}: {len(io)} events, {total / 1000:.2f} s in the call, "
                  f"{amount / 1e6:.1f} MB")
    print()

    # --- timeline ------------------------------------------------------------------------------
    if args.timeline:
        step = args.timeline
        print(f"## timeline, {main_thread}, one row per {step}s")
        for row in range(int(window / step) + 1):
            lo, hi = row * step, (row + 1) * step
            chunk = [e for e in mine if lo <= e["time"] - start < hi]
            if not chunk:
                continue
            dominant = collections.Counter(e["phase"] for e in chunk).most_common(1)[0][0]
            cpu_s = len(chunk) * period / 1000 * scale
            idle_s = sum(b["seconds"] for b in blocks if lo <= b["time"] - start < hi)
            pace_s = sum(1 for e in chunk if e["pacing"]) * period / 1000 * scale
            print(f"   t+{lo:4d}s  {dominant:16} cpu {cpu_s:5.2f}s  pacing {pace_s:5.2f}s"
                  f"  idle {idle_s:5.2f}s")
        print()

    # --- classes -------------------------------------------------------------------------------
    if args.classes:
        loads = [dict(e, time=seconds(e["fields"]["startTime"]))
                 for e in jfr_print(args.recording, "jdk.ClassLoad", args.depth)]
        loads = [e for e in loads if start <= e["time"] < cut]
        if loads:
            print(f"## class loading: {len(loads)} classes defined in the window")

            def caller(frames: list[str]) -> str:
                for frame in frames:
                    name = frame_name(frame)
                    if not name.startswith(("java.", "jdk.", "sun.", "javax.")):
                        return name
                return "(jdk only) " + frame_name(frames[0]) if frames else "?"

            loaders = collections.Counter(
                e["fields"].get("loadedClass", "?").split("classLoader = ")[-1].rstrip(")")
                for e in loads)
            print("   by loader: " + ", ".join(f"{k} {v}" for k, v in loaders.most_common(4)))
            print("   by first caller outside the JDK:")
            for leaf, hits in collections.Counter(
                    caller(e["frames"]) for e in loads if e["frames"]).most_common(10):
                print(f"      {hits:6d}  {leaf}")
            per_second = collections.Counter(int(e["time"] - start) for e in loads)
            peak, hits = per_second.most_common(1)[0]
            print(f"   peak {hits} classes/s at t+{peak}s")
            print()

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
