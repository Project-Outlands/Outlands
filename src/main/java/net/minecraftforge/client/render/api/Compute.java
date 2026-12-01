package net.minecraftforge.client.render.api;

/**
 * A linked compute program.
 *
 * <p>Separate from {@link Program} because a compute pipeline has no vertex input, no attachments and no topology: a
 * shared type would have half its fields meaningless for one of the two uses, and the backend's two pipeline builders
 * share nothing but the shader modules.</p>
 */
public interface Compute extends AutoCloseable {

    /** What this program was created from. */
    ComputeDesc desc();

    @Override
    void close();
}
