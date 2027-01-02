package net.minecraftforge.client.render.gl;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlFullscreenVerticesTest {
    @Test
    void triangleCoversTheTargetWithVulkanWindingAndTopLeftUvs() {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION_TEX);
        ByteBuffer vertices = GlRenderApi.fullscreenVertices(layout);
        assertEquals(3 * layout.stride(), vertices.remaining(), "three whole vertices");

        float[] positions = new float[9];
        float[] uvs = new float[6];
        for (int vertex = 0; vertex < 3; vertex++) {
            positions[vertex * 3] = vertices.getFloat();
            positions[vertex * 3 + 1] = vertices.getFloat();
            positions[vertex * 3 + 2] = vertices.getFloat();
            uvs[vertex * 2] = vertices.getFloat();
            uvs[vertex * 2 + 1] = vertices.getFloat();
        }

        assertArray(positions, -1, -1, 0, -1, 3, 0, 3, -1, 0);
        assertArray(uvs, 0, 0, 0, 2, 2, 0);
        float area = (positions[3] - positions[0]) * (positions[7] - positions[1])
                - (positions[4] - positions[1]) * (positions[6] - positions[0]);
        assertEquals(-16.0f, area, 0.0f, "negative signed area is counter-clockwise in y-down framebuffer space");
    }

    private static void assertArray(float[] actual, float... expected) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual[i], 0.0f, "element " + i);
        }
    }
}
