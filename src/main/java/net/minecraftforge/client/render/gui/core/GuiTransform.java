package net.minecraftforge.client.render.gui.core;

/**
 * A small allocation-free 2D affine transform stack.
 *
 * <p>The matrix is stored as {@code x' = a*x + c*y + e}, {@code y' = b*x + d*y + f}. Translations and scales
 * post-multiply the current matrix, matching the order in which GUI callers issue them.</p>
 */
public final class GuiTransform {
    private static final int INITIAL_DEPTH = 8;

    private final float[] matrix = new float[6];
    private float[] stack;
    private int depth;

    public GuiTransform() {
        this(INITIAL_DEPTH);
    }

    public GuiTransform(int initialStackCapacity) {
        if (initialStackCapacity < 0) throw new IllegalArgumentException("initialStackCapacity must be non-negative");
        stack = new float[Math.max(INITIAL_DEPTH, initialStackCapacity) * 6];
        identity();
    }

    public void identity() {
        matrix[0] = 1.0f;
        matrix[1] = 0.0f;
        matrix[2] = 0.0f;
        matrix[3] = 1.0f;
        matrix[4] = 0.0f;
        matrix[5] = 0.0f;
    }

    public void translate(float x, float y) {
        matrix[4] += matrix[0] * x + matrix[2] * y;
        matrix[5] += matrix[1] * x + matrix[3] * y;
    }

    public void scale(float x, float y) {
        matrix[0] *= x;
        matrix[1] *= x;
        matrix[2] *= y;
        matrix[3] *= y;
    }

    /** Saves the current matrix. */
    public void push() {
        if (depth == stack.length / 6) {
            float[] grown = new float[stack.length * 2];
            System.arraycopy(stack, 0, grown, 0, stack.length);
            stack = grown;
        }
        int offset = depth * 6;
        System.arraycopy(matrix, 0, stack, offset, 6);
        depth++;
    }

    /** Restores the most recently saved matrix. */
    public void pop() {
        if (depth == 0) throw new IllegalStateException("GuiTransform stack underflow");
        depth--;
        int offset = depth * 6;
        System.arraycopy(stack, offset, matrix, 0, 6);
    }

    public void reset() {
        depth = 0;
        identity();
    }

    public int depth() {
        return depth;
    }

    /** Writes the transformed point into {@code out[offset]} and {@code out[offset + 1]}. */
    public void transform(float x, float y, float[] out, int offset) {
        out[offset] = matrix[0] * x + matrix[2] * y + matrix[4];
        out[offset + 1] = matrix[1] * x + matrix[3] * y + matrix[5];
    }

    /** Writes the affine transform as a column-major 4x4 matrix. */
    public void writeMatrix(float[] out, int offset) {
        if (out.length - offset < 16) throw new IllegalArgumentException("Destination is too small for a 4x4 matrix");
        out[offset] = matrix[0];
        out[offset + 1] = matrix[1];
        out[offset + 2] = 0.0f;
        out[offset + 3] = 0.0f;
        out[offset + 4] = matrix[2];
        out[offset + 5] = matrix[3];
        out[offset + 6] = 0.0f;
        out[offset + 7] = 0.0f;
        out[offset + 8] = 0.0f;
        out[offset + 9] = 0.0f;
        out[offset + 10] = 1.0f;
        out[offset + 11] = 0.0f;
        out[offset + 12] = matrix[4];
        out[offset + 13] = matrix[5];
        out[offset + 14] = 0.0f;
        out[offset + 15] = 1.0f;
    }

    /** An immutable copy of the current matrix, for callers that have to mirror it into another drawing API. */
    public Snapshot snapshot() {
        return new Snapshot(matrix[0], matrix[1], matrix[2], matrix[3], matrix[4], matrix[5]);
    }

    /**
     * An immutable 2D affine transform: {@code x' = a*x + c*y + e}, {@code y' = b*x + d*y + f}.
     *
     * <p>Handed out by {@link #snapshot()} and by the canvas. It never changes after it was taken, so a caller that
     * mirrors it into a legacy drawing path cannot be moved underneath by later canvas calls.</p>
     */
    public record Snapshot(float a, float b, float c, float d, float e, float f) {
        /** Writes the transformed point into {@code out[offset]} and {@code out[offset + 1]}. */
        public void transform(float x, float y, float[] out, int offset) {
            out[offset] = a * x + c * y + e;
            out[offset + 1] = b * x + d * y + f;
        }

        /** Writes the transform as a column-major 4x4 matrix. */
        public void writeMatrix(float[] out, int offset) {
            if (out.length - offset < 16) {
                throw new IllegalArgumentException("Destination is too small for a 4x4 matrix");
            }
            out[offset] = a;
            out[offset + 1] = b;
            out[offset + 2] = 0.0f;
            out[offset + 3] = 0.0f;
            out[offset + 4] = c;
            out[offset + 5] = d;
            out[offset + 6] = 0.0f;
            out[offset + 7] = 0.0f;
            out[offset + 8] = 0.0f;
            out[offset + 9] = 0.0f;
            out[offset + 10] = 1.0f;
            out[offset + 11] = 0.0f;
            out[offset + 12] = e;
            out[offset + 13] = f;
            out[offset + 14] = 0.0f;
            out[offset + 15] = 1.0f;
        }
    }

    public float a() {
        return matrix[0];
    }

    public float b() {
        return matrix[1];
    }

    public float c() {
        return matrix[2];
    }

    public float d() {
        return matrix[3];
    }

    public float e() {
        return matrix[4];
    }

    public float f() {
        return matrix[5];
    }
}
