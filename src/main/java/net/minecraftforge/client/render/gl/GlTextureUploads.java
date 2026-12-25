package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;

/** Validation, mip layout and sampler mapping for API textures on the GL backend. */
final class GlTextureUploads {

    private GlTextureUploads() {}

    static Region whole(TextureDesc desc, int level) {
        validateLevel(desc, level);
        return new Region(level, 0, 0, levelWidth(desc, level), levelHeight(desc, level), true);
    }

    static Region region(TextureDesc desc, int level, int x, int y, int width, int height) {
        validateLevel(desc, level);
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("a texture region needs a positive size: " + width + "x" + height);
        }
        int levelWidth = levelWidth(desc, level);
        int levelHeight = levelHeight(desc, level);
        if (x < 0 || y < 0 || x > levelWidth - width || y > levelHeight - height) {
            throw new IllegalArgumentException("texture region " + x + "," + y + " " + width + "x" + height
                    + " is outside level " + level + " (" + levelWidth + "x" + levelHeight + ")");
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

    static int physicalMaxLevel(TextureDesc desc) {
        return physicalMaxLevel(desc.width(), desc.height());
    }

    static int physicalMaxLevel(int width, int height) {
        int size = Math.max(width, height);
        return Math.max(0, 31 - Integer.numberOfLeadingZeros(size));
    }

    static int levelWidth(TextureDesc desc, int level) {
        return Math.max(1, desc.width() >> level);
    }

    static int levelHeight(TextureDesc desc, int level) {
        return Math.max(1, desc.height() >> level);
    }

    static void validateSampler(TextureDesc desc) {
        SamplerDesc.MipRange mips = desc.sampler().mips();
        if (mips != null && mips.min() > physicalMaxLevel(desc)) {
            throw new IllegalArgumentException("sampler mip range starts at level " + mips.min()
                    + ", but a " + desc.width() + "x" + desc.height() + " texture only has levels 0.."
                    + physicalMaxLevel(desc));
        }
    }

    static int glMinFilter(SamplerDesc sampler) {
        boolean mipmapped = sampler.mips() != null && sampler.mips().max() > 0;
        if (!mipmapped) {
            return sampler.min() == SamplerDesc.Filter.NEAREST ? GL11.GL_NEAREST : GL11.GL_LINEAR;
        }
        return sampler.min() == SamplerDesc.Filter.NEAREST
                ? GL11.GL_NEAREST_MIPMAP_NEAREST
                : GL11.GL_LINEAR_MIPMAP_LINEAR;
    }

    static int sampledBaseLevel(TextureDesc desc) {
        SamplerDesc.MipRange mips = desc.sampler().mips();
        return mips != null && mips.max() > 0 ? mips.min() : 0;
    }

    static int sampledMaxLevel(TextureDesc desc) {
        SamplerDesc.MipRange mips = desc.sampler().mips();
        return mips != null && mips.max() > 0 ? Math.min(mips.max(), physicalMaxLevel(desc)) : 0;
    }

    /** GL's texture origin is lower-left; API upload rows are top-first. */
    static int glY(TextureDesc desc, Region region) {
        return levelHeight(desc, region.level()) - region.y() - region.height();
    }

    /** Copies tightly packed top-first rows into a direct buffer in GL's bottom-first order. */
    static ByteBuffer flipRows(ByteBuffer source, Region region, TextureDesc desc) {
        int expected = expectedBytes(desc, region);
        if (source.remaining() != expected) {
            throw new IllegalArgumentException("texture upload has " + source.remaining() + " bytes, expected "
                    + expected + " for level " + region.level() + " (" + region.width() + "x" + region.height()
                    + ") " + desc.format());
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

    private static void validateLevel(TextureDesc desc, int level) {
        if (level < 0) {
            throw new IllegalArgumentException("mip level must be non-negative: " + level);
        }
        int maxLevel = physicalMaxLevel(desc);
        if (level > maxLevel) {
            throw new IllegalArgumentException("mip level " + level + " is outside 0.." + maxLevel + " for a "
                    + desc.width() + "x" + desc.height() + " texture");
        }
    }

    record Region(int level, int x, int y, int width, int height, boolean whole) {}
}
