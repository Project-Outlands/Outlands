package net.minecraftforge.client.render.api;

import java.nio.ByteBuffer;

/**
 * Geometry the API owns: a vertex buffer and, optionally, an index buffer.
 *
 * <p><b>Uploaded whole, then drawn many times.</b> A mesh is not a per-frame stream: something that rebuilds its
 * geometry every frame (a particle system, a trail) is a different shape and belongs with storage buffers and compute.
 * Keeping the two apart is what lets a backend place a mesh once - in an arena, at an offset it never has to revisit -
 * instead of re-uploading it every time the effect draws.</p>
 *
 * <p><b>Threads.</b> {@link #upload} may be called from a worker: chunk-shaped geometry is usually built off the render
 * thread, and the backend is responsible for making the vertices visible in a later frame. No draw may see a
 * half-written mesh, so an upload either replaces the contents entirely or does not happen.</p>
 */
public interface Mesh extends AutoCloseable {

    /** What this mesh was created from; its layout has to match the program that draws it. */
    MeshDesc desc();

    /**
     * Replaces the mesh's contents.
     *
     * @param vertices packed vertices in the layout's format
     * @param indices  packed indices, or {@code null} when the descriptor says {@link IndexType#NONE}
     */
    void upload(ByteBuffer vertices, ByteBuffer indices);

    /** Releases the buffers. Deferred to a frame boundary, never immediate. */
    @Override
    void close();
}
