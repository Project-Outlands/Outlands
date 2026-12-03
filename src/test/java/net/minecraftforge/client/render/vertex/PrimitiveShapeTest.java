package net.minecraftforge.client.render.vertex;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The GL primitive to Vulkan topology conversion.
 *
 * <p>The counts are the part worth testing. A quad strip of {@code n} vertices is {@code (n-2)/2} quads because
 * consecutive quads share an edge, and a fan of {@code n} vertices is {@code n-2} triangles - treating either as a
 * fixed vertices-per-primitive produces a mesh that is right except for the last primitive, which is exactly the
 * kind of error that survives a screenshot.</p>
 */
class PrimitiveShapeTest {

    private static int[] indices(PrimitiveShape shape, int vertexCount) {
        byte[] bytes = shape.indices(vertexCount);
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        int[] result = new int[shape.indexCount(vertexCount)];
        for (int i = 0; i < result.length; i++) {
            result[i] = PrimitiveShape.index32(vertexCount) ? buffer.getInt() : buffer.getShort() & 0xFFFF;
        }
        return result;
    }

    @Test
    void aPolygonIsAFan() {
        // GL_POLYGON: a convex polygon of n vertices. GL documents the result as undefined for a non-convex one, which
        // is the same assumption a fan makes - so mode 9 and mode 6 produce the same indices. A mod in the pack draws
        // with mode 9, and rejecting it failed the whole frame.
        PrimitiveShape polygon = PrimitiveShape.ofGlMode(9);
        PrimitiveShape fan = PrimitiveShape.ofGlMode(6);

        assertEquals(fan.topology(), polygon.topology());
        assertEquals(fan.indexCount(7), polygon.indexCount(7));
        assertTrue(polygon.needsIndexing());

        java.nio.IntBuffer polygonIndices = java.nio.IntBuffer.allocate(polygon.indexCount(7));
        java.nio.IntBuffer fanIndices = java.nio.IntBuffer.allocate(fan.indexCount(7));
        polygon.writeIndices(7, polygonIndices);
        fan.writeIndices(7, fanIndices);
        assertEquals(fanIndices, polygonIndices, "the same fan, vertex for vertex");
    }

    @Test
    void modesVulkanAcceptsArePassedThroughWithoutIndices() {
        // These are drawn straight from the uploaded bytes; building an index buffer would be work for nothing.
        for (int mode : new int[] {0, 1, 3, 4, 5}) {
            PrimitiveShape shape = PrimitiveShape.ofGlMode(mode);
            assertFalse(shape.needsIndexing(), "GL mode " + mode + " needs no index buffer");
            assertThrows(IllegalArgumentException.class, () -> shape.indices(12),
                    "asking for indices for GL mode " + mode + " is a caller error");
        }
    }

    @Test
    void quadsBecomeTwoTrianglesEach() {
        PrimitiveShape shape = PrimitiveShape.ofGlMode(7);

        assertEquals(PrimitiveShape.Topology.TRIANGLE_LIST, shape.topology());
        assertTrue(shape.needsIndexing());
        assertEquals(12, shape.indexCount(8), "two quads is four triangles");

        // Two quads, so the second quad's indices start at 4 - the base offset is the thing a single-quad test
        // cannot check.
        assertArrayEquals(new int[] {0, 1, 2, 0, 2, 3, 4, 5, 6, 4, 6, 7}, indices(shape, 8));
    }

    @Test
    void quadStripSharesTheEdgeBetweenQuads() {
        PrimitiveShape shape = PrimitiveShape.ofGlMode(8);

        // Six vertices are two quads, not one and a half - and GL winds each quad (n, n+1, n+3, n+2), so the strip
        // closes over the far edge before the near one. The ascending order this used to assert is the same two
        // triangles with the opposite winding, which is a different picture once anything culls a face.
        assertEquals(12, shape.indexCount(6));
        assertArrayEquals(new int[] {0, 1, 3, 0, 3, 2, 2, 3, 5, 2, 5, 4}, indices(shape, 6));
    }

    @Test
    void triangleFanPivotsOnTheFirstVertex() {
        PrimitiveShape shape = PrimitiveShape.ofGlMode(6);

        // Five vertices are three triangles, not one.
        assertEquals(9, shape.indexCount(5));
        assertArrayEquals(new int[] {0, 1, 2, 0, 2, 3, 0, 3, 4}, indices(shape, 5));
    }

    @Test
    void lineLoopClosesBackToTheStart() {
        PrimitiveShape shape = PrimitiveShape.ofGlMode(2);

        assertEquals(8, shape.indexCount(4), "four segments for four vertices");
        assertArrayEquals(new int[] {0, 1, 1, 2, 2, 3, 3, 0}, indices(shape, 4));
    }

