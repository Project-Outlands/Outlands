package net.minecraftforge.client.render.api;

import java.nio.ByteBuffer;

/**
 * Geometry the API owns: a vertex buffer and, optionally, an index buffer.
 *
 * <p>Upload once and draw repeatedly, or reuse the mesh for multiple batches in one frame. Each upload
 * publishes a complete vertex/index pair. In {@code upload(A); draw(); upload(B); draw();} the first draw
 * keeps A and the second uses B, even when the pass executes later.</p>
 */
public interface Mesh extends AutoCloseable {

    /** What this mesh was created from; its layout has to match the program that draws it. */
    MeshDesc desc();

    /**
     * Replaces the mesh's contents from the remaining bytes of the buffers. Allowed from workers; buffers can
     * be reused on return. Multi-byte components and indices use native byte order.
     *
     * @param vertices packed vertices in the layout's format
     * @param indices  packed indices, or {@code null} when the descriptor says {@link IndexType#NONE}
     */
    void upload(ByteBuffer vertices, ByteBuffer indices);

    /** Closes this handle without invalidating already submitted geometry. */
    @Override
    void close();
}
