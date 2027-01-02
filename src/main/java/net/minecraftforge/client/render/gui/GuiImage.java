package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.MipChain;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;

/** A texture usable by {@link GuiCanvas}, together with its pixel dimensions. */
public final class GuiImage implements AutoCloseable {
    private final Texture texture;
    private final boolean owned;
    private final boolean premultiplied;
    private boolean closed;

    private GuiImage(Texture texture, boolean owned, boolean premultiplied) {
        this.texture = texture;
        this.owned = owned;
        this.premultiplied = premultiplied;
    }

    static GuiImage borrowed(Texture texture) {
        return new GuiImage(texture, false, false);
    }

    /**
     * Wraps a texture the caller already owns, so a mod's own atlas can be drawn by the canvas and pushed into a
     * {@link GuiQuadBlock}. Closing the image leaves the texture alone.
     */
    public static GuiImage of(Texture texture) {
        return of(texture, false);
    }

    /**
     * The same, for a texture whose colour is already multiplied by its alpha - an image that was drawn into a
     * transparent target and composited over nothing, for one. A canvas blends such an image as premultiplied
     * unless the caller chooses otherwise, and scales its colour and its alpha together when it fades.
     */
    public static GuiImage of(Texture texture, boolean premultiplied) {
        if (texture == null) throw new NullPointerException("texture");
        return new GuiImage(texture, false, premultiplied);
    }

    static GuiImage owned(Texture texture) {
        return new GuiImage(texture, true, false);
    }

    /**
     * A decoded picture as a texture this image owns: closing the image closes the texture.
     *
     * <p>The one call behind "I have a picture, draw it". Decoding is the mod's - it has the resource, and the image
     * may not have come from one - and the upload, the format and the ownership are not.</p>
     *
     * <p><b>Read with point sampling.</b> A GUI picture is drawn at its own size, so a linear filter would only blur
     * it; see {@link #fromImage(BufferedImage, SamplerDesc)} for an image that is scaled down.</p>
     */
    public static GuiImage fromImage(BufferedImage image) {
        return fromImage(image, SamplerDesc.NEAREST);
    }

    /**
     * The same, read with the given sampler.
     *
     * <p>The pixels are uploaded as {@link TextureFormat#RGBA8_UNORM}, the format the rest of this layer uses: the
     * canvas's program writes what it samples, so a picture comes out with the values it was authored with. A mod
     * that wants its texture decoded to linear values owns that choice and can wrap the texture itself.</p>
     *
     * <p>Alpha is taken as the image's own - straight, not premultiplied - because {@code getRGB} returns it that
     * way whatever the image's raster is.</p>
     *
     * <p><b>A sampler that reads mip levels gets them.</b> This is the one call that has nothing but the picture to
     * answer with, so the levels that sampler can reach are generated here, on the CPU, and uploaded above the
     * base. A sampler without mips, and a one-pixel picture, get the base alone. The low-level
     * {@link Texture#upload} never generates anything.</p>
     *
     * @throws net.minecraftforge.client.render.api.UnsupportedCapability when no backend is installed, or this one
     *         cannot create the texture
     */
    public static GuiImage fromImage(BufferedImage image, SamplerDesc sampler) {
        if (image == null) throw new NullPointerException("image");
        if (sampler == null) throw new NullPointerException("sampler");
        int width = image.getWidth();
        int height = image.getHeight();
        Texture texture = RenderApi.get().texture(
                TextureDesc.of(width, height, TextureFormat.RGBA8_UNORM).withSampler(sampler));
        try {
            byte[] pixels = pixels(image, width, height);
            texture.upload(ByteBuffer.wrap(pixels), 0);
            // The upper bound is clamped before anything is added to it: a mip range may leave it unbounded.
            SamplerDesc.MipRange mips = sampler.mips();
            if (mips != null && mips.max() > 0) {
                int levels = Math.min(mips.max(), MipChain.maxLevels(width, height) - 1) + 1;
                if (levels > 1) MipChain.of(pixels, width, height, levels).uploadTo(texture);
            }
        } catch (RuntimeException failure) {
            // A texture that was created and never filled is still a texture the backend is holding.
            texture.close();
            throw failure;
        }
        return owned(texture);
    }

    /** Tightly packed RGBA8, top row first - one {@code getRGB} for the whole image rather than one per pixel. */
    private static byte[] pixels(BufferedImage image, int width, int height) {
        int[] argb = image.getRGB(0, 0, width, height, null, 0, width);
        byte[] pixels = new byte[Math.multiplyExact(argb.length, 4)];
        for (int index = 0; index < argb.length; index++) {
            int value = argb[index];
            pixels[index * 4] = (byte) (value >>> 16);
            pixels[index * 4 + 1] = (byte) (value >>> 8);
            pixels[index * 4 + 2] = (byte) value;
            pixels[index * 4 + 3] = (byte) (value >>> 24);
        }
        return pixels;
    }

    static GuiImage shared(Texture texture) {
        return new GuiImage(texture, false, false);
    }

    public Texture texture() {
        return texture;
    }

    /** Whether the colour is already multiplied by the alpha; see {@link #of(Texture, boolean)}. */
    public boolean premultiplied() {
        return premultiplied;
    }

    /**
     * The current width in pixels. Read from the texture on every call, because a borrowed vanilla texture can be
     * re-stitched or reloaded without changing its native name. Query on the render thread for live metadata.
     */
    public int width() {
        return texture.desc().width();
    }

    /** The current height in pixels; see {@link #width()}. */
    public int height() {
        return texture.desc().height();
    }

    /** Closes the handle only for caller-owned images. A layer, or the caller of {@link #of}, owns its own handle. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (owned) texture.close();
    }

    /** Nine-patch insets in image pixels. */
    public record Insets(int top, int left, int bottom, int right) {
        public Insets {
            if (top < 0 || left < 0 || bottom < 0 || right < 0) {
                throw new IllegalArgumentException("Nine-patch insets must be non-negative");
            }
        }
    }
}
