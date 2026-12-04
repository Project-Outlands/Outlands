package net.minecraftforge.client.render.vulkan.shader;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import net.minecraftforge.client.render.shader.GlShaders;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The render API's two shader stages share one uniform block, so they have to declare the same one.
 *
 * <p><b>What went wrong, and how it was found.</b> A probe drew the same quad two ways - three {@code vec3}
 * uniforms and one {@code mat4} - and each landed where a matrix whose <em>first column</em> had been replaced by the
 * draw's own fragment tint would put it: four shapes, four tints, four places, and the arithmetic matched all four
 * to a thousandth. The fragment stage's first block member was sitting on the vertex stage's, which is where the
 * matrix is.</p>
 *
 * <p>Two stages, one descriptor, one buffer: the members' offsets are decided per module, so each stage's first
 * member is at offset 0 whatever it is. The stages have to declare the same members in the same order, and the
 * program is what knows what the other stage declares.</p>
 */
class ApiUniformBlockTest {

    private static final String VERTEX = """
            #version 450
            layout(location = 0) in vec3 Position;
            uniform mat4 uViewProj;
            void main() {
                gl_Position = uViewProj * vec4(Position, 1.0);
            }
            """;

    private static final String FRAGMENT = """
            #version 450
            layout(location = 0) out vec4 fragColor;
            uniform vec4 uTint;
            void main() {
                fragColor = uTint;
            }
            """;

    @AfterAll
    static void releaseCompiler() {
        GlslCompiler.release();
    }

    @Test
    void theTwoStagesDeclareTheSameBlock() {
        List<String> shared = GlslPreprocessor.sharedUniforms(VERTEX, FRAGMENT);

        SpirvReflection.Block vertex = reflect(GlslPreprocessor.forApi(VERTEX, GlslCompiler.Stage.VERTEX, shared));
        SpirvReflection.Block fragment = reflect(GlslPreprocessor.forApi(FRAGMENT, GlslCompiler.Stage.FRAGMENT, shared));

        assertEquals(vertex.size(), fragment.size(), "one descriptor means one layout");
        assertEquals(vertex.offsetOf("uViewProj"), fragment.offsetOf("uViewProj"),
                "the matrix is at the same place in both stages");
        assertEquals(vertex.offsetOf("uTint"), fragment.offsetOf("uTint"),
                "and so is the tint");
        assertNotNull(fragment.members().stream().filter(member -> member.name().equals("uViewProj")).findFirst().orElse(null),
                "the fragment stage declares the vertex stage's member too, unused");
    }

    @Test
    void aStageThatUsesNoneOfThemHasNoBlockAtAll() {
        String plain = """
                #version 450
                layout(location = 0) out vec4 fragColor;
                void main() {
                    fragColor = vec4(1.0);
                }
                """;
        List<String> shared = GlslPreprocessor.sharedUniforms(VERTEX, plain);

        byte[] spirv = GlslCompiler.compile(GlslPreprocessor.forApi(plain, GlslCompiler.Stage.FRAGMENT, shared),
                GlslCompiler.Stage.FRAGMENT, "test", true);
        SpirvReflection.Module module = SpirvReflection.reflect(spirv);

        assertNull(module.block("outlandsUniforms"),
                "a stage that reads none of the program's uniforms has no block, so there is nothing to collide");
        SpirvReflection.Block vertex = reflect(GlslPreprocessor.forApi(VERTEX, GlslCompiler.Stage.VERTEX, shared));
        assertEquals(0, vertex.offsetOf("uViewProj"), "and the matrix is where the program says it is");
    }

    @Test
    void settingTheSourceKeepsTheProgramsUniforms() {
        // The shader's source is set after the shader is made, and setting it replaces what the registry holds: if
        // that replacement drops the program's uniform list, the block goes back to this stage's own members and the
        // collision comes back. It did, once.
        List<String> shared = GlslPreprocessor.sharedUniforms(VERTEX, FRAGMENT);
        int shader = GlShaders.createApiShader(GlShaders.VERTEX_SHADER, shared);
        GlShaders.shaderSource(shader, VERTEX);
        GlShaders.compileShader(shader);

        byte[] module = GlShaders.shaderModule(shader);
        assertNotNull(module, "the shader compiled");
        SpirvReflection.Block block = SpirvReflection.reflect(module).block("outlandsUniforms");
        assertNotNull(block, "the block is there");
        assertTrue(block.offsetOf("uTint") >= 0,
                "the fragment stage's member is in this stage's block too, got " + block.members());
    }

    private static SpirvReflection.Block reflect(String source) {
        byte[] spirv = GlslCompiler.compile(source, GlslCompiler.Stage.VERTEX, "test", true);
        SpirvReflection.Module module = SpirvReflection.reflect(spirv);
        SpirvReflection.Block block = module.block("outlandsUniforms");
        assertNotNull(block, "the rewritten plain uniforms live in this block, got " + module.blocks());
        return block;
    }
}
