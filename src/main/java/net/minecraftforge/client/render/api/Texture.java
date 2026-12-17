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
 */
public interface Texture extends AutoCloseable {

    /** What this texture was created from. */
    TextureDesc desc();

    /**
     * Replaces one mip level's contents.
     *
     * <p>Allowed from any thread; the upload lands before the frame that next draws with it. Level {@code n} is
     * {@code max(1, size >> n)} pixels on each axis when the backend supports that mip level. The current Vulkan
     * backend accepts level {@code 0} only and refuses other levels by name.</p>
     *
     * @param pixels tightly packed pixels in this texture's format
     * @param level  the mip level to replace
     */
    void upload(ByteBuffer pixels, int level);

    /** Releases the image. Deferred to a frame boundary, never immediate. */
    @Override
    void close();
}
