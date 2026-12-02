package net.minecraftforge.client.render.vulkan.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where an unbound sampler ends up, and why it cannot be left to the compiler.
 *
 * <p><b>The failure this pins.</b> {@code shaderc} auto-binds uniforms per module, numbering from 0 in the set it was
 * given. The uniform block this preprocessor synthesises takes set 0 binding 0, so a stage that declares only samplers
 * puts its first one on that same binding - and nothing inside either module can see the collision, because the block
 * was made in the other stage. The program is then refused at pipeline creation with "a block and a sampler both at
 * set 0 binding 0", which is a correct message about an entirely avoidable situation.</p>
 *
 * <p><b>Why set 1.</b> That is the convention the game's own post-processing shaders already write by hand, and the one
 * the render API documents for mods. Assigning it here means a plain {@code uniform sampler2D Albedo;} lands where a
 * mod that wrote the qualifier out would have put it.</p>
 */
class GlslPreprocessorSamplerTest {

    private static final String FRAGMENT_ONLY_SAMPLERS = """
            #version 450
            uniform sampler2D Hdr;
            uniform sampler2D Srgb;
            layout(location = 0) out vec4 fragColor;
            void main() { fragColor = texture(Hdr, vec2(0.5)) + texture(Srgb, vec2(0.5)); }
            """;

    @Test
    void aSamplerWithoutABindingIsPutInSetOne() {
        String rewritten = preprocess(FRAGMENT_ONLY_SAMPLERS);

        assertTrue(rewritten.contains("layout(set = 1, binding = 0) uniform sampler2D Hdr;"),
                rewritten);
        assertTrue(rewritten.contains("layout(set = 1, binding = 1) uniform sampler2D Srgb;"),
                rewritten);
    }

    @Test
    void aSamplersOwnBindingIsLeftAloneAndSteppedOver() {
        // The game's own post-processing shaders write their textures this way. Rewriting them would move every
        // binding a mod already knows, and the next free number is the one that must give way.
        String rewritten = preprocess("""
                #version 450
                layout(set = 1, binding = 0) uniform sampler2D Albedo;
                uniform sampler2D Extra;
                layout(location = 0) out vec4 fragColor;
                void main() { fragColor = texture(Albedo, vec2(0.5)) + texture(Extra, vec2(0.5)); }
                """);

        assertTrue(rewritten.contains("layout(set = 1, binding = 0) uniform sampler2D Albedo;"), rewritten);
        assertTrue(rewritten.contains("layout(set = 1, binding = 1) uniform sampler2D Extra;"), rewritten);
        assertFalse(rewritten.contains("binding = 1) uniform sampler2D Albedo"), rewritten);
    }

    @Test
    void aSourceOlderThan420IsLeftEntirelyAlone() {
        // A layout qualifier on a sampler is only legal from 4.20, and a source that said 150 keeps its version. Its
        // block has no explicit binding either, so the compiler's own numbering gives the two kinds distinct
        // bindings and there is nothing to collide with.
        String rewritten = preprocess("""
                #version 150
                uniform sampler2D Albedo;
                out vec4 fragColor;
                void main() { fragColor = texture(Albedo, vec2(0.5)); }
                """);

        assertTrue(rewritten.contains("uniform sampler2D Albedo;"), rewritten);
        assertFalse(rewritten.contains("set = 1"), rewritten);
    }

    @Test
    void aLooseUniformIsStillCollectedIntoTheBlock() {
        // The sampler pass runs after the block is synthesised, so this is as much a check that the order holds as of
        // the block itself: a pass that ran before it would have handed its samplers numbers the block then took.
        String rewritten = preprocess("""
                #version 450
                uniform vec4 Tint;
                uniform sampler2D Albedo;
                layout(location = 0) out vec4 fragColor;
                void main() { fragColor = Tint * texture(Albedo, vec2(0.5)); }
                """);

        assertTrue(rewritten.contains("uniform OutlandsUniforms {"), rewritten);
        assertTrue(rewritten.contains("layout(set = 1, binding = 0) uniform sampler2D Albedo;"), rewritten);
    }

    private static String preprocess(String source) {
        return GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT, false);
    }
}
