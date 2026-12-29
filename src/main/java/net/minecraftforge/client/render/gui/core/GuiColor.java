package net.minecraftforge.client.render.gui.core;

import java.nio.ByteBuffer;

/** ARGB color helpers matching the render API's RGBA byte-order vertex colors. */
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

    /** Writes one normalized RGBA byte tuple, in the order expected by {@code COLOR_4UB}. */
    public static void writeRGBA(byte[] destination, int offset, int argb) {
        destination[offset] = (byte) red(argb);
        destination[offset + 1] = (byte) green(argb);
        destination[offset + 2] = (byte) blue(argb);
        destination[offset + 3] = (byte) alpha(argb);
    }

    /** Writes one normalized RGBA byte tuple at the buffer's current position. */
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
