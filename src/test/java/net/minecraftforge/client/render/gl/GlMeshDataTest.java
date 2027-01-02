package net.minecraftforge.client.render.gl;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GlMeshDataTest {

    private static final VertexLayout LAYOUT = VertexLayout.of(DefaultVertexFormats.POSITION);

    private static MeshDesc mesh(IndexType indices) {
        return new MeshDesc(LAYOUT, indices, Topology.TRIANGLES);
    }

    private static ByteBuffer vertices(int count) {
        ByteBuffer buffer = ByteBuffer.allocate(count * LAYOUT.stride());
        for (int i = 0; i < count * LAYOUT.stride(); i++) {
            buffer.put((byte) i);
        }
        buffer.flip();
        return buffer;
    }

    @Test
    void anUploadIsOneValueWithItsOwnCounts() {
        GlMeshData data = GlMeshData.of(mesh(IndexType.U16), vertices(3), ByteBuffer.allocate(6));

        assertEquals(3, data.vertexCount());
        assertEquals(3, data.indexCount());
        assertEquals(3 * LAYOUT.stride(), data.vertices().remaining());
        assertEquals(6, data.indices().remaining());
    }

    @Test
    void everyUploadIsADistinctValueSoADrawSeesAllOfItOrNoneOfIt() {
        ByteBuffer source = vertices(2);
        GlMeshData first = GlMeshData.of(mesh(IndexType.NONE), source, null);
        GlMeshData second = GlMeshData.of(mesh(IndexType.NONE), source, null);

        assertNotSame(first, second, "two uploads are two values; identity is what the mesh compares");
    }

    @Test
    void anUploadOwnsItsData() {
        ByteBuffer source = vertices(1);
        GlMeshData data = GlMeshData.of(mesh(IndexType.NONE), source, null);
        byte before = data.vertices().get(0);

        source.put(0, (byte) (before + 1));

        assertEquals(before, data.vertices().get(0), "the caller writing into its own buffer afterwards must not"
                + " change what the mesh draws");
        assertEquals(0, data.vertices().position(), "and the copy is positioned for glBufferData");
    }

    @Test
    void aMeshWithoutIndicesTakesNoIndexBuffer() {
        GlMeshData data = GlMeshData.of(mesh(IndexType.NONE), vertices(1), null);

        assertNull(data.indices());
        assertEquals(0, data.indexCount());
    }

    @Test
    void partialVerticesAreRefused() {
        ByteBuffer ragged = ByteBuffer.allocate(LAYOUT.stride() + 1);

        assertThrows(IllegalArgumentException.class, () -> GlMeshData.of(mesh(IndexType.NONE), ragged, null));
    }

    @Test
    void theIndexBufferHasToMatchTheMeshesIndexType() {
        assertThrows(IllegalArgumentException.class,
                () -> GlMeshData.of(mesh(IndexType.NONE), vertices(1), ByteBuffer.allocate(2)),
                "a mesh that says it has no indices cannot be handed some");
        assertThrows(IllegalArgumentException.class,
                () -> GlMeshData.of(mesh(IndexType.U16), vertices(1), null),
                "and a mesh that says it has indices has to be handed them");
    }

    @Test
    void partialIndicesAreRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> GlMeshData.of(mesh(IndexType.U16), vertices(1), ByteBuffer.allocate(3)));
        assertThrows(IllegalArgumentException.class,
                () -> GlMeshData.of(mesh(IndexType.U32), vertices(1), ByteBuffer.allocate(6)));
    }
}
