package net.minecraftforge.client.render.api;

/**
 * What a pass does with an attachment before it draws.
 *
 * <p><b>Only these two.</b> {@code DONT_CARE} would be an invitation to garbage, and OpenGL's framebuffer objects
 * cannot express it anyway - an FBO either keeps its contents or is cleared. Two values that both backends can
 * implement exactly beats three of which one is a hint.</p>
 */
public enum Content {
    /** Clear to the op's value first. */
    CLEAR,
    /**
     * Keep what is there.
     *
     * <p>A guarantee, not an optimisation: whatever was last written to this attachment is visible to this pass. GL
     * expresses it by simply not clearing, which is why the contract is written as "the API owns the content" rather
     * than as a load operation the backend might not have.</p>
     */
    KEEP
}
