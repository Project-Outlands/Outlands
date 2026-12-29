package net.minecraftforge.client.render.gui.core;

import java.util.Arrays;

/**
 * Builds a Vulkan-convention orthographic projection for GUI pixels: top-left origin, y growing downwards and depth
 * in {@code [0, 1]}. Matrices are column-major, like the render API's matrix uniforms.
 */
public final class GuiProjection {
    public static final int MATRIX_SIZE = 16;

    private GuiProjection() {}

    /** Writes a projection for a GUI of {@code width} by {@code height} logical pixels. */
    public static void set(int width, int height, float[] destination, int offset) {
        set(0.0f, 0.0f, width, height, 0.0f, 1.0f, destination, offset);
    }

    /**
     * Writes an orthographic projection with explicit bounds. {@code top} is the smaller y coordinate and
     * {@code bottom} the larger one for a y-down GUI; the top edge maps to NDC {@code -1}.
     */
    public static void set(float left, float top, float right, float bottom, float zNear, float zFar,
                           float[] destination, int offset) {
        if (!(right > left) || !(bottom > top) || !(zFar > zNear)) {
            throw new IllegalArgumentException("Projection bounds must have a positive extent");
        }
        if (destination.length - offset < MATRIX_SIZE) {
            throw new IllegalArgumentException("Destination is too small for a 4x4 matrix");
        }

        Arrays.fill(destination, offset, offset + MATRIX_SIZE, 0.0f);
        destination[offset] = 2.0f / (right - left);
        destination[offset + 5] = 2.0f / (bottom - top);
        destination[offset + 10] = 1.0f / (zFar - zNear);
        destination[offset + 12] = -(right + left) / (right - left);
        destination[offset + 13] = -(top + bottom) / (bottom - top);
        destination[offset + 14] = -zNear / (zFar - zNear);
        destination[offset + 15] = 1.0f;
    }

    /** Transforms a point by a column-major matrix, including the perspective divide. */
    public static void transform(float[] matrix, int matrixOffset, float x, float y, float z,
                                 float[] out, int outOffset) {
        float clipX = matrix[matrixOffset] * x + matrix[matrixOffset + 4] * y
                + matrix[matrixOffset + 8] * z + matrix[matrixOffset + 12];
        float clipY = matrix[matrixOffset + 1] * x + matrix[matrixOffset + 5] * y
                + matrix[matrixOffset + 9] * z + matrix[matrixOffset + 13];
        float clipZ = matrix[matrixOffset + 2] * x + matrix[matrixOffset + 6] * y
                + matrix[matrixOffset + 10] * z + matrix[matrixOffset + 14];
        float clipW = matrix[matrixOffset + 3] * x + matrix[matrixOffset + 7] * y
                + matrix[matrixOffset + 11] * z + matrix[matrixOffset + 15];
        if (clipW == 0.0f) throw new IllegalArgumentException("Projection produced w = 0");
        out[outOffset] = clipX / clipW;
        out[outOffset + 1] = clipY / clipW;
        out[outOffset + 2] = clipZ / clipW;
    }
}
