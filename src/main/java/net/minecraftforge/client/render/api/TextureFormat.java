package net.minecraftforge.client.render.api;

/**
 * The pixel formats an API texture or target may have.
 *
 * <p><b>Why a list and not a format enum from either backend.</b> A GL internal format or a {@code VkFormat} in the
 * contract would make every mod's format choice a per-backend decision. This is the short list that the observed
 * effects actually use, and a backend maps it once.</p>
 *
 * <p><b>Why {@link #DEPTH32} is in the same list.</b> A depth attachment is not a different kind of object, only a
 * different format, and keeping it in the same enum means a {@link TargetDesc} can name its depth texture the way it
 * names its colour ones.</p>
 */
public enum TextureFormat {
    /**
     * Four 8-bit channels, holding linear values.
     *
     * <p>For data: a mask, a height, a value written by a shader. Pixels that came from a PNG are not this - they are
     * sRGB-encoded, and sampling them as linear is the washed-out look that comes from decoding twice.</p>
     */
    RGBA8_UNORM,
    /**
     * Four 8-bit channels, holding sRGB-encoded values. What an image file's pixels are.
     *
     * <p>Sampling decodes to linear values. When this format is a colour attachment, the backend encodes shader
     * output on write; an intermediate that must preserve numeric values uses {@link #RGBA8_UNORM} instead.</p>
     */
    RGBA8_SRGB,
    /** Four 16-bit floats, for anything that accumulates light past 1.0. */
    RGBA16_SFLOAT,
    /** One 8-bit channel: masks, coverage, single-channel noise. */
    R8_UNORM,
    /** 32-bit depth, samplable where {@link CapabilityGroup#DEPTH_AS_TEXTURE} is present. */
    DEPTH32
}
