package net.minecraftforge.client.render.api;

import java.nio.ByteBuffer;

/**
 * The smaller levels of one RGBA8 image, generated on the CPU.
 *
 * <p><b>Why this is here.</b> {@link Texture#upload(ByteBuffer, int)} replaces one level and generates nothing, which
 * is right for a backend and leaves every mod that fills a dynamic atlas writing the same box filter. A sampler that
 * reads mips is a mod's decision; so are the levels it has to have uploaded first, and this is the tool that makes
 * them.</p>
 *
 * <p><b>Straight alpha survives.</b> Each texel's colour is weighted by its alpha, so a transparent texel - whose
 * colour is whatever the encoder left there, often black or white - neither darkens nor lightens the edge beside it.
 * A plain average leaves that fringe around every glyph and every cut-out. Alpha itself is the block's plain
 * average.</p>
 *
 * <p><b>The levels are the texture's own.</b> Level {@code n} is {@code max(1, size >> n)} pixels on each axis, the
 * rule {@link Texture#upload(ByteBuffer, int)} states, and {@link #maxLevels(int, int)} is how many of them a size
 * has. A chain may stop early - two levels above the base is what a small atlas wants - but it may not invent one
 * the texture does not have.</p>
 *
 * <p><b>Level zero is the caller's array, not a copy.</b> The smaller levels are computed here and now, so later
 * changes to the array only reach a texture through a {@link #uploadTo(Texture, int)} that starts at level zero.</p>
 */
public final class MipChain {

    private final byte[][] pixels;
    private final int[] widths;
    private final int[] heights;

    private MipChain(byte[][] pixels, int[] widths, int[] heights) {
        this.pixels = pixels;
        this.widths = widths;
        this.heights = heights;
    }

    /** The whole chain of this image: every level the size has. */
    public static MipChain of(byte[] base, int width, int height) {
        return of(base, width, height, maxLevels(width, height));
    }

    /**
     * The first {@code levelCount} levels of this image, counting the base.
     *
     * @param base       tightly packed RGBA8 pixels, top row first
     * @param levelCount how many levels the chain has, base included; between one and {@link #maxLevels(int, int)}
     */
    public static MipChain of(byte[] base, int width, int height, int levelCount) {
        if (base == null) {
            throw new NullPointerException("base");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("a mip chain needs a positive size: " + width + "x" + height);
        }
        int expected = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (base.length != expected) {
            throw new IllegalArgumentException("a " + width + "x" + height + " RGBA8 image is " + expected
                    + " bytes, not " + base.length);
        }
        int available = maxLevels(width, height);
        if (levelCount < 1 || levelCount > available) {
            throw new IllegalArgumentException("a " + width + "x" + height + " image has " + available
                    + " levels, so a chain of " + levelCount + " is not one of them");
        }
        byte[][] pixels = new byte[levelCount][];
        int[] widths = new int[levelCount];
        int[] heights = new int[levelCount];
        pixels[0] = base;
        widths[0] = width;
        heights[0] = height;
        for (int level = 1; level < levelCount; level++) {
            widths[level] = Math.max(1, widths[level - 1] >> 1);
            heights[level] = Math.max(1, heights[level - 1] >> 1);
            pixels[level] = downsample(pixels[level - 1], widths[level - 1], heights[level - 1],
                    widths[level], heights[level]);
        }
        return new MipChain(pixels, widths, heights);
    }

