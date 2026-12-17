package net.minecraftforge.client.render.api;

/**
 * Which attachment of the frame a capture reads.
 *
 * <p><b>Why a capture at all.</b> A target cannot be sampled while it is being rendered into, so "what has been drawn
 * so far" is only available as a copy. That is not a limitation of one backend: GL's own {@code glCopyTexImage2D} is
 * the same operation, and it is what every 1.12 mod that reads the scene already does. The API names the intent -
 * capture, then sample - instead of the copy that implements it.</p>
 */
public enum SceneSource {

    /**
     * The colour the frame has produced so far, in the current target.
     *
     * <p>The copy goes into an {@code RGBA8} texture, whose size decides how much of the frame is taken: the
     * rectangle is the target's lower-left corner, as large as the texture and clipped to the target.</p>
     */
    COLOR,

    /**
     * The depth the frame has produced so far, which is what a position is reconstructed from.
     *
     * <p>Needs a {@code DEPTH32} texture, and the target must have a depth attachment of the frame's own depth format -
     * a depth copy is a blit between images of one format.</p>
     */
    DEPTH
}
