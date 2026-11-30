package net.minecraftforge.client.render.vulkan.shader;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A GL-era shader compiled against the terrain's compact vertex layout.
 *
 * <p><b>Why this is the risky half.</b> Drawing a world layer with a mod's program needs the shader to read vertices the
 * terrain path already has - 16 packed bytes, not the 28-byte float vertex a GL shader was written for - without
 * touching the shader's source. The bridge is the wrapper the preprocessor already emits: it fills the fixed-function
 * defaults and calls the shader's own {@code main}, so only the defaults' <i>source</i> changes. What can go wrong is
 * the GLSL itself, and that is what this compiles.</p>
 *
 * <p>{@code GlslCompiler} is shaderc, the same compiler the backend uses at runtime, so a source that compiles here
 * compiles there.</p>
 */
class TerrainShaderPrologueTest {

    /**
     * OpenBlocks' sky block shaders, verbatim ({@code assets/openblocks/shaders/skyblock/minecraft/}).
     *
     * <p>The real thing rather than a stand-in: it is the first shader in the pack that is applied to world geometry,
     * and what it reads is exactly the fixed-function set that has to be reconstructed from the compact layout -
     * {@code gl_Vertex} and {@code gl_ModelViewProjectionMatrix}, with the fragment stage living off
     * {@code gl_FragCoord} and one sampler.</p>
     */
    private static final String VERTEX = """
            #version 120

            varying vec3 position;

            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
                position = gl_Position.xyz;
            }
            """;

    private static final String FRAGMENT = """
            #version 120

            uniform sampler2D skyboxTexture;
            uniform vec2 screenSize;

            void main() {
                vec2 uv = gl_FragCoord.xy / screenSize;
                vec4 color = texture2D(skyboxTexture, uv);
                gl_FragColor = vec4(color.xyz, 1.0);
            }
            """;

    /** A shader that assigns the fixed-function outputs itself, which GL lets a vertex stage do. */
    private static final String WRITTEN_BY_THE_SHADER = """
            #version 120
            void main() {
                gl_TexCoord[0] = gl_MultiTexCoord0;
                gl_TexCoord[1] = vec4(0.0);
                gl_FrontColor = gl_Color;
                gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
            }
            """;

    private static byte[] compile(String source, GlslCompiler.Stage stage, boolean terrain) {
        String rewritten = GlslPreprocessor.forVulkan(source, stage, terrain);
        return GlslCompiler.compile(rewritten, stage, "terrain-prologue-" + stage, true);
    }

    @Test
    void aGlEraVertexShaderCompilesAgainstTheCompactLayout() {
        byte[] spirv = compile(VERTEX, GlslCompiler.Stage.VERTEX, true);
        assertNotNull(spirv);
        assertTrue(spirv.length > 0, "shaderc produced a module");

        // The three compact attributes, at the locations the pipeline will bind them to.
        List<SpirvReflection.StageVariable> inputs = SpirvReflection.stageInterface(spirv).stream()
                .filter(variable -> !variable.output())
                .toList();
        assertTrue(inputs.stream().anyMatch(v -> v.location() == 0), "position+lightmap at 0: " + inputs);
        assertTrue(inputs.stream().anyMatch(v -> v.location() == 1), "uv at 1: " + inputs);
        assertTrue(inputs.stream().anyMatch(v -> v.location() == 2), "colour at 2: " + inputs);
        assertFalse(inputs.stream().anyMatch(v -> v.location() == 3),
                "the stream path's fourth attribute (a separate lightmap) does not exist here: " + inputs);
    }

    @Test
    void theFragmentStageCompilesTheSameWay() {
        // The fragment stage of a terrain program is ordinary: it reads the wrappers' varyings and its own samplers.
        byte[] spirv = compile(FRAGMENT, GlslCompiler.Stage.FRAGMENT, true);
        assertTrue(spirv.length > 0);
    }

    @Test
    void theStreamPathStillDeclaresItsOwnFourAttributes() {
        // The other half of the flag: a shader drawn from the generic stream keeps the float vertex and its own
        // lightmap attribute, so nothing about the existing path moved.
        byte[] spirv = compile(VERTEX, GlslCompiler.Stage.VERTEX, false);
        List<SpirvReflection.StageVariable> inputs = SpirvReflection.stageInterface(spirv).stream()
                .filter(variable -> !variable.output())
                .toList();
        assertTrue(inputs.stream().anyMatch(v -> v.location() == 3), "lightmap at 3 on the stream path: " + inputs);
    }

    @Test
    void aShaderThatWritesTheFixedFunctionOutputsItselfAlsoCompiles() {
        // GL's rule: the shader's assignment wins over the default the pipeline would supply. The wrapper fills the
        // defaults first and calls the shader's main afterwards, so both see the same variables - and before the
        // aliases existed this failed to compile at all.
        byte[] spirv = compile(WRITTEN_BY_THE_SHADER, GlslCompiler.Stage.VERTEX, true);
        assertTrue(spirv.length > 0);
    }

    @Test
    void theFragmentStageKeepsItsSamplerUnderTheNameTheProgramUses() {
        byte[] spirv = compile(FRAGMENT, GlslCompiler.Stage.FRAGMENT, true);
        List<SpirvReflection.Sampler> samplers = SpirvReflection.reflect(spirv).samplers();
        assertTrue(samplers.stream().anyMatch(s -> s.name().equals("skyboxTexture")),
                "the program looks its uniforms up by name, so the name has to survive: " + samplers);
    }

    @Test
    void theChunkOffsetIsPartOfTheSamePushConstantBlock() {
        String rewritten = GlslPreprocessor.forVulkan(VERTEX, GlslCompiler.Stage.VERTEX, true);
        assertTrue(rewritten.contains("vec4 outlandsChunkOffset"), "the offset has to reach the shader");
        assertTrue(rewritten.contains("/ 512.0"), "int16 positions are decoded by the documented scale");
        assertTrue(rewritten.contains("outlandsVertexLight.w & 0xFF"), "lightmap comes out of the packed int16");
    }
}
