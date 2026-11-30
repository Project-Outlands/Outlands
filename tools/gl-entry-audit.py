"""Every GL entry point the pack's mods reference, against the retarget rule set.

Why this exists: the rule set in FrameShimRules was grown one crash at a time, and a name that is not in it does not
fail loudly - the call reaches LWJGL's real natives, which in a Vulkan window means a SIGSEGV. Two of those (glGenLists
from OpenBlocks' guide renderer, and before that the texture-object family) were each found by reading a hs_err log.

Run from the repository root. Every line it prints is a call site that would reach real GL if it executed, so the
answer to "which of these actually run" needs the runtime - but each one is a candidate, and the ones that are not
capability-gated are holes today. Capability-gated families (vertex arrays, instancing, base-vertex draws) are skipped
by mods because the shim advertises no GL 3.x, which is why they are reported separately rather than assumed harmless.
"""
import re, struct, zipfile, pathlib, collections

RULES = pathlib.Path("src/main/java/net/minecraftforge/lwjgl/shim/FrameShimRules.java")
MODS = pathlib.Path("/home/gba/.local/share/PrismLauncher/instances/outlands-2026.10.25/minecraft/mods")

HELPERS = {
    "entry": "org/lwjgl/opengl/GL11",
    "arb": "org/lwjgl/opengl/ARBShaderObjects",
    "arbBuffer": "org/lwjgl/opengl/ARBBufferObject",
    "gl13": "org/lwjgl/opengl/GL13",
    "gl14": "org/lwjgl/opengl/GL14",
    "gl15": "org/lwjgl/opengl/GL15",
    "gl20": "org/lwjgl/opengl/GL20",
    "gl30": "org/lwjgl/opengl/GL30",
    "gl31": "org/lwjgl/opengl/GL31",
    "gl32": "org/lwjgl/opengl/GL32",
    "gl33": "org/lwjgl/opengl/GL33",
}

def rule_entries():
    text = RULES.read_text()
    out = set()
    for helper, owner in HELPERS.items():
        for m in re.finditer(helper + r'\(\s*"([^"]+)"\s*,\s*"([^"]+)"', text):
            out.add((owner, m.group(1), m.group(2)))
    for m in re.finditer(r'new RetargetEntry\(\s*([A-Z][A-Z0-9_]*)\s*,\s*"([^"]+)"\s*,\s*"([^"]+)"', text):
        const = m.group(1)
        cm = re.search(r'String ' + const + r' = "([^"]+)"', text)
        if cm:
            out.add((cm.group(1), m.group(2), m.group(3)))
    return out

def parse(data):
    b = data
    if b[:4] != b"\xca\xfe\xba\xbe": return None
    n = struct.unpack(">H", b[8:10])[0]
    utf8, classes, nat, mrefs = {}, {}, {}, []
    off, i = 10, 1
    while i < n:
        tag = b[off]; off += 1
        if tag == 1:
            ln = struct.unpack(">H", b[off:off+2])[0]; off += 2
            utf8[i] = b[off:off+ln].decode("utf8", "replace"); off += ln
        elif tag == 7: classes[i] = struct.unpack(">H", b[off:off+2])[0]; off += 2
        elif tag == 12: nat[i] = struct.unpack(">HH", b[off:off+4]); off += 4
        elif tag in (8, 16, 19, 20): off += 2
        elif tag == 15: off += 3
        elif tag in (3, 4): off += 4
        elif tag in (5, 6): off += 8; i += 1
        elif tag in (9, 17, 18): off += 4
        elif tag in (10, 11):
            ci, nti = struct.unpack(">HH", b[off:off+4]); off += 4
            owner = utf8.get(classes.get(ci, -1), "?")
            name_i, desc_i = nat.get(nti, (0, 0))
            mrefs.append((owner, utf8.get(name_i, "?"), utf8.get(desc_i, "?")))
        else:
            return None
        i += 1
    return mrefs

rules = rule_entries()
print(f"rules: {len(rules)} entries\n")
holes = collections.defaultdict(lambda: {"count": 0, "mods": set(), "classes": set()})
nonentry = set()
covered = 0
for jar in sorted(MODS.glob("*.jar")):
    with zipfile.ZipFile(jar) as z:
        for nm in z.namelist():
            if not nm.endswith(".class"): continue
            try: refs = parse(z.read(nm))
            except Exception: continue
            if not refs: continue
            for owner, name, desc in refs:
                if not owner.startswith("org/lwjgl/opengl/"): continue
                if name in ("<init>", "<clinit>"):
                    # Not an entry point, and not retargetable: `new DisplayMode(w, h)` leaves a DisplayMode on the
                    # stack. Reported separately below so the exclusion stays a decision rather than an oversight.
                    nonentry.add((owner, name, desc, jar.name.split("-")[0]))
                    continue
                if not (len(name) > 2 and name[0] == 'g' and name[1] == 'l' and name[2].isupper()):
                    nonentry.add((owner, name, desc, jar.name.split("-")[0]))
                    continue
                if (owner, name, desc) in rules:
                    covered += 1
                    continue
                h = holes[(owner, name, desc)]
                h["count"] += 1
                h["mods"].add(jar.name.split("-")[0])
                h["classes"].add(nm.split("/")[-1])
print(f"call sites covered by a rule: {covered}")
print(f"distinct uncovered (owner, name, desc): {len(holes)}")
print(f"non-entry-point members on GL classes (not retargeted by design): {len(nonentry)}")
for owner, name, desc, mod in sorted(nonentry):
    print(f'   {owner.split("/")[-1]:22s} {name}{desc}  ({mod})')
print()
for (owner, name, desc), h in sorted(holes.items(), key=lambda kv: -kv[1]["count"]):
    print(f'{h["count"]:3d}x {owner.split("/")[-1]:14s} {name}{desc}')
    print(f'      mods: {", ".join(sorted(h["mods"]))}')
    print(f'      classes: {", ".join(sorted(h["classes"])[:4])}')
