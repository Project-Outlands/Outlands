package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GuiProjectionTest {
    @Test
    void mapsGuiPixelsToVulkanClipSpaceWithYDown() {
        float[] matrix = new float[GuiProjection.MATRIX_SIZE];
        GuiProjection.set(800, 600, matrix, 0);
        float[] out = new float[3];

        GuiProjection.transform(matrix, 0, 0.0f, 0.0f, 0.0f, out, 0);
        assertArrayEquals(new float[]{-1.0f, 1.0f, 0.0f}, out);

        GuiProjection.transform(matrix, 0, 800.0f, 600.0f, 0.0f, out, 0);
        assertArrayEquals(new float[]{1.0f, -1.0f, 0.0f}, out);

        GuiProjection.transform(matrix, 0, 400.0f, 300.0f, 0.0f, out, 0);
        assertArrayEquals(new float[]{0.0f, 0.0f, 0.0f}, out);
    }

    @Test
    void mapsDepthZeroToOneIntoVulkanRange() {
        float[] matrix = new float[GuiProjection.MATRIX_SIZE];
        GuiProjection.set(800, 600, matrix, 0);
        float[] out = new float[3];
        GuiProjection.transform(matrix, 0, 400.0f, 300.0f, 1.0f, out, 0);
        assertEquals(1.0f, out[2]);
    }

    @Test
    void rejectsNonPositiveGuiDimensions() {
        float[] matrix = new float[GuiProjection.MATRIX_SIZE];
        assertThrows(IllegalArgumentException.class, () -> GuiProjection.set(0, 600, matrix, 0));
        assertThrows(IllegalArgumentException.class, () -> GuiProjection.set(800, -1, matrix, 0));
    }
}
