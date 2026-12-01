package net.minecraftforge.client.render.api;

/**
 * A grouping of attachments that a pass renders into.
 *
 * <p>Its attachments are textures, so the same image may be a target's colour attachment and another pass's sampled
 * input; what this object adds is the fact that the set is renderable together - the formats agree, the sizes agree,
 * and the backend has built whatever it needs to bind them as one.</p>
 */
public interface Target extends AutoCloseable {

    /** What this target was created from. */
    TargetDesc desc();

    @Override
    void close();
}
