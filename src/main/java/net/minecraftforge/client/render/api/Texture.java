package net.minecraftforge.client.render.api;

import java.nio.ByteBuffer;

/**
 * Image memory: something that can be uploaded to, sampled from, and used as an attachment.
 *
 * <p>An owned 2D {@link TextureFormat#RGBA8_UNORM} image supports both upload methods at every physical mip
 * level under {@link CapabilityGroup#CORE}. Pass exactly the required remaining bytes, tightly packed in
 * {@link TextureDesc#format()} order, top row first. Uploads may be submitted from workers; the caller can
 * reuse the source on return. Render-thread uploads are ordered with attachment operations and sampling,
 * including within the same frame.</p>
 *
 * <p>Sampling sees preceding writes in execution order. Clearing or rendering to a sampled colour attachment
 * makes level zero readable without a CPU upload. Unwritten pixels have no defined value. A view acquired
 * through {@link RenderApi#importTexture} is read-only and cannot be used as an attachment.</p>
 */
public interface Texture extends AutoCloseable {

    /**
     * For an owned image, its creation description. A borrowed vanilla view reports current image metadata
     * on the render thread (also after a resource reload); a worker reads the last published description.
     */
    TextureDesc desc();

    /**
     * Replaces one mip level's contents.
     *
     * <p>Level {@code n} is {@code max(1, size >> n)} pixels on each axis, down to a single texel. Levels
     * outside that chain are invalid. Neither upload method generates other levels; initialize every level
     * the {@link SamplerDesc.MipRange} can read. See {@link MipChain} for CPU generation.</p>
     *
     * @param pixels tightly packed pixels in this texture's format
     * @param level  the mip level to replace
     */
    void upload(ByteBuffer pixels, int level);

    /**
     * Replaces one rectangle of a mip level.
     *
     * <p>The rectangle uses the same top-left origin and tightly packed, top-row-first pixel order as
     * {@link #upload(ByteBuffer, int)}, relative to the addressed level. It must fit entirely in that level,
     * which must already be initialized. An earlier full upload counts even if still queued.</p>
     *
     * @param pixels tightly packed pixels for the rectangle, in this texture's format
     * @param level  the mip level to update
     * @param x      the rectangle's left edge, in texels
     * @param y      the rectangle's top edge, in texels
     * @param width  the rectangle's width, in texels
     * @param height the rectangle's height, in texels
     */
    void uploadRegion(ByteBuffer pixels, int level, int x, int y, int width, int height);

    /** Closes this handle, never a borrowed image or another caller's view. */
    @Override
    void close();
}
