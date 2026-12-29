package net.minecraftforge.client.render.stage;

import org.jspecify.annotations.Nullable;

/**
 * The classes of thing a frame draws, in the order the game draws them.
 *
 * <p><b>Named after what reaches the screen, not after the code that produces it.</b> This replaces a table of eight
 * phase labels ({@code terrain.setup}, {@code terrain.query}, {@code terrain.mark_dirty}, {@code terrain.reload}, …)
 * that was named after the steps of {@code RenderGlobal.setupTerrain}. Three of those four were not draw units at all,
 * and the one granularity that matters visually - which terrain <i>layer</i> is being drawn - was missing from it.
 * A mod asking "draw after the terrain" and a shader pack asking for {@code gbuffers_water} both mean a layer, and
 * neither could be expressed.</p>
 *
 * <p><b>Why these names.</b> They are the vocabulary the rest of the world uses: OptiFine and Iris name their
 * programs {@code gbuffers_terrain_solid}, {@code gbuffers_water}, {@code gbuffers_entities}, {@code gbuffers_hand},
 * {@code gbuffers_weather}, {@code gbuffers_clouds}, {@code gbuffers_beaconbeam}, {@code gbuffers_armor_glint}. Those
 * packs declare <i>which</i> of a fixed list of stages they implement and what each one reads and writes; the order is
 * the host's, not the pack's. A taxonomy that cannot name a stage in those terms cannot host a pack at all.</p>
 *
 * <p><b>The order is a fact about the renderer, not a scheduling mechanism.</b> {@link #order()} is the order vanilla
 * issues these in today, and it is what "before" and "after" mean when something does get inserted later. The frame is
 * still replayed in the order it was recorded - a stage is a label on an operation, not a bucket that reorders them.</p>
 *
 * <p><b>The order is pinned against the patched call sites.</b> {@code FrameBoundariesTest} walks the sequence
 * {@code EntityRenderer.renderWorldPass} and {@code RenderGlobal} actually issue and asserts both this order and where
 * every anchor lands in it. A stage that moves in vanilla has to move here too: an order that disagrees with the call
 * sites does not fail loudly, it makes {@code after:<stage>} fire before the stage is drawn.</p>
 *
 * <p><b>No completeness check.</b> The deleted graph froze with an assertion that every required phase had a provider,
 * because inside a Vulkan window no phase could fall back to the vanilla renderer. That reasoning does not survive the
 * move to visual classes: a stage with no producer is a missing picture, visible in the frame dump as zero operations,
 * and the renderer has no way to draw it "instead" in any case. Asserting it at startup would only enumerate stages
 * that exist.</p>
 */
public final class RenderStages {

    /** Nothing has been drawn yet this frame, or the operation is not attributable to a stage. */
    public static final int UNKNOWN = 0;

    /** {@code renderSky}. */
    public static final int SKY = 1;
    /** {@code renderClouds}, both of vanilla's call sites. */
    public static final int CLOUDS = 2;
    /** {@code BlockRenderLayer.SOLID}. */
    public static final int TERRAIN_SOLID = 3;
    /** {@code BlockRenderLayer.CUTOUT_MIPPED}. */
    public static final int TERRAIN_CUTOUT_MIPPED = 4;
    /** {@code BlockRenderLayer.CUTOUT}. */
    public static final int TERRAIN_CUTOUT = 5;
    /**
     * {@code RenderGlobal.renderEntities} up to its block-entity batch: the ordinary entities.
     *
     * <p>{@code after:entities} is the gap between this stage and {@link #BLOCK_ENTITIES}, so it fires when the
     * block-entity batch begins - after the ordinary entities, before the tile entities. {@code after:block_entities}
     * is the gap after them, and is the one to use for "everything in the entities pass has been drawn".</p>
     */
    public static final int ENTITIES = 6;
    /** Tile entities drawn as their own batch, at the end of {@code RenderGlobal.renderEntities}. */
    public static final int BLOCK_ENTITIES = 7;
    /** {@code renderRainSnow}, after the particles and before the translucent layer. */
    public static final int WEATHER = 8;
    /** {@code BlockRenderLayer.TRANSLUCENT}, the last terrain layer. */
    public static final int TERRAIN_TRANSLUCENT = 9;
    /** Particles ({@code renderLitParticles} and {@code renderParticles}), after the selection box. */
    public static final int PARTICLES = 10;
    /** The first-person hand. */
    public static final int HAND = 11;
    /** The selection box ({@code RenderGlobal.drawSelectionBox}), which vanilla draws right after the entities. */
    public static final int BLOCK_HIGHLIGHT = 12;
    /** Everything the GUI pass draws, including overlays, toasts and screens. */
    public static final int GUI = 13;

    /** Names by stable id. Draw order is {@link #ORDER}, not this array's order. */
    private static final String[] NAMES = {
            "unknown",
            "sky",
            "clouds",
            "terrain_solid",
            "terrain_cutout_mipped",
            "terrain_cutout",
            "entities",
            "block_entities",
            "weather",
            "terrain_translucent",
            "particles",
            "hand",
            "block_highlight",
            "gui",
    };

    /** Every stage, in the order the game draws them. Positions come from here, not from the numeric ids. */
    private static final int[] ORDER = {
            SKY,
            CLOUDS,
            TERRAIN_SOLID,
            TERRAIN_CUTOUT_MIPPED,
            TERRAIN_CUTOUT,
            ENTITIES,
            BLOCK_ENTITIES,
            BLOCK_HIGHLIGHT,
            PARTICLES,
            WEATHER,
            TERRAIN_TRANSLUCENT,
            HAND,
            GUI,
    };

