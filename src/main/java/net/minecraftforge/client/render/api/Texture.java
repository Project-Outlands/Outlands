package net.minecraftforge.client.render.api;

import java.nio.ByteBuffer;

/**
 * Image memory: something that can be uploaded to, sampled from, and used as an attachment.
 *
 * <p><b>Independent of {@link Target}.</b> A target is a grouping of attachments for one pass; a texture is the
 * memory. The same texture can be an attachment in one pass and a sampled input in the next, and a cube texture can
 * be a target whose faces are written by six passes. Fusing the two would make each of those a special case.</p>
 *
 * <p><b>Uploads are described in the texture's own format.</b> The buffer is tightly packed pixels in
 * {@link TextureDesc#format()}, top row first, and the backend converts layouts and aligns rows itself - a caller that
 * had to know about row padding would be a caller implementing a backend.</p>
 *
 * <p><b>Borrowed textures are read-only.</b> A texture returned by
 * {@link RenderApi#importTexture(net.minecraft.util.ResourceLocation)} is a view of an image owned by Minecraft's
 * texture manager. Its upload methods are refused and closing the view does not delete the underlying image.</p>
 */
public interface Texture extends AutoCloseable {

    /** What this texture was created from. */
    TextureDesc desc();

    /**
     * Replaces one mip level's contents.
     *
     * <p>Allowed from any thread; the upload lands before the frame that next draws with it. Level {@code n} is
     * {@code max(1, size >> n)} pixels on each axis. Levels outside that physical chain are rejected. Uploading a
     * level does not generate the others: a sampler that reads mips must have those levels uploaded by the caller.</p>
     *
     * @param pixels tightly packed pixels in this texture's format
     * @param level  the mip level to replace
     */
    void upload(ByteBuffer pixels, int level);

    /**
     * Replaces one rectangle of a mip level.
     *
     * <p>The rectangle uses the same top-left origin and tightly packed, top-row-first pixel order as
     * {@link #upload(ByteBuffer, int)}, relative to the addressed mip level. That level must already have been
     * uploaded; a region of an uninitialised level would otherwise leave every other texel undefined. The upload may
     * happen on any thread and lands before the next frame that samples the texture.</p>
     *
     * @param pixels tightly packed pixels for the rectangle, in this texture's format
     * @param level  the mip level to update
     * @param x      the rectangle's left edge, in texels
     * @param y      the rectangle's top edge, in texels
     * @param width  the rectangle's width, in texels
     * @param height the rectangle's height, in texels
     */
    default void uploadRegion(ByteBuffer pixels, int level, int x, int y, int width, int height) {
        throw new UnsupportedOperationException("this texture backend does not implement region uploads");
    }

    /** Releases the image. Deferred to a frame boundary, never immediate. */
    @Override
    void close();
}
