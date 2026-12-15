package net.minecraftforge.client.render.vulkan.shader;

import net.minecraftforge.client.render.shader.GlShaders;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fixed-function built-ins, exercised with small shaders written for these tests.
 *
 * <p>The sources below are independent language-feature probes, not copies of third-party shaders. They cover the
 * legacy built-ins the preprocessor has to synthesize and are compiled through {@link GlShaders}, the same facade
 * the ARB entry points reach.</p>
 */
class GlslPreprocessorFfpTest {

    /** A legacy vertex stage that reads both matrix built-ins. */
    private static final String STANDARD_VERT = """
            #version 120

            varying vec3 viewPosition;

            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
                viewPosition = (gl_ModelViewMatrix * gl_Vertex).xyz;
            }
            """;

    /** A legacy fragment stage that reads the fixed-function varyings. */
    private static final String ALPHA_FRAG = """
            #version 130

            uniform float opacity;
            uniform sampler2D texture;
            uniform sampler2D lightmap;

            void main() {
                vec2 uv = gl_TexCoord[0].xy;
                vec4 base = texture2D(texture, uv);
                vec4 light = texture2D(lightmap, gl_TexCoord[1].xy);
                gl_FragColor = base * gl_Color * light;
                gl_FragColor.a *= opacity;
            }
            """;

    @Test
    void theVertexShaderDeclaresTheBuiltinsItReads() {
        String rewritten = GlslPreprocessor.forVulkan(STANDARD_VERT, GlslCompiler.Stage.VERTEX);

        assertTrue(rewritten.contains("#define gl_Vertex outlandsVertex"), rewritten);
        assertTrue(rewritten.contains("#define gl_ModelViewProjectionMatrix outlandsMvp"), rewritten);
        assertTrue(rewritten.contains("layout(push_constant) uniform OutlandsFfpMatrices"), rewritten);
        assertTrue(rewritten.contains("void outlandsMain("), "the shader's main is wrapped, not replaced");
        assertTrue(rewritten.contains("outlandsFfpColor = outlandsVertexColor;"),
                "the wrapper fills the varyings before the shader runs");
        assertTrue(rewritten.contains("#define gl_ModelViewMatrix outlandsMvp"),
                "the model-view matrix has no room in the push constant block and is approximated");
    }

    @Test
    void theFragmentShaderGetsTheVaryingsItsVertexStageWrites() {
        String rewritten = GlslPreprocessor.forVulkan(ALPHA_FRAG, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("#define gl_TexCoord outlandsTexCoord"), rewritten);
        assertTrue(rewritten.contains("#define gl_Color outlandsFfpColor"), rewritten);
        assertTrue(rewritten.contains("in vec4 outlandsTexCoord[2];"), rewritten);
        // The redirect is a macro, so the source keeps the name and the compiler expands it - which is what makes
        // gl_TexCoord[1].xy work without the rewrite having to parse swizzles.
        assertTrue(rewritten.contains("gl_TexCoord[0].xy"), rewritten);
        // A sampler named "texture" was legal in GLSL 1.20 but shadows the sampling function in 1.50. Renaming the
        // variable is the only fix - working around it in the call would still leave the shadowing declaration.
        assertTrue(rewritten.contains("uniform sampler2D outlands_texture;"), rewritten);
        assertTrue(rewritten.contains("texture(outlands_texture, uv)"),
                "the call still reaches the built-in: " + rewritten);
    }

    @Test
    void theFixedFunctionProgramCompilesAndLinks() {
        int program = GlShaders.createProgram();
        int vertex = shader(GlShaders.VERTEX_SHADER, STANDARD_VERT);
        int fragment = shader(GlShaders.FRAGMENT_SHADER, ALPHA_FRAG);
        GlShaders.attachShader(program, vertex);
        GlShaders.attachShader(program, fragment);
        GlShaders.linkProgram(program);

        assertEquals(1, GlShaders.programStatus(program, GlShaders.LINK_STATUS),
                "the two stages must agree on the varyings: " + GlShaders.programLog(program));
        assertTrue(GlShaders.program(program).vertexInputLocations().length > 0,
                "and the vertex stage declares the canonical attributes");
    }

    /** A legacy vertex stage that uses the fixed-function shorthand and attributes. */
    private static final String TEXCOORD_VERT = """
            #version 120

            varying vec2 uv;
            varying vec4 tint;

            void main() {
                gl_Position = ftransform();
                uv = gl_MultiTexCoord0.xy;
                tint = gl_Color;
            }
            """;

