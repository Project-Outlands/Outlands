package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.api.SamplerDesc;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The API's sampler description, in the numbers the texture cache keys its samplers by.
 *
 * <p><b>Why these numbers and not the enum.</b> The cache was built for GL's parameters, and every sampler this renderer
 * already owns is keyed by them: the game's textures, the terrain atlas, the render targets. A second key type for the
 * API would be a second cache, and the two would eventually decide that the same description means two different
 * samplers - which is a duplicate {@code vkCreateSampler} on a good day and a mismatched filter on a bad one.</p>
 */
class ApiSamplerKeyTest {

    // GL's own values, spelled out: a test that shares a mistyped constant with the code under test cannot catch it.
    private static final int GL_NEAREST = 9728;
    private static final int GL_LINEAR = 9729;
    private static final int GL_REPEAT = 10497;
    private static final int GL_CLAMP = 33071;
    private static final int GL_MIRRORED_REPEAT = 33648;

    @Test
    void nearestAndClampedIsWhatAnUnmippedTextureWants() {
        VulkanTextures.SamplerKey key = VulkanTextures.samplerKeyFor(SamplerDesc.NEAREST);

        assertEquals(GL_NEAREST, key.minFilter());
        assertEquals(GL_NEAREST, key.magFilter());
        assertEquals(GL_CLAMP, key.wrapS());
        assertEquals(GL_CLAMP, key.wrapT());
        assertEquals(0, key.maxLevel(), "no mip range means level 0, which is the only level a one-level image has");
    }

    @Test
    void theFactsAreCarriedSeparately() {
        SamplerDesc desc = new SamplerDesc(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.NEAREST,
                SamplerDesc.Wrap.MIRRORED_REPEAT, SamplerDesc.Wrap.REPEAT, new SamplerDesc.MipRange(0, 3));

        VulkanTextures.SamplerKey key = VulkanTextures.samplerKeyFor(desc);

        assertEquals(GL_LINEAR, key.minFilter(), "min and mag are different questions and are asked separately");
        assertEquals(GL_NEAREST, key.magFilter());
        assertEquals(GL_MIRRORED_REPEAT, key.wrapS());
        assertEquals(GL_REPEAT, key.wrapT());
        assertEquals(3, key.maxLevel());
    }

    @Test
    void twoDescriptionsThatDifferOnlyInOneFieldAreDifferentSamplers() {
        SamplerDesc a = new SamplerDesc(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.LINEAR, SamplerDesc.Wrap.REPEAT,
                SamplerDesc.Wrap.CLAMP, null);
        SamplerDesc b = new SamplerDesc(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.LINEAR, SamplerDesc.Wrap.REPEAT,
                SamplerDesc.Wrap.CLAMP, new SamplerDesc.MipRange(0, 4));

        assertEquals(VulkanTextures.samplerKeyFor(a), VulkanTextures.samplerKeyFor(a), "same description, same key");
        org.junit.jupiter.api.Assertions.assertNotEquals(VulkanTextures.samplerKeyFor(a),
                VulkanTextures.samplerKeyFor(b), "a mip range the other does not have is a different sampler");
    }
}
