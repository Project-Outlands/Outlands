package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuadBatchTest {
    @Test
    void writesSixVerticesWithTheDocumentedStrideAndWinding() {
        QuadBatch batch = new QuadBatch(1);
        int color = 0x12345678;
        batch.addRect(1.0f, 2.0f, 3.0f, 4.0f, color);

        assertEquals(1, batch.quadCount());
        assertEquals(6, batch.vertexCount());
        assertEquals(QuadBatch.BYTES_PER_QUAD, batch.data().remaining());

        ByteBuffer data = batch.data().order(ByteOrder.nativeOrder());
        assertEquals(1.0f, data.getFloat(0));
        assertEquals(2.0f, data.getFloat(4));
        assertEquals(0.0f, data.getFloat(8));
        assertEquals(0.0f, data.getFloat(12));
        assertEquals(0.0f, data.getFloat(16));

        assertEquals(4.0f, data.getFloat(QuadBatch.STRIDE));
        assertEquals(2.0f, data.getFloat(QuadBatch.STRIDE + 4));
        assertEquals(1.0f, data.getFloat(QuadBatch.STRIDE + 12));
        assertEquals(0.0f, data.getFloat(QuadBatch.STRIDE + 16));

        assertEquals(4.0f, data.getFloat(QuadBatch.STRIDE * 2));
        assertEquals(6.0f, data.getFloat(QuadBatch.STRIDE * 2 + 4));
        assertEquals(1.0f, data.getFloat(QuadBatch.STRIDE * 2 + 12));
        assertEquals(1.0f, data.getFloat(QuadBatch.STRIDE * 2 + 16));

        assertArrayEquals(new byte[]{0x34, 0x56, 0x78, 0x12},
                new byte[]{data.get(20), data.get(21), data.get(22), data.get(23)});
    }

    @Test
    void gradientRectanglesKeepPerCornerColors() {
        QuadBatch batch = new QuadBatch(1);
        batch.addGradientRect(0.0f, 0.0f, 1.0f, 1.0f, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00);
        ByteBuffer data = batch.data();
        assertEquals(0xFF, Byte.toUnsignedInt(data.get(QuadBatch.STRIDE * 0 + 20)));
        assertEquals(0xFF, Byte.toUnsignedInt(data.get(QuadBatch.STRIDE * 1 + 21)));
        assertEquals(0xFF, Byte.toUnsignedInt(data.get(QuadBatch.STRIDE * 2 + 22)));
        assertEquals(0xFF, Byte.toUnsignedInt(data.get(QuadBatch.STRIDE * 5 + 20)));
        assertEquals(0xFF, Byte.toUnsignedInt(data.get(QuadBatch.STRIDE * 5 + 21)));
    }

    @Test
    void growsWithoutLosingEarlierQuadsAndClearsReusedStorage() {
        QuadBatch batch = new QuadBatch(1);
        batch.addRect(0.0f, 0.0f, 1.0f, 1.0f, GuiColor.WHITE);
        batch.addRect(2.0f, 0.0f, 1.0f, 1.0f, GuiColor.WHITE);
        assertTrue(batch.capacityQuads() >= 2);
        assertEquals(2 * QuadBatch.BYTES_PER_QUAD, batch.data().remaining());
        assertEquals(2.0f, batch.data().order(ByteOrder.nativeOrder()).getFloat(QuadBatch.BYTES_PER_QUAD));

        batch.clear();
        assertTrue(batch.isEmpty());
        assertEquals(0, batch.data().remaining());
    }

    @Test
    void transformsCornersOnTheCpu() {
        QuadBatch batch = new QuadBatch(1);
        GuiTransform transform = new GuiTransform();
        transform.translate(10.0f, 20.0f);
        transform.scale(2.0f, 3.0f);
        batch.addRect(transform, 1.0f, 1.0f, 2.0f, 3.0f, GuiColor.WHITE);
        ByteBuffer data = batch.data().order(ByteOrder.nativeOrder());
        assertEquals(12.0f, data.getFloat(0));
        assertEquals(23.0f, data.getFloat(4));
    }

    @Test
    void rejectsInvalidRectangles() {
        QuadBatch batch = new QuadBatch(1);
        assertThrows(IllegalArgumentException.class, () -> batch.addRect(0.0f, 0.0f, -1.0f, 1.0f, GuiColor.WHITE));
        assertThrows(IllegalArgumentException.class,
                () -> batch.addRect(0.0f, 0.0f, Float.NaN, 1.0f, GuiColor.WHITE));
    }

    @Test
    void writesTheRequestedDepthIntoSubsequentVertices() {
        QuadBatch batch = new QuadBatch(1);
        batch.setZ(0.25f);
        batch.addRect(0.0f, 0.0f, 1.0f, 1.0f, GuiColor.WHITE);
        assertEquals(0.25f, batch.z());
        assertEquals(0.25f, batch.data().order(ByteOrder.nativeOrder()).getFloat(8));
    }
}
