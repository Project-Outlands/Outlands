package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;

/** Validation and row layout for API texture uploads on the GL backend. */
final class GlTextureUploads {

    private GlTextureUploads() {}

    static Region whole(TextureDesc desc, int level) {
        validateLevel(level);
        return new Region(level, 0, 0, desc.width(), desc.height(), true);
    }

    static Region region(TextureDesc desc, int level, int x, int y, int width, int height) {
        validateLevel(level);
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("a texture region needs a positive size: " + width + "x" + height);
        }
        if (x < 0 || y < 0 || x > desc.width() - width || y > desc.height() - height) {
            throw new IllegalArgumentException("texture region " + x + "," + y + " " + width + "x" + height
                    + " is outside " + desc.width() + "x" + desc.height());
        }
        return new Region(level, x, y, width, height, false);
    }

    static int expectedBytes(TextureDesc desc, Region region) {
        return Math.multiplyExact(Math.multiplyExact(region.width(), region.height()),
                bytesPerPixel(desc.format()));
    }

    static int bytesPerPixel(TextureFormat format) {
        return switch (format) {
            case R8_UNORM -> 1;
            case RGBA8_UNORM, RGBA8_SRGB, DEPTH32 -> 4;
            case RGBA16_SFLOAT -> 8;
        };
    }

    /** GL's texture origin is lower-left; API upload rows are top-first. */
    static int glY(TextureDesc desc, Region region) {
        return desc.height() - region.y() - region.height();
    }

    /** Copies tightly packed top-first rows into a direct buffer in GL's bottom-first order. */
    static ByteBuffer flipRows(ByteBuffer source, Region region, TextureDesc desc) {
        int expected = expectedBytes(desc, region);
        if (source.remaining() != expected) {
            throw new IllegalArgumentException("texture upload has " + source.remaining() + " bytes, expected "
                    + expected + " for " + region.width() + "x" + region.height() + " " + desc.format());
        }
        int rowBytes = Math.multiplyExact(region.width(), bytesPerPixel(desc.format()));
        ByteBuffer flipped = BufferUtils.createByteBuffer(expected);
        int start = source.position();
        for (int row = 0; row < region.height(); row++) {
            int sourceRow = start + (region.height() - 1 - row) * rowBytes;
            for (int column = 0; column < rowBytes; column++) {
                flipped.put(source.get(sourceRow + column));
            }
        }
        flipped.flip();
        return flipped;
    }

    private static void validateLevel(int level) {
        if (level != 0) {
            throw new UnsupportedOperationException("the GL render API currently uploads level 0 only");
        }
    }

    record Region(int level, int x, int y, int width, int height, boolean whole) {}
}
