package net.minecraftforge.client.render.api;

/**
 * How a {@link Storage} buffer is used, which is what tells the backend what to synchronise.
 *
 * <p>The reason this is declared rather than inferred: a buffer a compute pass writes and a draw reads has to be
 * made visible between the two, and the backend cannot see which of those a shader does. The mod knows, so the mod
 * says.</p>
 */
public enum Access {
    /** Read by a shader, never written. */
    READ,
    /** Written by a shader, never read by one. */
    WRITE,
    /** Both, in either order, across the frame. */
    READ_WRITE
}
