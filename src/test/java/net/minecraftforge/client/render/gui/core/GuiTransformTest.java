package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GuiTransformTest {
    @Test
    void identityLeavesPointsUnchanged() {
        GuiTransform transform = new GuiTransform();
        float[] out = new float[2];
        transform.transform(3.0f, 4.0f, out, 0);
        assertArrayEquals(new float[]{3.0f, 4.0f}, out);
    }

    @Test
    void translateThenScaleKeepsTranslationInParentUnits() {
        GuiTransform transform = new GuiTransform();
        transform.translate(10.0f, 20.0f);
        transform.scale(2.0f, 3.0f);
        float[] out = new float[2];
        transform.transform(1.0f, 1.0f, out, 0);
        assertArrayEquals(new float[]{12.0f, 23.0f}, out);
    }

    @Test
    void scaleThenTranslateScalesTheTranslation() {
        GuiTransform transform = new GuiTransform();
        transform.scale(2.0f, 3.0f);
        transform.translate(10.0f, 20.0f);
        float[] out = new float[2];
        transform.transform(0.0f, 0.0f, out, 0);
        assertArrayEquals(new float[]{20.0f, 60.0f}, out);
    }

    @Test
    void pushPopRestoresThePreviousMatrix() {
        GuiTransform transform = new GuiTransform(1);
        transform.translate(5.0f, 6.0f);
        transform.push();
        transform.translate(100.0f, 100.0f);
        transform.push();
        transform.scale(2.0f, 2.0f);
        transform.pop();
        transform.pop();
        float[] out = new float[2];
        transform.transform(0.0f, 0.0f, out, 0);
        assertArrayEquals(new float[]{5.0f, 6.0f}, out);
        assertEquals(0, transform.depth());
    }

    @Test
    void popWithoutPushFailsByName() {
        assertThrows(IllegalStateException.class, () -> new GuiTransform().pop());
    }

    @Test
    void writesColumnMajorMatrixForRetainedMeshDraws() {
        GuiTransform transform = new GuiTransform();
        transform.translate(10.0f, 20.0f);
        transform.scale(2.0f, 3.0f);
        float[] matrix = new float[16];
        transform.writeMatrix(matrix, 0);
        assertArrayEquals(new float[]{2, 0, 0, 0, 0, 3, 0, 0, 0, 0, 1, 0, 10, 20, 0, 1}, matrix);
    }

    @Test
    void snapshotCopiesTheMatrixAndOutlivesLaterChanges() {
        GuiTransform transform = new GuiTransform();
        transform.translate(10.0f, 20.0f);
        transform.scale(2.0f, 3.0f);
        GuiTransform.Snapshot snapshot = transform.snapshot();

        transform.translate(100.0f, 100.0f);
        transform.scale(2.0f, 2.0f);

        float[] out = new float[2];
        snapshot.transform(1.0f, 1.0f, out, 0);
        assertArrayEquals(new float[]{12.0f, 23.0f}, out);

        float[] matrix = new float[16];
        snapshot.writeMatrix(matrix, 0);
        assertArrayEquals(new float[]{2, 0, 0, 0, 0, 3, 0, 0, 0, 0, 1, 0, 10, 20, 0, 1}, matrix);

        transform.transform(1.0f, 1.0f, out, 0);
        assertArrayEquals(new float[]{214.0f, 326.0f}, out);
    }
}