    /**
     * The stage the current thread is drawing, as a stack.
     *
     * <p>A {@code ThreadLocal} rather than a field on the recorder because the recorder is shared and the stage is a
     * property of the call site: {@code RenderGlobal.renderBlockLayer} pushes {@code terrain_translucent} around the
     * loop it is about to run, and anything recorded inside that loop - vanilla's or a mod's - belongs to it. The stack
     * matters because these nest: a tile entity rendered inside the entities pass may itself bind a framebuffer and
     * draw, and that draw is still an entity.</p>
     *
     * <p><b>Cheap enough for the hot path.</b> One {@code ThreadLocal} read per recorded operation, no allocation once
     * the array exists, and the depth is two or three in practice. The alternative - stamping the stage at replay time
     * - cannot work: by then the call site is gone.</p>
     *
     * <p>Element zero is the depth; elements {@code 1..depth} are the stages, innermost last.</p>
     */
    private static final ThreadLocal<int[]> CURRENT = ThreadLocal.withInitial(() -> new int[8]);

    /**
     * Observes stage transitions for a backend that executes anchored passes immediately.
     *
     * <p>Vulkan records operations and derives boundaries while replaying them, so it installs no listener. The GL
     * backend draws immediately and uses this to run an anchored pass at the boundary the caller named. Installing a
     * listener is optional and does not change the stage stack itself.</p>
     */
    @FunctionalInterface
    public interface Listener {
        void changed(int stage);
    }

    private static volatile Listener listener = stage -> {};

    /** Installs the observer for subsequent stage transitions. Passing {@code null} restores the no-op default. */
    public static void listener(@Nullable Listener listener) {
        RenderStages.listener = listener == null ? ignored -> {} : listener;
    }

    /** Removes {@code expected} only if it is still the installed observer. */
    public static void clearListener(@Nullable Listener expected) {
        if (listener == expected) {
            listener = ignored -> {};
        }
    }

    private RenderStages() {
    }

    /** How many stages there are, counting {@link #UNKNOWN}. */
    public static int count() {
        return NAMES.length;
    }

    /** The stage's name for logs and frame dumps. */
    public static String name(int stage) {
        return stage >= 0 && stage < NAMES.length ? NAMES[stage] : "stage?" + stage;
    }

    /** Whether the value is one this class defines. */
    public static boolean isKnown(int stage) {
        return stage > UNKNOWN && stage < NAMES.length;
    }

    /** The stage the current thread is drawing, or {@link #UNKNOWN}. */
    public static int current() {
        int[] stack = CURRENT.get();
        return stack[0] == 0 ? UNKNOWN : stack[stack[0]];
    }

    /**
     * Pushes a stage for the duration of the caller's work.
     *
     * <p>Call sites pair this with {@link #exit()} in a {@code try}/{@code finally}. It is intentionally not
     * {@code AutoCloseable}: a per-call lambda on the render path costs more than the two lines it saves, and every
     * caller here is a patched vanilla loop rather than mod-facing code.</p>
     */
    public static void enter(int stage) {
        int[] stack = CURRENT.get();
        int depth = stack[0];
        if (depth + 1 >= stack.length) {
            // Nested stages are two or three deep in practice; this exists so a pathological mod cannot corrupt the
            // array rather than because growth is expected.
            stack = java.util.Arrays.copyOf(stack, stack.length * 2);
            CURRENT.set(stack);
        }
        stack[depth + 1] = stage;
        stack[0] = depth + 1;
        listener.changed(stage);
    }

    /** Restores whatever stage was current before the matching {@link #enter}. */
    public static void exit() {
        int[] stack = CURRENT.get();
        int depth = stack[0];
        if (depth == 0) {
            return;
        }
        stack[depth] = 0;
        stack[0] = depth - 1;
        listener.changed(current());
    }

    /**
     * Forgets whatever stage the current thread was in.
     *
     * <p>Called when a frame starts collecting, so a stage that leaked out of a frame - a patched call site whose
     * {@code finally} did not run because the thread died with the game, or a mod that entered a stage and never left
     * it - cannot attribute the next frame's draws. The invariant is worth stating: <b>a frame begins with no stage</b>,
     * and anything recorded before a call site enters one is {@link #UNKNOWN}.</p>
     */
    public static void reset() {
        int[] stack = CURRENT.get();
        stack[0] = 0;
    }

    /** The stages in draw order. */
    public static int[] order() {
        return ORDER.clone();
    }

    /**
     * The terrain stage a {@code BlockRenderLayer} ordinal belongs to.
     *
     * <p>The mapping lives here rather than at each call site because there are two: the recorder stamps the caller's
     * stage when the layer is issued, and a recorded terrain operation names its stage from the same layer value after
     * the fact. Two copies of a four-way switch is one copy too many - they would disagree the first time a layer is
     * added.</p>
     *
     * <p>{@code BlockRenderLayer} is {@code SOLID, CUTOUT_MIPPED, CUTOUT, TRANSLUCENT} in 1.12, which is also the order
     * the game draws them in.</p>
     */
    public static int forBlockLayer(int ordinal) {
        return switch (ordinal) {
            case 0 -> TERRAIN_SOLID;
            case 1 -> TERRAIN_CUTOUT_MIPPED;
            case 2 -> TERRAIN_CUTOUT;
            case 3 -> TERRAIN_TRANSLUCENT;
            default -> UNKNOWN;
        };
    }
}
