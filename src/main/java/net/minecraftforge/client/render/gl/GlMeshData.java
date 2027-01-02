package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.MeshDesc;

import org.jspecify.annotations.Nullable;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;

/**
 * One upload of a mesh's contents: the vertex and index data, copied, with the counts that go with them.
 *
 * <p><b>Why this is one value rather than four fields on the mesh.</b> {@code Mesh.upload} may be called from a worker
 * thread while the render thread draws, and the contract is that a draw sees either the whole upload or none of it.
 * Publishing one immutable object through one volatile write is what makes that true; four fields written in sequence
 * are four chances to be seen half-updated - new counts against old buffers being the one that draws a picture
 * nobody asked for.</p>
 */
final class GlMeshData {

    private final ByteBuffer vertices;
    private final @Nullable ByteBuffer indices;
    private final int vertexCount;
    private final int indexCount;

    private GlMeshData(ByteBuffer vertices, @Nullable ByteBuffer indices, int vertexCount, int indexCount) {
        this.vertices = vertices;
        this.indices = indices;
        this.vertexCount = vertexCount;
        this.indexCount = indexCount;
    }

    /**
     * Validates an upload against the mesh it belongs to and copies it.
     *
     * @throws IllegalArgumentException if the data is not a whole number of vertices or indices, or if the index
     *                                  buffer does not match the mesh's index type
     */
    static GlMeshData of(MeshDesc desc, ByteBuffer vertices, @Nullable ByteBuffer indices) {
        if (vertices == null) {
            throw new IllegalArgumentException("a mesh upload needs vertices");
        }
        if (vertices.remaining() % desc.layout().stride() != 0) {
            throw new IllegalArgumentException("vertex data is not a whole number of vertices");
        }
        if ((indices == null) != (desc.indices() == IndexType.NONE)) {
            throw new IllegalArgumentException("the index buffer does not match the mesh's index type");
        }
        if (indices != null && indices.remaining() % desc.indexSize() != 0) {
            throw new IllegalArgumentException("index data is not a whole number of indices");
        }
        int vertexCount = vertices.remaining() / desc.layout().stride();
        int indexCount = indices == null ? 0 : indices.remaining() / desc.indexSize();
        return new GlMeshData(copy(vertices), indices == null ? null : copy(indices), vertexCount, indexCount);
    }

    /** The vertex data, ready to hand to {@code glBufferData}: direct, positioned at zero, limited to its size. */
    ByteBuffer vertices() {
        return vertices;
    }

    /** The index data, or null when the mesh has none. */
    @Nullable ByteBuffer indices() {
        return indices;
    }

    int vertexCount() {
        return vertexCount;
    }

    int indexCount() {
        return indexCount;
    }

    private static ByteBuffer copy(ByteBuffer source) {
        ByteBuffer copy = BufferUtils.createByteBuffer(source.remaining());
        copy.put(source.duplicate()).flip();
        return copy;
    }
}
