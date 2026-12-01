package net.minecraftforge.client.render.texture;

import org.jspecify.annotations.Nullable;

import java.nio.IntBuffer;

/**
 * Texture object state, in the form a renderer needs it.
 *
 * <p><b>Why the pixel contract is ARGB ints.</b> Vanilla reaches {@code glTexImage2D} through exactly one
 * combination: {@code GL_BGRA} with {@code GL_UNSIGNED_INT_8_8_8_8_REV}, over an {@code IntBuffer}. On a
 * little-endian machine that pair is how GL is told "each int is {@code 0xAARRGGBB}, laid out so the four bytes of
 * the int are B, G, R, A in memory". The visual result is ordinary RGBA; the enum pair is a statement about byte
 * order, not about colour channels. So the interface takes the ints and says what they are, and the backend is not
 * asked to reproduce GL's two-enum grammar for the same fact.</p>
 *
 * <p><b>There is no GL implementation of this interface.</b> The GL path is {@code GlStateManager}'s own bodies,
 * left in place and still reachable; {@link TextureBackends#forNonGl()} returns {@code null} for it.</p>
 *
 * <p><b>Texture ids are ours, not GL's.</b> {@link #create()} hands out ids from the backend's own namespace. A
 * caller treats them as opaque handles, which is what GL names were anyway.</p>
 */
public interface TextureBackend {

    /** Creates an empty texture and returns its handle. */
    int create();

    /** Releases a texture. Safe for an unknown id. */
    void delete(int id);

    /**
     * Makes this texture the one a draw samples from.
     *
     * @param unit the texture unit, zero-based
     */
    void bind(int unit, int id);

    /**
     * The texture the next draw samples.
     *
     * <p><b>"Most recently bound", not "bound on unit 0".</b> The question a recorded draw has to answer is which
     * image it samples, and in GL that is whatever was bound immediately before it - on whichever unit was active.
     * Tracking only unit 0 gave a stale answer after world rendering left the lightmap bound on unit 1: the mod
     * list's scroll bar drew the option background's dirt texture, and whole screens washed out to the wrong image.
     * Both were measured, and both are this method returning the wrong handle.</p>
     *
     * @return the texture handle, or {@code 0} when nothing has been bound
     */
    int boundTexture();

    /**
     * Reports that the active unit changed.
     *
     * <p><b>Why the backend needs telling.</b> Read {@link #boundTexture} for the reason, but the short version is
     * that "the last bind" and "the binding on the active unit" are different answers, and the game skips the bind
     * call entirely when its own cache already holds the value. A backend that only sees bind calls therefore drifts
     * out of sync with {@code GlStateManager}'s cache: measured as the mod list's scroll bar sampling the option
     * background's dirt texture, because the scroll bar's {@code bindTexture(icons)} was a cache hit and never
     * reached the backend.</p>
     *
     * @param unit the texture unit, zero-based
     */
    void activeUnit(int unit);

    /**
     * The active texture unit, zero-based.
     */
    int activeUnit();

    /**
     * Reports whether 2D texturing is enabled on the given unit.
     *
     * @param unit the texture unit, zero-based
     */
    boolean isTexture2DEnabled(int unit);

    /**
     * Reports whether 2D texturing is enabled on the active unit.
     */
    boolean isTexture2DEnabled();

    /**
     * Enables or disables 2D texturing on the given unit.
     *
     * @param unit the texture unit, zero-based
     * @param enabled whether texturing is enabled
     */
    void setTexture2DEnabled(int unit, boolean enabled);

    /**
     * Enables or disables 2D texturing on the active unit.
     *
     * @param enabled whether texturing is enabled
     */
    void setTexture2DEnabled(boolean enabled);

    /**
     * Uploads a mip level, replacing its contents.
     *
     * @param pixels ARGB ints, rows from top to bottom, or {@code null} to allocate without data
     */
    void upload(int id, int level, int width, int height, IntBuffer pixels);

    /** Uploads into part of a mip level. */
    void subUpload(int id, int level, int xOffset, int yOffset, int width, int height, IntBuffer pixels);

    /**
     * Copies a rectangle of the framebuffer into the bound texture.
     *
     * <p><b>Not an upload.</b> The source is what the frame is painting right now, so this cannot be executed when
     * it is called: the draws it reads may not have run yet. It is recorded at its place in the frame's sequence and
     * executed there, which is what makes the main menu's panorama blur work - copy, then draw the copy back scaled
     * three times.</p>
     *
     * @param level   destination mip level
     * @param xOffset left edge in the destination
     * @param yOffset top edge in the destination
     * @param x       left edge of the source rectangle, in pixels
     * @param y       bottom edge of the source rectangle, in GL's bottom-up framebuffer coordinates
     */
    void copyFromFramebuffer(int level, int xOffset, int yOffset, int x, int y, int width, int height);

