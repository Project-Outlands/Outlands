package net.minecraftforge.client.render.api;

/**
 * A grouping of attachments that a pass renders into.
 *
 * <p>Its attachments are textures, so the same image may be a target's colour attachment and another pass's sampled
 * input; what this object adds is the fact that the set is renderable together - the formats agree, the sizes agree,
 * and the backend has built whatever it needs to bind them as one.</p>
 *
 * <p><b>When the texture is sampled, {@code v = 0} is the bottom of the picture.</b> That is GL's texture origin and
 * the mental model 1.12 mods already have, and it is the contract for every backend: a quad that covers clip
 * {@code y} in {@code [-1, 0]} lands in {@code v} in {@code [0, 0.5]}. It is worth stating because the opposite
 * convention also produces a picture - a mirrored one - and the window is stored the other way round (its row 0 is the
 * top, or it would present upside down), so the two are easy to confuse when writing a two-pass effect.</p>
 */
public interface Target extends AutoCloseable {

    /** What this target was created from. */
    TargetDesc desc();

    @Override
    void close();
}
