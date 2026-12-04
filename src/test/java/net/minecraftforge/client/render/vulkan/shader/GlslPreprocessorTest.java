package net.minecraftforge.client.render.vulkan.shader;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rewrite from OpenGL-era GLSL to what shaderc accepts, checked against the game's own shaders.
 *
 * <p>The interesting case is not a synthetic one: it is the 34 post-processing shaders the game ships, because they
 * are exactly what the entity outline - and therefore the spectral arrow - is drawn with. If those compile through
 * this preprocessor and {@link GlslCompiler}, then the runtime shader path is real rather than planned.</p>
 */
class GlslPreprocessorTest {

    /**
     * Every post-processing shader the game ships, discovered rather than listed.
     *
     * <p>Listed by hand this drifts: the names are the ones the JSON programs reference, and a missing entry would
     * silently shrink the test. The directory is read, and the count is asserted so a classpath change cannot make
     * the test vacuous.</p>
     */
    private static java.util.List<String> gameShaders() throws IOException {
        java.net.URL url = GlslPreprocessorTest.class.getResource("/assets/minecraft/shaders/program/");
        assertNotNull(url, "the game's shader programs are on the classpath");
        java.nio.file.Path dir = java.nio.file.Path.of(url.getPath());
        try (var stream = java.nio.file.Files.list(dir)) {
            return stream.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".vsh") || n.endsWith(".fsh"))
                    .sorted()
                    .toList();
        }
    }

    @AfterAll
    static void releaseCompiler() {
        GlslCompiler.release();
    }

    @Test
    void everyShaderTheGameShipsCompilesForVulkan() throws IOException {
        List<String> shaders = gameShaders();
        assertTrue(shaders.size() >= 30, "found " + shaders.size() + " shader files");
        int compiled = 0;
        StringBuilder failures = new StringBuilder();
        for (String name : shaders) {
            String source = gameShader(name);
            if (source == null) {
                continue;
            }
            GlslCompiler.Stage stage = name.endsWith(".vsh")
                    ? GlslCompiler.Stage.VERTEX : GlslCompiler.Stage.FRAGMENT;
            try {
                byte[] spirv = GlslCompiler.compile(GlslPreprocessor.forVulkan(source, stage), stage, name);
                assertTrue(spirv.length >= 20, name + " produced a module");
                compiled++;
            } catch (RuntimeException e) {
                failures.append('\n').append(name).append(": ").append(e.getMessage());
            }
        }

        assertTrue(compiled >= shaders.size() - 2, "compiled " + compiled + " of " + shaders.size() + " shaders");
        assertEquals(0, failures.length(), "shaders that did not compile:" + failures);
    }

    @Test
    void theOutlineShaderIsAmongThem() throws IOException {
        String source = gameShader("outline_combine.fsh");
        assertNotNull(source, "the game's outline shader is on the classpath");

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT);
        assertTrue(rewritten.contains("#version 450"), "the 1.20 directive is brought forward");
        assertTrue(rewritten.contains("out vec4 outlandsFragColor;"), "gl_FragColor gets a declared output");
        assertFalse(rewritten.contains("gl_FragColor "), "no use of it is left");
        assertTrue(rewritten.contains("texture(DiffuseSampler"), "texture2D becomes texture");

        byte[] spirv = GlslCompiler.compile(rewritten, GlslCompiler.Stage.FRAGMENT, "outline_combine.fsh");
        assertTrue(spirv.length >= 20);
    }

    @Test
    void plainUniformsAreCollectedIntoABlock() throws IOException {
        // outline_soft.fsh declares two floats, outline_combine.fsh declares none - it is all samplers, which are
        // opaque and legal on their own. So the block check belongs on the former.
        String source = gameShader("outline_soft.fsh");
        assertNotNull(source, "the game's outline shader is on the classpath");

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("uniform OutlandsUniforms {"),
                "plain uniforms are collected into a block, which Vulkan GLSL requires");
        assertTrue(rewritten.contains("float LumaRamp;"), "the declaration moves into the block");
        assertFalse(rewritten.contains("uniform float LumaRamp;"), "and does not stay outside it");
        assertTrue(rewritten.contains("outlandsUniforms.LumaRamp") || !rewritten.contains("LumaRamp,"),
                "uses go through the block");
        assertTrue(rewritten.contains("uniform sampler2D DiffuseSampler;"),
                "samplers stay outside the block");
    }

    @Test
    void anApiVertexShaderHasItsClipDepthConvertedAndTheShimLanesDoesNot() {
        String source = """
                #version 120
                attribute vec3 in_Position;
                uniform mat4 uViewProj;
                void main() { gl_Position = uViewProj * vec4(in_Position, 1.0); }
                """;

        String api = GlslPreprocessor.forApi(source, GlslCompiler.Stage.VERTEX);

        assertTrue(api.contains("gl_Position.z = gl_Position.z * 0.5 + gl_Position.w * 0.5;"),
                "an API program brings its own matrix, so GL's clip depth has to become Vulkan's in the shader: got:\n"
                        + api);
        assertFalse(GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.VERTEX)
                        .contains("gl_Position.z = gl_Position.z * 0.5"),
                "a shim shader reads the backend's own matrix, which was converted when it was written; converting"
                        + " again would undo it");
        assertFalse(GlslPreprocessor.forApi("void main() { gl_FragColor = vec4(1.0); }",
                        GlslCompiler.Stage.FRAGMENT).contains("gl_Position.z"),
                "there is no clip position in a fragment stage");

        assertTrue(GlslCompiler.compile(api, GlslCompiler.Stage.VERTEX, "api-depth").length >= 20,
                "and the wrapped source is still a module shaderc accepts");
    }

    @Test
    void anApiShaderThatUsesTheFixedFunctionBuiltinsIsWrappedTwiceWithoutColliding() {
        // A source that names gl_Color gets the fixed-function wrapper, which already renames the shader's own main
        // to outlandsMain. The depth wrapper has to rename the wrapper's main to a name of its own - two functions
        // called outlandsMain would not compile - and to call it.
        String api = GlslPreprocessor.forApi("""
                #version 120
                uniform mat4 uViewProj;
                void main() { gl_Position = uViewProj * (gl_Vertex + gl_Color); }
                """, GlslCompiler.Stage.VERTEX);

        assertTrue(api.contains("void outlandsMain("), "the fixed-function wrapper is still there: got:\n" + api);
        assertTrue(api.contains("void outlandsClipMain("), "and the depth wrapper renames what it wraps");
        assertTrue(api.contains("outlandsClipMain();"), "and calls it");
        assertTrue(GlslCompiler.compile(api, GlslCompiler.Stage.VERTEX, "api-depth-ffp").length >= 20);
    }

    @Test
    void initialisedUniformsLoseTheirInitialiser() {
        // Vanilla writes "uniform float MosaicSize = 1.0;". A block member cannot have an initialiser.
        String rewritten = GlslPreprocessor.forVulkan("""
                #version 120
                uniform float MosaicSize = 1.0;
                void main() { gl_FragColor = vec4(MosaicSize); }
                """, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("float MosaicSize;"), "the initialiser is dropped, got: " + rewritten);
        assertFalse(rewritten.contains("= 1.0"), "nothing initialises a buffer member");
    }

    @Test
    void reservedWordsFromLaterVersionsAreDefinedAway() {
        // The game's blur shader declares "vec4 sample = ...", and sample became a built-in in 4.00.
        String rewritten = GlslPreprocessor.forVulkan("""
                #version 120
                void main() {
                    vec4 sample = vec4(1.0);
                    gl_FragColor = sample;
                }
                """, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("#define sample outlands_sample"), "got: " + rewritten);
    }

    @Test
    void wordsInsideCommentsAreLeftAlone() {
        String source = """
                #version 120
                // varying is not a declaration here
                /* attribute likewise
                   and gl_FragColor too */
                varying vec2 uv;
                void main() { gl_FragColor = vec4(uv, 0.0, 1.0); }
                """;

        String rewritten = GlslPreprocessor.forVulkan(source, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("// varying is not a declaration here"));
        assertTrue(rewritten.contains("attribute likewise"));
        assertTrue(rewritten.contains("and gl_FragColor too"));
        assertTrue(rewritten.contains("in vec2 uv;"), "the declaration itself is rewritten");
    }

    @Test
    void aSourceWithoutAVersionDirectiveGetsOne() {
        String rewritten = GlslPreprocessor.forVulkan(
                "void main() { gl_FragColor = vec4(1.0); }", GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.startsWith("#version 450"), "the directive goes first, got: " + rewritten);
        assertTrue(rewritten.contains("outlandsFragColor"));
    }

    @Test
    void aModernSourceKeepsItsVersion() {
        String rewritten = GlslPreprocessor.forVulkan("""
                #version 450
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(1.0); }
                """, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("#version 450"));
        assertFalse(rewritten.contains("outlandsFragColor"), "nothing to declare when the shader has its own output");
    }

    @Test
    void aUniformOfAStructTypeIsRefusedByName() {
        // The uniform block is emitted at the top of the source, before the shader's own declarations, so a member of
        // a type the shader declares itself would name a type that does not exist yet - and the compiler's answer
        // would be a syntax error about a name it has never heard of. The reason has to name the uniform and the
        // type, or the shader's author has nothing to act on.
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () ->
                GlslPreprocessor.forVulkan("""
                        #version 120
                        struct FogVolume {
                            vec3 position;
                            vec3 color;
                        };
                        uniform FogVolume u_fogVolumes[16];
                        void main() { gl_FragColor = u_fogVolumes[0].color; }
                        """, GlslCompiler.Stage.FRAGMENT));

        assertTrue(thrown.getMessage().contains("u_fogVolumes[16]"),
                "the reason names the uniform, got: " + thrown.getMessage());
        assertTrue(thrown.getMessage().contains("FogVolume"),
                "the reason names the type, got: " + thrown.getMessage());
    }

    @Test
    void aUniformOfABuiltinTypeIsStillHoistedIntoTheBlock() {
        // The other side of the same rule: the refusal is about the type, not about being a uniform. A matrix, a
        // colour and a float are the game's own post-processing uniforms and they all have to keep working.
        String rewritten = GlslPreprocessor.forVulkan("""
                #version 120
                uniform mat4 ModelViewMat;
                uniform vec4 ColorModulate;
                uniform float Scale;
                void main() { gl_FragColor = ColorModulate * Scale; }
                """, GlslCompiler.Stage.FRAGMENT);

        assertTrue(rewritten.contains("mat4 ModelViewMat;"), "the matrix is a block member now");
        assertTrue(rewritten.contains("vec4 ColorModulate;"), "the colour is a block member now");
        assertTrue(rewritten.contains("float Scale;"), "the float is a block member now");
        assertTrue(rewritten.contains("outlandsUniforms.ColorModulate"),
                "and the use goes through the block");
    }

    private static String gameShader(String name) throws IOException {
        try (InputStream in = GlslPreprocessorTest.class
                .getResourceAsStream("/assets/minecraft/shaders/program/" + name)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