    /**
     * Allocates a level that will hold a copy of the framebuffer's <em>depth</em> attachment.
     *
     * <p>Separate from an ordinary allocation because the destination is a different kind of image: its components are
     * one depth value rather than four colour channels, and a renderer has to create it with a depth format for the
     * copy to be legal and for sampling it to answer what the shader asked. Nothing is uploaded here - the bytes come
     * from the capture, which is {@link #copyDepthFromFramebuffer}.</p>
     */
    void allocateDepth(int id, int level, int width, int height);

    /**
     * Copies a rectangle of the framebuffer's depth attachment into the bound texture.
     *
     * <p>The same contract as {@link #copyFromFramebuffer}: recorded where it is asked for and executed there, because
     * it reads what the frame has drawn so far. Betweenlands builds its whole post-processing stack on this call -
     * {@code glCopyTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT, ...)} - and a renderer that copied colour into the
     * destination left the depth it samples holding the picture instead.</p>
     */
    void copyDepthFromFramebuffer(int level, int xOffset, int yOffset, int x, int y, int width, int height);

    /**
     * Whether a texture has ever been the destination of a framebuffer copy.
     *
     * <p>A renderer needs this before creating the device image: the framebuffer holds sRGB-encoded values, so an
     * image that receives them has to be created as an sRGB format for sampling to decode them back to what was
     * drawn. A texture that only ever holds uploaded file data must not be, which is why the answer has to come from
     * the texture rather than from a format chosen per renderer.</p>
     */
    boolean isFramebufferTarget(int id);

    /** Records an integer sampler parameter (filter, wrap, mipmap range). */
    void parameter(int id, int pname, int value);

    /** Records a floating-point sampler parameter (anisotropy). */
    void parameter(int id, int pname, float value);

    /**
     * The texture bound to a unit.
     *
     * <p>This is the question a draw asks: which texture was current when it was issued. GL answers it implicitly,
     * because the binding is live state the draw picks up; a recorded draw has to carry the answer, so it is
     * readable here.</p>
     *
     * @param unit the texture unit, zero-based
     * @return the texture handle, or {@code 0} when nothing is bound
     */
    int boundTexture(int unit);

    /**
     * Level 0 and the sampler state, for a renderer that samples the texture on the device.
     *
     * @return {@code null} when the texture holds no data yet, which is the normal state of a handle that was
     *         created but never written
     */
    @Nullable
    TextureImage image(int id);

    /**
     * Queries one property of a mip level.
     *
     * <p>Vanilla uses this for two different things and they must not be confused: reading the size of a bound
     * texture ({@code GL_TEXTURE_2D}, what the cloud renderer does to size its quads) and the proxy-texture trick
     * for discovering the maximum size ({@code GL_PROXY_TEXTURE_2D}, which allocates nothing and reports whether a
     * hypothetical upload would have succeeded). The target is passed through so an implementation can tell them
     * apart instead of guessing from the property name.</p>
     *
     * @param glTarget {@code 3553} for a real texture, {@code 32868} for the proxy target
     * @throws UnsupportedOperationException for a target this backend does not model
     */
    int levelParameter(int id, int level, int glTarget, int glPname);

    /**
     * One sub-rectangle of one mip level that was updated since last drained.
     *
     * <p>Level 0 is the common case and the only one the atlas needs while it loads, but an animated sprite
     * re-uploads a rectangle of <i>every</i> level on its timer - {@code TextureAtlasSprite.updateAnimation} hands
     * the whole chain to {@code TextureUtil.uploadTextureMipmap} - so the level is part of the update, not a
     * constant of the list.</p>
     */
    record SubUpdate(int level, int xOffset, int yOffset, int width, int height) {}

    /**
     * Drains and returns all sub-rectangle updates recorded for a texture since the last drain.
     *
     * @param id the texture handle
     * @return the list of sub-updates, or an empty list if none are pending
     */
    java.util.List<SubUpdate> drainSubUpdates(int id);

    /**
     * How many textures hold data that has not been turned into a device image yet.
     *
     * <p>Diagnostics, and the reason the deferred part of this path is visible rather than assumed: a texture that
     * is uploaded here and never sampled is indistinguishable from one that was dropped, unless the count is
     * observable.</p>
     */
    int pendingDeviceUploads();
}
