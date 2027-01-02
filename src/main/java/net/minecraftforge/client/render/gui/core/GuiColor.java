package net.minecraftforge.client.render.gui.core;

import java.nio.ByteBuffer;

/**
 * ARGB color helpers matching the render API's RGBA byte-order vertex colors.
 *
 * <p>Every {@code int} color in the GUI layer is ARGB: alpha in the high byte, then red, green and blue. A value
 * that carries only {@code 0xRRGGBB} has an alpha of zero, so it draws nothing at all - silently, because nothing
 * about the call looks wrong. Sources that have no alpha - palettes, {@code 0xRRGGBB} literals - go through
 * {@link #opaque(int)}.</p>
 */
public final class GuiColor {
    public static final int WHITE = 0xFFFFFFFF;
    public static final int TRANSPARENT = 0;

    private GuiColor() {}

    public static int argb(int alpha, int red, int green, int blue) {
        return (alpha & 0xFF) << 24 | (red & 0xFF) << 16 | (green & 0xFF) << 8 | blue & 0xFF;
    }

    public static int alpha(int argb) {
        return argb >>> 24;
    }

    public static int red(int argb) {
        return argb >>> 16 & 0xFF;
    }

    public static int green(int argb) {
        return argb >>> 8 & 0xFF;
    }

    public static int blue(int argb) {
        return argb & 0xFF;
    }

    public static int withAlpha(int argb, int alpha) {
        return (alpha & 0xFF) << 24 | argb & 0x00FFFFFF;
    }

    /** An opaque color from an {@code 0xRRGGBB} value, for sources that carry no alpha of their own. */
    public static int opaque(int rgb) {
        return 0xFF000000 | rgb & 0x00FFFFFF;
    }

    /**
     * Writes one normalized RGBA byte tuple, in the order expected by {@code COLOR_4UB}.
     *
     * @param argb an ARGB color; an {@code 0xRRGGBB} value writes an alpha of zero
     */
    public static void writeRGBA(byte[] destination, int offset, int argb) {
        destination[offset] = (byte) red(argb);
        destination[offset + 1] = (byte) green(argb);
        destination[offset + 2] = (byte) blue(argb);
        destination[offset + 3] = (byte) alpha(argb);
    }

    /**
     * Writes one normalized RGBA byte tuple at the buffer's current position.
     *
     * @param argb an ARGB color; an {@code 0xRRGGBB} value writes an alpha of zero
     */
    public static void writeRGBA(ByteBuffer destination, int argb) {
        destination.put((byte) red(argb));
        destination.put((byte) green(argb));
        destination.put((byte) blue(argb));
        destination.put((byte) alpha(argb));
    }

    /** Converts legacy packed {@code 0xBBGGRR} colors to {@code 0xRRGGBB}. */
    public static int fromBgr(int color) {
        return (color & 0xFF) << 16 | color & 0xFF00 | color >>> 16 & 0xFF;
    }
}