    /** How many levels a size has, counting the base: the level whose size reaches one pixel, plus one. */
    public static int maxLevels(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("a mip chain needs a positive size: " + width + "x" + height);
        }
        return Math.max(0, 31 - Integer.numberOfLeadingZeros(Math.max(width, height))) + 1;
    }

    /** How many levels this chain has, counting the base. */
    public int levelCount() {
        return pixels.length;
    }

    /** The width of one level in pixels. */
    public int width(int level) {
        return widths[level];
    }

    /** The height of one level in pixels. */
    public int height(int level) {
        return heights[level];
    }

    /**
     * One level's pixels: tightly packed RGBA8, top row first, {@code width * height * 4} bytes.
     *
     * <p>Not a copy. Level zero is the array the chain was made from, and the smaller levels are this chain's own, so
     * a caller that writes into them changes what a later {@link #uploadTo(Texture)} sends.</p>
     */
    public byte[] pixels(int level) {
        if (level < 0 || level >= pixels.length) {
            throw new IndexOutOfBoundsException("level " + level + " is outside 0.." + (pixels.length - 1));
        }
        return pixels[level];
    }

    /**
     * Uploads every level above the base, leaving level zero to the caller.
     *
     * <p>This is the dynamic-atlas case: the base is updated a region at a time and then the levels above it are
     * replaced from the copy the caller keeps.</p>
     */
    public void uploadTo(Texture texture) {
        if (texture == null) {
            throw new NullPointerException("texture");
        }
        // A chain of one level - a one-pixel image - has nothing above the base, which is not an error.
        for (int level = 1; level < pixels.length; level++) {
            texture.upload(ByteBuffer.wrap(pixels[level]), level);
        }
    }

    /**
     * Uploads levels {@code fromLevel} and up.
     *
     * @param fromLevel the first level to upload; zero uploads the whole chain
     */
    public void uploadTo(Texture texture, int fromLevel) {
        if (texture == null) {
            throw new NullPointerException("texture");
        }
        if (fromLevel < 0 || fromLevel >= pixels.length) {
            throw new IndexOutOfBoundsException("level " + fromLevel + " is outside 0.." + (pixels.length - 1));
        }
        for (int level = fromLevel; level < pixels.length; level++) {
            texture.upload(ByteBuffer.wrap(pixels[level]), level);
        }
    }

    /**
     * One level down, by a box filter over the source area each destination pixel covers.
     *
     * <p>The level's size is {@code max(1, size >> 1)}, the size the texture says it has. An odd edge is shared by
     * the blocks on both sides of it rather than dropped, so no texel falls outside the filter: a 3x1 image whose
     * only opaque texel is the last one does not come out transparent. Colour is weighted by alpha and by area,
     * alpha is the plain area average, and a block with no alpha at all comes out transparent black.</p>
     */
    private static byte[] downsample(byte[] source, int width, int height, int nextWidth, int nextHeight) {
        return width == 2 * nextWidth && height == 2 * nextHeight
                ? downsampleAligned(source, width, height, nextWidth, nextHeight)
                : downsampleShared(source, width, height, nextWidth, nextHeight);
    }

    /** The common case: every destination pixel is exactly one 2x2 block of source texels. */
    private static byte[] downsampleAligned(byte[] source, int width, int height, int nextWidth, int nextHeight) {
        byte[] result = new byte[nextWidth * nextHeight * 4];
        for (int y = 0; y < nextHeight; y++) {
            int y0 = y * 2;
            int y1 = Math.min(y0 + 1, height - 1);
            for (int x = 0; x < nextWidth; x++) {
                int x0 = x * 2;
                int x1 = Math.min(x0 + 1, width - 1);

                float red = 0.0f;
                float green = 0.0f;
                float blue = 0.0f;
                float alpha = 0.0f;
                float weight = 0.0f;
                int samples = 0;
                for (int sy = y0; sy <= y1; sy++) {
                    for (int sx = x0; sx <= x1; sx++) {
                        int offset = (sy * width + sx) * 4;
                        float a = (source[offset + 3] & 0xFF) / 255.0f;
                        red += (source[offset] & 0xFF) * a;
                        green += (source[offset + 1] & 0xFF) * a;
                        blue += (source[offset + 2] & 0xFF) * a;
                        alpha += a;
                        weight += a;
                        samples++;
                    }
                }

                write(result, (y * nextWidth + x) * 4, red, green, blue, alpha, weight, samples);
            }
        }
        return result;
    }

    /** An odd axis: a destination pixel covers 2.5 source texels on it, and the edge texel is in both neighbours. */
    private static byte[] downsampleShared(byte[] source, int width, int height, int nextWidth, int nextHeight) {
        byte[] result = new byte[nextWidth * nextHeight * 4];
        for (int y = 0; y < nextHeight; y++) {
            int firstY = (int) ((long) y * height / nextHeight);
            int lastY = (int) (((long) y + 1) * height + nextHeight - 1) / nextHeight - 1;
            for (int x = 0; x < nextWidth; x++) {
                int firstX = (int) ((long) x * width / nextWidth);
                int lastX = (int) (((long) x + 1) * width + nextWidth - 1) / nextWidth - 1;

                float red = 0.0f;
                float green = 0.0f;
                float blue = 0.0f;
                float alpha = 0.0f;
                float weight = 0.0f;
                float area = 0.0f;
                for (int sy = firstY; sy <= lastY; sy++) {
                    // Shares are in units of 1 / (nextWidth * nextHeight), which every texel of a pixel shares.
                    long shareY = Math.min((long) (y + 1) * height, (long) (sy + 1) * nextHeight)
                            - Math.max((long) y * height, (long) sy * nextHeight);
                    for (int sx = firstX; sx <= lastX; sx++) {
                        long shareX = Math.min((long) (x + 1) * width, (long) (sx + 1) * nextWidth)
                                - Math.max((long) x * width, (long) sx * nextWidth);
                        float share = (float) (shareX * shareY);
                        int offset = (sy * width + sx) * 4;
                        float a = (source[offset + 3] & 0xFF) / 255.0f * share;
                        red += (source[offset] & 0xFF) * a;
                        green += (source[offset + 1] & 0xFF) * a;
                        blue += (source[offset + 2] & 0xFF) * a;
                        alpha += a;
                        weight += a;
                        area += share;
                    }
                }

                write(result, (y * nextWidth + x) * 4, red, green, blue, alpha, weight, area);
            }
        }
        return result;
    }

    private static void write(byte[] result, int offset, float red, float green, float blue,
                              float alpha, float weight, float area) {
        if (weight > 0.0f) {
            result[offset] = (byte) Math.round(red / weight);
            result[offset + 1] = (byte) Math.round(green / weight);
            result[offset + 2] = (byte) Math.round(blue / weight);
        }
        result[offset + 3] = (byte) Math.round(alpha / area * 255.0f);
    }
}
