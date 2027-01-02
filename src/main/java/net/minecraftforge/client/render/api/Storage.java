package net.minecraftforge.client.render.api;

import java.nio.ByteBuffer;

/**
 * A shader-visible buffer: the data half of a compute effect.
 *
 * <p>Fixed size at creation. Growing one is "create a bigger one and retire the old", not a reallocation in place:
 * every descriptor set that names it would otherwise be invalidated, including sets in frames still in flight.</p>
 */
public interface Storage extends AutoCloseable {

    /** What this buffer was created from. */
    StorageDesc desc();

    /**
     * Replaces the whole contents atomically. Allowed from workers; the source can be reused on return.
     *
     * <p>The size has to match the descriptor exactly; a partial write would leave the rest holding whatever the last
     * frame put there, which is the kind of bug that only shows up on the third frame.</p>
     */
    void write(ByteBuffer data);

    @Override
    void close();
}
