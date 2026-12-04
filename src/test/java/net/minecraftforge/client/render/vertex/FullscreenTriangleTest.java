package net.minecraftforge.client.render.vertex;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormatElement;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The three vertices a full-screen pass is drawn from.
 *
 * <p><b>What this pins.</b> The triangle is the one piece of geometry the backend supplies instead of the mod, so
 * two things have to be right about it and neither is visible in a screenshot: the three corners have to cover the
 * whole clip rectangle (a corner in the wrong place leaves a strip of the target unpainted), and the texture
 * coordinates have to follow the clip position (the API's targets say that v = 0 is their bottom edge, and a
 * full-screen effect that sampled its own target upside down would be a picture nobody can explain).</p>
 *
 * <p>The offsets are read from the layout rather than written down, so the test follows the layout if it ever
 * changes - and a test with the offsets written down would keep passing after the layout moved them.</p>
 */
class FullscreenTriangleTest {

    private static final VertexLayout LAYOUT = VertexLayout.of(DefaultVertexFormats.ITEM);

    @Test
    void theCornersCoverTheWholeClipRectangle() {
        byte[] bytes = FullscreenTriangle.vertices(LAYOUT);
        assertEquals(LAYOUT.stride() * FullscreenTriangle.VERTICES, bytes.length,
                "three vertices in the layout's stride");

        // The bottom-left corner, the bottom-right past the edge, and the top-left past the edge: the triangle
        // covers clip x in [-1, 1] and clip y in [-1, 1] with one primitive.
        assertPoint(bytes, 0, -1.0F, -1.0F);
        assertPoint(bytes, 1, 3.0F, -1.0F);
        assertPoint(bytes, 2, -1.0F, 3.0F);
    }

    @Test
    void theTextureCoordinatesFollowTheClipPosition() {
        byte[] bytes = FullscreenTriangle.vertices(LAYOUT);
        // u = (x + 1) / 2, v = (y + 1) / 2: the corner at clip (-1, -1) is (0, 0), and the two corners past the
        // edge are past it in their own direction, so the interpolation across the visible part is the same
        // (0, 0) to (1, 1) a quad would have given.
        assertUv(bytes, 0, 0.0F, 0.0F);
        assertUv(bytes, 1, 2.0F, 0.0F);
        assertUv(bytes, 2, 0.0F, 2.0F);
    }

    @Test
    void theColourIsWhiteSoItDoesNotTintTheShader() {
        byte[] bytes = FullscreenTriangle.vertices(LAYOUT);
        int offset = offsetOf(VertexFormatElement.EnumUsage.COLOR);
        for (int vertex = 0; vertex < FullscreenTriangle.VERTICES; vertex++) {
            int base = vertex * LAYOUT.stride() + offset;
            for (int i = 0; i < 4; i++) {
                assertEquals(255, bytes[base + i] & 0xFF,
                        "a vertex colour of black would multiply the shader's colour to black");
            }
        }
    }

    private static int offsetOf(VertexFormatElement.EnumUsage usage) {
        for (VertexLayout.Attribute attribute : LAYOUT.attributes()) {
            if (attribute.usage() == usage) {
                return attribute.offset();
            }
        }
        throw new IllegalStateException("the layout has no " + usage + " attribute");
    }

    private static void assertPoint(byte[] bytes, int vertex, float x, float y) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        int base = vertex * LAYOUT.stride() + offsetOf(VertexFormatElement.EnumUsage.POSITION);
        assertEquals(x, buffer.getFloat(base), 0.0F, "the x of vertex " + vertex);
        assertEquals(y, buffer.getFloat(base + 4), 0.0F, "the y of vertex " + vertex);
        assertEquals(-1.0F, buffer.getFloat(base + 8), 0.0F,
                "the z of vertex " + vertex + " is the near plane in GL's convention, so a full-screen pass that"
                        + " passes the position through draws at the nearest depth");
    }

    private static void assertUv(byte[] bytes, int vertex, float u, float v) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        int base = vertex * LAYOUT.stride() + offsetOf(VertexFormatElement.EnumUsage.UV);
        assertEquals(u, buffer.getFloat(base), 1.0e-6F, "the u of vertex " + vertex);
        assertEquals(v, buffer.getFloat(base + 4), 1.0e-6F, "the v of vertex " + vertex);
    }
}
