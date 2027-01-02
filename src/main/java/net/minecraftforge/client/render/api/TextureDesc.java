package net.minecraftforge.client.render.api;

/**
 * What a texture is, before there is one: size, shape, format, whether a shader may sample it, and how it is read by
 * default.
 *
 * <p><b>Whether it is sampled is part of the description.</b> A backend chooses usage flags and layouts from it, and
 * a texture that is only ever a colour attachment is a different object on two of the three backends: undefined
 * contents, no sampling layout transitions. The mod knows which it needs, so the mod says, and the backend does not
 * have to guess from how the texture is later used.</p>
 */
public record TextureDesc(int width, int height, int layers, int depth, Dimensions dims, TextureFormat format,
                          boolean sampled, SamplerDesc sampler) {

    public TextureDesc {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("a texture needs a positive size: " + width + "x" + height);
        }
        if (dims == null || format == null) {
            throw new IllegalArgumentException("a texture needs dimensions and a format");
        }
        if (sampler == null) {
            throw new IllegalArgumentException("a texture needs a default sampler: a draw that binds it without naming"
                    + " one reads it with this, and 'some default the backend picked' is not an answer a picture can"
                    + " be reasoned about with");
        }
        if (layers < 1 || depth < 1) {
            throw new IllegalArgumentException("layers and depth are at least 1: " + layers + ", " + depth);
        }
        if (dims == Dimensions.CUBE && layers != 6) {
            throw new IllegalArgumentException("a cube texture has six faces, not " + layers);
        }
        if (dims == Dimensions.D2 && (layers > 1 || depth > 1)) {
            throw new IllegalArgumentException("a 2D texture is one image: use ARRAY_2D for " + layers
                    + " layers or D3 for depth " + depth);
        }
        if (dims == Dimensions.ARRAY_2D && depth > 1) {
            throw new IllegalArgumentException("an array of 2D images has no depth: " + depth);
        }
    }

    /** One 2D image. By default only the base level is sampled, with nearest filtering. */
    public static TextureDesc of(int width, int height, TextureFormat format) {
        return new TextureDesc(width, height, 1, 1, Dimensions.D2, format, true, SamplerDesc.NEAREST);
    }

    /** The same, read with the given sampler when a bind names none. */
    public TextureDesc withSampler(SamplerDesc readWith) {
        return new TextureDesc(width, height, layers, depth, dims, format, sampled, readWith);
    }
}
