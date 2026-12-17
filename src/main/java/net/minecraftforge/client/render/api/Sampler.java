package net.minecraftforge.client.render.api;

/**
 * A set of sampling parameters, usable with any texture of a compatible format.
 *
 * <p><b>Why this is a handle and not just {@link SamplerDesc}.</b> The description is what a mod writes; the handle is
 * what a backend may cache. Two effects asking for the same description may share one sampler, and the same texture
 * read through two samplers in one frame is two bindings rather than two uploads.</p>
 */
public interface Sampler extends AutoCloseable {

    /** What this sampler was created from. */
    SamplerDesc desc();

    @Override
    void close();
}
