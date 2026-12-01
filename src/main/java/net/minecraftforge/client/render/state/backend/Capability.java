package net.minecraftforge.client.render.state.backend;

/**
 * The GL capabilities {@code GlStateManager}'s enable/disable pairs actually toggle.
 *
 * <p><b>A closed set, written down.</b> Every one originates from a {@code new
 * GlStateManager.BooleanState(...)} in vanilla or from a {@code GL_LIGHTn} constant, so the set is fixed by the game
 * rather than open. Naming them here means a backend switches on a value with meaning instead of comparing raw GL
 * enums, and a capability added later fails to compile rather than falling through silently.</p>
 *
 * <p><b>Why the lights are here.</b> They were not in the original set, and the omission was loud rather than quiet:
 * {@code RenderHelper.enableGUIStandardItemLighting} calls {@code enableLight(0)}, which reached this class as
 * {@code 16384} and threw. It only surfaced once item icons started drawing - the mod list's icons are the first
 * thing in the game that turns a light on.</p>
 */
public enum Capability {

    CULL_FACE,
    /** Fixed-function lighting: no pipeline equivalent, so it is a shader variant selector. */
    LIGHTING,
    /**
     * The eight fixed-function light sources.
     *
     * <p>Recorded and otherwise ignored, like {@link #LIGHTING}: a pipeline has no lights, and a draw that would have
     * been lit by them is handled by the shader variant decision instead. They are separate capabilities because the
     * game toggles them separately, and folding them into {@code LIGHTING} would make {@code disableLight(0)} turn
     * lighting off for the whole draw.</p>
     */
    LIGHT_0, LIGHT_1, LIGHT_2, LIGHT_3, LIGHT_4, LIGHT_5, LIGHT_6, LIGHT_7,
    COLOR_MATERIAL,
    FOG,
    DEPTH_TEST,
    SCISSOR_TEST,
    /** Fixed-function alpha test: Vulkan has none, so it is a shader variant selector. */
    ALPHA_TEST,
    BLEND,
    COLOR_LOGIC_OP,
    /** Two-dimensional texturing, which is always on in a pipeline-per-draw model. */
    TEXTURE_2D,
    POLYGON_OFFSET_LINE,
    POLYGON_OFFSET_FILL,
    /** Fixed-function: a normal-rescaling mode with no Vulkan equivalent. */
    RESCALE_NORMAL,
    /** Fixed-function: normal vector normalization with no Vulkan equivalent. */
    NORMALIZE,
    /**
     * The stencil test.
     *
     * <p>In the set because a mod asks for it, not vanilla: Immersive Engineering's bottling machine masks the part
     * of an item that sits below the fluid level. Vanilla 1.12.2 uses no stencil anywhere.</p>
     */
    STENCIL_TEST,

    /**
     * Texture-coordinate generation, one bit per coordinate.
     *
     * <p>In the set because a mod turns them on: Betweenlands' sky rift projects its texture through object-linear
     * generation of s and t, and vanilla's {@code BooleanState} sends every toggle through the capability table, so an
     * unlisted one is an exception rather than a state bit.</p>
     */
    TEXTURE_GEN_S,
    TEXTURE_GEN_T,
    TEXTURE_GEN_R,
    TEXTURE_GEN_Q;

    /** Maps a GL capability constant. Throws for anything outside the set vanilla uses. */
    public static Capability ofGlEnum(int glCapability) {
        Capability capability = tryOf(glCapability);
        if (capability == null) {
            throw new IllegalArgumentException("not a capability GlStateManager toggles: " + glCapability);
        }
        return capability;
    }

    /**
     * Maps a GL capability constant, or returns {@code null} for one outside the set.
     *
     * <p>For callers that cannot let an exception out: a mod's {@code glEnable} reaches the shim facade with
     * whatever constant its author chose, and throwing there would turn an ignored bit into a crash inside a
     * render loop. Vanilla goes through {@link #ofGlEnum}, where an unknown constant is a programming error.</p>
     */
    public static @org.jspecify.annotations.Nullable Capability tryOf(int glCapability) {
        return switch (glCapability) {
            case 16384 -> LIGHT_0;
            case 16385 -> LIGHT_1;
            case 16386 -> LIGHT_2;
            case 16387 -> LIGHT_3;
            case 16388 -> LIGHT_4;
            case 16389 -> LIGHT_5;
            case 16390 -> LIGHT_6;
            case 16391 -> LIGHT_7;
            case 2884 -> CULL_FACE;
            case 2896 -> LIGHTING;
            case 2903 -> COLOR_MATERIAL;
            case 2912 -> FOG;
            case 2929 -> DEPTH_TEST;
            case 2977 -> NORMALIZE;
            case 2960 -> STENCIL_TEST;
            case 3008 -> ALPHA_TEST;
            case 3042 -> BLEND;
            case 3058 -> COLOR_LOGIC_OP;
            case 3089 -> SCISSOR_TEST;
            case 3553 -> TEXTURE_2D;
            case 10754 -> POLYGON_OFFSET_LINE;
            case 32823 -> POLYGON_OFFSET_FILL;
            case 32826 -> RESCALE_NORMAL;
            case 3168 -> TEXTURE_GEN_S;
            case 3169 -> TEXTURE_GEN_T;
            case 3170 -> TEXTURE_GEN_R;
            case 3171 -> TEXTURE_GEN_Q;
            default -> null;
        };
    }
}
