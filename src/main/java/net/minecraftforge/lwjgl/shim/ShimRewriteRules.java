package net.minecraftforge.lwjgl.shim;

import java.util.Set;

/**
 * One set of call-site rewrites that routes vanilla's GL entry points to a shim facade.
 *
 * <p><b>Why a ruleset and not a runtime switch.</b> Call sites are rewritten once, when a class is loaded.
 * The choice of ruleset therefore has to be made before the first affected class loads, and cannot change
 * afterwards: switching mid-load would rewrite some classes one way and the rest another, which is a
 * non-reproducible failure. The set is registered early (coremod stage) and frozen on first use.</p>
 *
 * <p><b>RETARGET is owner-only.</b> An entry may change the owner of a call but not its name or descriptor.
 * Keeping the descriptor identical means the existing stack map frames stay valid, so no
 * {@code COMPUTE_FRAMES} pass is needed and no argument recipe is involved. Measured: a retargeted class
 * still passes {@code BasicVerifier} and {@code CheckClassAdapter}.</p>
 *
 * @see ShimRegistry
 */
public interface ShimRewriteRules {

    /** Stable id, e.g. {@code "outlands-vulkan"}. Used in configuration and logs. */
    String id();

    /**
     * Whether this ruleset applies to the given environment. Called exactly once, when the ruleset is
     * chosen. Must not have side effects.
     */
    boolean appliesTo(ShimEnvironment env);

    /** The call sites to rewrite. Consulted after the five existing tables, never before. */
    java.util.List<RetargetEntry> entries();

    /**
     * Owner prefixes whose <b>every</b> member reference is rewritten, whatever its name or descriptor.
     *
     * <p><b>Why a blanket rule and not a longer list.</b> The entries above are a catalogue: each one was added after
     * measuring that something calls it, and every catalogue is one measurement behind. A call site that is <i>not</i>
     * in it does not fail loudly - it reaches LWJGL's real natives, and inside a Vulkan window that is a SIGSEGV with
     * no Java frame to attribute it to. Two of those were found by reading hs_err logs (the texture-object family, and
     * {@code glGenLists} from OpenBlocks' guide renderer) before the audit in {@code tools/gl-entry-audit.py} turned
     * the question into a list.</p>
     *
     * <p>A blanket rule changes the failure mode of the next one from "the process dies" to
     * {@code NoSuchMethodError: ShimGl.glFoo(...)}, which names the call, the descriptor and the class that made it.
     * That is the difference between a crash report and a bug report, and it cannot be forgotten the way a catalogue
     * entry can.</p>
     *
     * <p>The entries stay because they say <i>what the facade implements</i>, and the tests assert the two agree.
     * They stop being the gate.</p>
     */
    default java.util.List<String> blanketOwnerPrefixes() {
        return java.util.List.of();
    }

    /**
     * The owner a blanket retarget points at, or {@code null} when this ruleset has no blanket rule.
     *
     * <p>Stated rather than inferred from {@link #entries()}: a ruleset may list no entries at all and still blanket
     * everything, and reading the target off "the first entry" would turn that into a silent no-op.</p>
     */
    default @org.jspecify.annotations.Nullable String facadeOwner() {
        return null;
    }

    /**
     * Internal-name prefixes whose classes are <b>not</b> rewritten.
     *
     * <p><b>Not optional.</b> A shim provider's own renderer has to keep calling real GL; without an
     * exemption the rewrite would send it to the shim and back to itself. The failure mode is a load-time
     * {@code NoSuchMethodError} or unbounded recursion, both hard to attribute. The source classifier cannot
     * answer this question — it only distinguishes modern from legacy jars — so the provider has to state
     * its own classes.</p>
     */
    Set<String> exemptPrefixes();
}
