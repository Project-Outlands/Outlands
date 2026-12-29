package net.minecraftforge.client.render.gui.core;

/** Converts logical GUI rectangles into target-pixel rectangles. */
public final class GuiScale {
    private GuiScale() {}

    /** A target-pixel rectangle with a top-left origin. */
    public record PixelRect(int x, int y, int width, int height) {
        public PixelRect {
            if (width < 0 || height < 0) throw new IllegalArgumentException("PixelRect dimensions must be non-negative");
        }

        public boolean isEmpty() {
            return width == 0 || height == 0;
        }

        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean contains(int px, int py) {
            return px >= x && py >= y && px < right() && py < bottom();
        }

        public PixelRect intersect(PixelRect other) {
            int left = Math.max(x, other.x);
            int top = Math.max(y, other.y);
            int right = Math.min(right(), other.right());
            int bottom = Math.min(bottom(), other.bottom());
            if (right <= left || bottom <= top) return new PixelRect(left, top, 0, 0);
            return new PixelRect(left, top, right - left, bottom - top);
        }
    }

    /**
     * Converts a logical rectangle using the ratio between the physical viewport and the logical GUI size.
     * Floor/ceil rounding grows the rectangle outwards, so a non-integer GUI scale never cuts off extra pixels.
     */
    public static PixelRect toPixels(int viewportWidth, int viewportHeight, int guiWidth, int guiHeight,
                                     float x, float y, float width, float height) {
        if (viewportWidth < 0 || viewportHeight < 0) {
            throw new IllegalArgumentException("Viewport dimensions must be non-negative");
        }
        if (guiWidth <= 0 || guiHeight <= 0) {
            throw new IllegalArgumentException("GUI dimensions must be positive");
        }
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(width) || !Float.isFinite(height)) {
            throw new IllegalArgumentException("GUI rectangle must be finite");
        }
        if (width < 0.0f || height < 0.0f) {
            throw new IllegalArgumentException("GUI rectangle dimensions must be non-negative");
        }
        if (viewportWidth == 0 || viewportHeight == 0 || width == 0.0f || height == 0.0f) {
            return new PixelRect(0, 0, 0, 0);
        }

        float scaleX = viewportWidth / (float) guiWidth;
        float scaleY = viewportHeight / (float) guiHeight;
        int left = clamp((int) Math.floor(x * scaleX), 0, viewportWidth);
        int top = clamp((int) Math.floor(y * scaleY), 0, viewportHeight);
        int right = clamp((int) Math.ceil((x + width) * scaleX), 0, viewportWidth);
        int bottom = clamp((int) Math.ceil((y + height) * scaleY), 0, viewportHeight);
        if (right <= left || bottom <= top) return new PixelRect(left, top, 0, 0);
        return new PixelRect(left, top, right - left, bottom - top);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }
}
