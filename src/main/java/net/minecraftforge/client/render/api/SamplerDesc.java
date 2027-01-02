package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

/**
 * How a texture is read: filter, wrap, mip range.
 *
 * <p><b>An object, not a property of the texture.</b> Sampler state and image content are separate things on two of
 * the three backends already, and the effects that need that separation need it badly: reading one texture with point
 * filtering for a UI and with linear filtering plus mips for the world is two samplers over one upload. Tying the
 * filter to the texture would force two uploads.</p>
 */
public record SamplerDesc(Filter min, Filter mag, Wrap wrapS, Wrap wrapT, @Nullable MipRange mips) {

    public enum Filter {
        NEAREST,
        LINEAR
    }

    public enum Wrap {
        REPEAT,
        CLAMP,
        MIRRORED_REPEAT
    }

    /**
     * The mip levels a sample may read.
     *
     * <p>Levels are inclusive and both are in the texture's own terms, not the sampler's: a mod that built three mip
     * levels says {@code new MipRange(0, 2)}. The range selects what may be sampled; it does not allocate or generate
     * those levels. A null range samples level zero. The upper bound is clamped to the last physical level;
     * a lower bound beyond that level is invalid.</p>
     */
    public record MipRange(int min, int max) {
        public MipRange {
            if (min < 0 || max < min) {
                throw new IllegalArgumentException("bad mip range: " + min + ".." + max);
            }
        }
    }

    public SamplerDesc {
        if (min == null || mag == null || wrapS == null || wrapT == null) {
            throw new IllegalArgumentException("a sampler needs both filters and both wrap modes");
        }
    }

    /** Point sampling, clamped, no mips: the nearest thing to "read the texel I asked for". */
    public static final SamplerDesc NEAREST = new SamplerDesc(Filter.NEAREST, Filter.NEAREST, Wrap.CLAMP, Wrap.CLAMP,
            null);

    /** Linear filtering with trilinear mips: what a world texture wants. */
    public static final SamplerDesc LINEAR_MIPPED = new SamplerDesc(Filter.LINEAR, Filter.LINEAR, Wrap.REPEAT,
            Wrap.REPEAT, new MipRange(0, Integer.MAX_VALUE));
}