    @Test
    void shortCountsAreRejectedRatherThanSilentlyTruncated() {
        // Each of these would produce a wrong mesh if the count were rounded down instead.
        assertThrows(IllegalArgumentException.class, () -> PrimitiveShape.ofGlMode(7).indices(6),
                "six vertices is one and a half quads");
        assertThrows(IllegalArgumentException.class, () -> PrimitiveShape.ofGlMode(8).indices(5),
                "an odd quad strip has no last quad");
        assertThrows(IllegalArgumentException.class, () -> PrimitiveShape.ofGlMode(6).indices(2),
                "a fan needs three vertices for one triangle");
        assertThrows(IllegalArgumentException.class, () -> PrimitiveShape.ofGlMode(2).indices(1));
    }

    @Test
    void anUnknownModeIsLoud() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> PrimitiveShape.ofGlMode(42));
        assertTrue(thrown.getMessage().contains("42"), "the message has to name the mode: " + thrown.getMessage());
    }

    @Test
    void wideMeshesUseThirtyTwoBitIndices() {
        PrimitiveShape shape = PrimitiveShape.ofGlMode(7);

        assertFalse(PrimitiveShape.index32(0xFFFF), "65535 fits in 16 bits");
        assertTrue(PrimitiveShape.index32(0x10000), "65536 does not");
        assertEquals(0x10000 / 4 * 6 * Integer.BYTES, shape.indices(0x10000).length,
                "the index buffer widens as a whole, not per primitive");
    }

    @Test
    void writeIndicesMatchesIndexArray() {
        for (int mode : new int[] {2, 6, 7, 8}) {
            PrimitiveShape shape = PrimitiveShape.ofGlMode(mode);
            int vertexCount = switch (mode) {
                case 7 -> 8;
                case 8 -> 6;
                case 6 -> 5;
                case 2 -> 4;
                default -> throw new IllegalStateException();
            };
            int[] expected = shape.indexArray(vertexCount);
            java.nio.IntBuffer buffer = java.nio.IntBuffer.allocate(expected.length);
            int written = shape.writeIndices(vertexCount, buffer);
            assertEquals(expected.length, written);
            assertArrayEquals(expected, buffer.array());
        }
    }

    @Test
    void aQuadStripWindsEachQuadTheWayGlSpecifies() {
        // GL_QUAD_STRIP defines its quad as (n, n+1, n+3, n+2), not (n, n+1, n+2, n+3). The strip advances two
        // vertices per quad and the second edge closes the quad the other way round. Taking the four in ascending
        // order reverses the winding of both triangles, and winding is exactly what back-face culling tests - so a
        // strip drawn with GL_BACK culling showed the side GL would have hidden. Betweenlands' rift sky is one long
        // strip: the near half of a sphere, where the projected texture coordinates all land outside the sky it
        // samples. That is what made the rift a fan of triangles.
        PrimitiveShape strip = PrimitiveShape.ofGlMode(8);
        assertArrayEquals(new int[] {0, 1, 3, 0, 3, 2}, indices(strip, 4),
                "one quad of a strip: the second triangle closes over n+3 before n+2");
        assertArrayEquals(new int[] {0, 1, 3, 0, 3, 2, 2, 3, 5, 2, 5, 4}, indices(strip, 6),
                "and each further pair continues from the previous quad's last two vertices");
    }

    @Test
    void everyFormOfTheIndicesAgrees() {
        // The same split is written three times - into an IntBuffer, into an int[], and narrowed to 16-bit bytes - and
        // a winding fixed in two of them is still wrong. This pins them together, so the next change to one is a
        // failure in the other two rather than a picture that is wrong only on some draws.
        for (int mode : new int[] {6, 7, 8, 9}) {
            PrimitiveShape shape = PrimitiveShape.ofGlMode(mode);
            int vertices = mode == 7 ? 8 : mode == 8 ? 6 : 5;
            int[] array = shape.indexArray(vertices);

            int[] fromInts = new int[shape.indexCount(vertices)];
            java.nio.IntBuffer ints = java.nio.IntBuffer.allocate(fromInts.length);
            shape.writeIndices(vertices, ints);
            ints.rewind();
            ints.get(fromInts);
            assertArrayEquals(array, fromInts, "int[] and IntBuffer disagree for mode " + mode);

            assertArrayEquals(array, indices(shape, vertices),
                    "int[] and the 16-bit byte form disagree for mode " + mode);
        }
    }
}