    @Test
    void ftransformAndTheTexCoordBuiltinAreTranslated() {
        String rewritten = GlslPreprocessor.forVulkan(TEXCOORD_VERT, GlslCompiler.Stage.VERTEX);

        assertTrue(rewritten.contains("#define ftransform() (outlandsMvp * outlandsVertex)"), rewritten);
        // The multi-texture coordinates resolve to the varyings, not to the attributes: the lightmap attribute is a
        // 16-bit unorm carrying a 0..240 coordinate, and GL hands a shader the raw number. Sampling the normalised
        // one instead put every such lookup in the lightmap's darkest texel.
        assertTrue(rewritten.contains("#define gl_MultiTexCoord0 outlandsTexCoord[0]"), rewritten);
        assertTrue(rewritten.contains("#define gl_MultiTexCoord1 outlandsTexCoord[1]"), rewritten);
        assertTrue(rewritten.contains("outlandsTexCoord[1] = vec4(outlandsLightmap * 65535.0, 0.0, 1.0);"),
                "the raw lightmap coordinate, not the normalised attribute: " + rewritten);
        assertTrue(rewritten.contains("#define gl_Color outlandsVertexColor"), rewritten);
        shader(GlShaders.VERTEX_SHADER, TEXCOORD_VERT);
    }

    @Test
    void aOneHundredFiftyShaderGetsItsBlockWithoutABinding() {
        // An explicit binding is only legal from 4.20, and a source that declared 1.50 keeps its version.
        String source = """
                #version 150
                uniform sampler2D Sampler0;
                uniform vec4 ColorModulator;
                in vec2 texCoord0;
                in vec4 vertexColor;
                out vec4 fragColor;
                void main() {
                    fragColor = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
                }
                """;

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.startsWith("#version 150"), rewritten);
        assertTrue(rewritten.contains("uniform OutlandsUniforms {"), rewritten);
        assertFalse(rewritten.contains("layout(binding"), "no explicit binding below 4.20: " + rewritten);
        shader(GlShaders.FRAGMENT_SHADER, source);
    }

    @Test
    void everyOneTwentySamplingFunctionBecomesTexture() {
        // GLSL 1.50 has one overloaded texture() and no dimension in the name, so an unmapped texture1D parses as a
        // constructor call.
        String source = """
                #version 120
                uniform sampler1D kernel;
                uniform sampler2D image;
                uniform vec2 displaySize;
                void main() {
                    float weight = texture1D(kernel, 0.5).r;
                    gl_FragColor = texture2D(image, gl_FragCoord.xy / displaySize) * weight;
                }
                """;

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("texture(kernel, 0.5)"), rewritten);
        assertTrue(rewritten.contains("texture(image, gl_FragCoord.xy / outlandsUniforms.displaySize)"), rewritten);
        shader(GlShaders.FRAGMENT_SHADER, source);
    }

    @Test
    void normalScaleIsTheIdentityBecauseTheStreamHasNoNormals() {
        String source = """
                #version 120
                varying float scale;
                void main() {
                    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
                    scale = gl_NormalScale;
                }
                """;

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.VERTEX);

        assertTrue(rewritten.contains("#define gl_NormalScale 1.0"), rewritten);
        assertTrue(rewritten.contains("layout(location = 0) in vec4 outlandsVertex;"), rewritten);
        shader(GlShaders.VERTEX_SHADER, source);
    }

    @Test
    void aGlsl120RoundHelperDoesNotCollideWithTheModernBuiltin() {
        String source = """
                #version 120
                float round(float n) {
                    return n - mod(n, 1.0);
                }
                void main() {
                    float rounded = round(gl_FragCoord.x);
                    gl_FragColor = vec4(rounded);
                }
                """;

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("#define round outlands_round"), rewritten);
        shader(GlShaders.FRAGMENT_SHADER, source);
    }

    @Test
    void aModernRoundCallKeepsItsBuiltinMeaning() {
        String source = """
                #version 150
                out vec4 fragColor;
                void main() {
                    fragColor = vec4(round(gl_FragCoord.x));
                }
                """;

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT);

        assertFalse(rewritten.contains("#define round"), rewritten);
        shader(GlShaders.FRAGMENT_SHADER, source);
    }

    private static int shader(int type, String source) {
        int shader = GlShaders.createShader(type);
        GlShaders.shaderSource(shader, source);
        GlShaders.compileShader(shader);
        assertEquals(1, GlShaders.shaderStatus(shader, GlShaders.COMPILE_STATUS),
                "stage " + type + " compiles: " + GlShaders.shaderLog(shader));
        return shader;
    }
}
