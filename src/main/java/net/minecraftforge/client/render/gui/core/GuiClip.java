package net.minecraftforge.client.render.gui.core;

/** A stack of intersected logical GUI clip rectangles. */
public final class GuiClip {
    private static final int INITIAL_DEPTH = 8;

    private float[] rectangles = new float[INITIAL_DEPTH * 4];
    private int depth;

    public void push(float x, float y, float width, float height) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(width) || !Float.isFinite(height)) {
            throw new IllegalArgumentException("Clip rectangle must be finite");
        }
        if (width < 0.0f || height < 0.0f) {
            throw new IllegalArgumentException("Clip rectangle dimensions must be non-negative");
        }

        float left = x;
        float top = y;
        float right = x + width;
        float bottom = y + height;
        if (depth > 0) {
            int offset = (depth - 1) * 4;
            left = Math.max(left, rectangles[offset]);
            top = Math.max(top, rectangles[offset + 1]);
            right = Math.min(right, rectangles[offset + 2]);
            bottom = Math.min(bottom, rectangles[offset + 3]);
            if (right < left) right = left;
            if (bottom < top) bottom = top;
        }

        ensureCapacity();
        int offset = depth * 4;
        rectangles[offset] = left;
        rectangles[offset + 1] = top;
        rectangles[offset + 2] = right;
        rectangles[offset + 3] = bottom;
        depth++;
    }

    public void pop() {
        if (depth == 0) throw new IllegalStateException("GuiClip stack underflow");
        depth--;
    }

    public void clear() {
        depth = 0;
    }

    public int depth() {
        return depth;
    }

    public boolean isEmpty() {
        return depth == 0 || width() <= 0.0f || height() <= 0.0f;
    }

    public float left() {
        return depth == 0 ? Float.NEGATIVE_INFINITY : rectangles[(depth - 1) * 4];
    }

    public float top() {
        return depth == 0 ? Float.NEGATIVE_INFINITY : rectangles[(depth - 1) * 4 + 1];
    }

    public float right() {
        return depth == 0 ? Float.POSITIVE_INFINITY : rectangles[(depth - 1) * 4 + 2];
    }

    public float bottom() {
        return depth == 0 ? Float.POSITIVE_INFINITY : rectangles[(depth - 1) * 4 + 3];
    }

    public float width() {
        return right() - left();
    }

    public float height() {
        return bottom() - top();
    }

    public boolean contains(float x, float y) {
        return depth > 0 && x >= left() && y >= top() && x < right() && y < bottom();
    }

    public GuiScale.PixelRect toPixels(int viewportWidth, int viewportHeight, int guiWidth, int guiHeight) {
        if (depth == 0) return null;
        return GuiScale.toPixels(viewportWidth, viewportHeight, guiWidth, guiHeight,
                left(), top(), width(), height());
    }

    private void ensureCapacity() {
        if (depth < rectangles.length / 4) return;
        float[] grown = new float[rectangles.length * 2];
        System.arraycopy(rectangles, 0, grown, 0, rectangles.length);
        rectangles = grown;
    }
}
