package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlShaderSourcesTest {

    private static final String BACKEND = "vanilla-gl";

    @Test
    void lowersModernVertexSpellingsToGlsl120() {
        String source = """
                #version 150
                in vec3 position;
                out vec2 uv;
                void main() {
                    gl_Position = vec4(position, 1.0);
                    uv = vec2(0.0);
                }
                """;

        String lowered = GlShaderSources.normalize(Stage.VERTEX, source, BACKEND);

        assertTrue(lowered.startsWith("#version 120\n"));
        assertTrue(lowered.contains("attribute vec3 position;"));
        assertTrue(lowered.contains("varying vec2 uv;"));
        assertTrue(lowered.contains("void outlandsApiMain()"));
        assertTrue(lowered.contains("uniform int uOutlandsApiFlipY;"));
        assertTrue(lowered.contains("gl_Position.z = 2.0 * gl_Position.z - gl_Position.w;"));
        assertTrue(lowered.contains("if (uOutlandsApiFlipY != 0) gl_Position.y = -gl_Position.y;"));
        assertFalse(lowered.contains("#version 150"));
    }

    @Test
    void ignoresMainInCommentsWhenWrappingTheEntryPoint() {
        String source = """
                #version 150
                // main() here is not an entry point.
                void main() { gl_Position = vec4(0.0, 0.0, 0.0, 1.0); }
                """;

        String lowered = GlShaderSources.normalize(Stage.VERTEX, source, BACKEND);

        assertTrue(lowered.contains("// main() here is not an entry point."));
        assertTrue(lowered.contains("void outlandsApiMain()"));
    }

    @Test
    void lowersModernFragmentOutputAndTextureCalls() {
        String source = """
                #version 330
                in vec2 uv;
                layout(location = 0) out vec4 fragColor;
                uniform sampler2D image;
                void main() {
                    fragColor = texture(image, uv);
                }
                """;

        String lowered = GlShaderSources.normalize(Stage.FRAGMENT, source, BACKEND);

        assertTrue(lowered.contains("varying vec2 uv;"));
        assertTrue(lowered.contains("#define fragColor gl_FragColor"));
        assertTrue(lowered.contains("texture2D(image, uv)"));
    }

    @Test
    void refusesMultipleFragmentOutputsAndNamesTheCapabilityAndTheBackend() {
        String source = """
                #version 150
                out vec4 first;
                out vec4 second;
                void main() { first = second = vec4(1.0); }
                """;

        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class,
                () -> GlShaderSources.normalize(Stage.FRAGMENT, source, BACKEND));

        assertEquals(CapabilityGroup.MULTI_TARGET, refusal.capability());
        assertEquals(BACKEND, refusal.backendId());
    }

    @Test
    void refusesUniformBlocksAndNamesTheCapabilityAndTheBackend() {
        String source = """
                #version 150
                layout(std140) uniform Globals { mat4 transform; };
                void main() { gl_Position = transform * vec4(0.0); }
                """;

        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class,
                () -> GlShaderSources.normalize(Stage.VERTEX, source, BACKEND));

        assertEquals(CapabilityGroup.STORAGE_BUFFERS, refusal.capability());
        assertEquals(BACKEND, refusal.backendId());
    }

    @Test
    void refusesInoutAndNamesTheBackend() {
        String source = """
                #version 150
                void shade(inout vec4 color) { color *= 2.0; }
                void main() { vec4 c = vec4(1.0); shade(c); gl_Position = c; }
                """;

        UnsupportedOperationException refusal = assertThrows(UnsupportedOperationException.class,
                () -> GlShaderSources.normalize(Stage.VERTEX, source, BACKEND));

        assertTrue(refusal.getMessage().contains(BACKEND), refusal.getMessage());
        assertTrue(refusal.getMessage().contains("inout"), refusal.getMessage());
    }

    @Test
    void refusesFixedPipelineInputByName() {
        for (String builtin : new String[] {"gl_ModelViewProjectionMatrix", "gl_ModelViewMatrix", "gl_ProjectionMatrix",
                "gl_NormalMatrix", "gl_Vertex", "gl_Normal", "gl_Color", "gl_MultiTexCoord0", "gl_TexCoord1",
                "gl_FogCoord", "ftransform"}) {
            String source = "#version 120\nvoid main() { gl_Position = " + builtin + "; }\n";

            UnsupportedOperationException refusal = assertThrows(UnsupportedOperationException.class,
                    () -> GlShaderSources.normalize(Stage.VERTEX, source, BACKEND), builtin + " must be refused");

            assertTrue(refusal.getMessage().contains(builtin), refusal.getMessage());
            assertTrue(refusal.getMessage().contains(BACKEND), refusal.getMessage());
        }
    }

    @Test
    void fixedPipelineNamesInCommentsAndStringsAreNotARefusal() {
        String source = """
                #version 120
                // gl_ModelViewProjectionMatrix is what a fixed-pipeline shader would read.
                void main() {
                    gl_Position = vec4(0.0, 0.0, 0.0, 1.0); /* gl_Vertex */
                }
                """;

        String lowered = GlShaderSources.normalize(Stage.VERTEX, source, BACKEND);

        assertTrue(lowered.contains("void outlandsApiMain()"));
    }

    @Test
    void refusesTheIdentifiersTheWrapperReserves() {
        String uniform = "#version 120\nuniform int uOutlandsApiFlipY;\nvoid main() { gl_Position = vec4(0.0); }\n";
        String entryPoint = "#version 120\nvoid outlandsApiMain() {}\nvoid main() { gl_Position = vec4(0.0); }\n";

        assertThrows(IllegalArgumentException.class, () -> GlShaderSources.normalize(Stage.VERTEX, uniform, BACKEND));
        assertThrows(IllegalArgumentException.class, () -> GlShaderSources.normalize(Stage.VERTEX, entryPoint, BACKEND));
    }

    @Test
    void aMacroOnlyCountsWhereTheDeclarationCanSeeIt() {
        String declared = "uniform sampler2D icon;\n";
        String define = "#define icon changed\n";
        String undef = "#undef icon\n";
        String dead = "#if 0\n" + define + "#endif\n";
        String alive = "#if 1\n" + define + "#endif\n";
        Map<String, String> icon = Map.of("icon", "sampler2D");

        assertEquals(icon, GlShaderSources.declaredUniforms(declared));
        assertEquals(icon, GlShaderSources.declaredUniforms(declared + define), "a define after the declaration");
        assertEquals(icon, GlShaderSources.declaredUniforms(dead + declared), "an inactive define before it");
        assertEquals(icon, GlShaderSources.declaredUniforms(declared + dead), "an inactive define after it");
        assertEquals(Map.of(), GlShaderSources.declaredUniforms(define + declared + undef),
                "a define before the declaration, undefined only after it");
        assertEquals(icon, GlShaderSources.declaredUniforms(define + undef + declared), "undefined again before it");
        assertEquals(icon, GlShaderSources.declaredUniforms("#ifdef OTHER\n" + define + "#endif\n" + declared),
                "a define in a branch that is not taken");
        assertEquals(Map.of(), GlShaderSources.declaredUniforms(define + declared), "a define before the declaration");
        assertEquals(Map.of(), GlShaderSources.declaredUniforms(alive + declared), "a define in a taken branch");
        assertEquals(Map.of(), GlShaderSources.declaredUniforms("#define OTHER 1\n#ifdef OTHER\n" + define
                + "#endif\n" + declared), "a define in a branch that is taken");
        assertEquals(Map.of(), GlShaderSources.declaredUniforms("#if 0\n" + define + "#else\n" + define
                + "#endif\n" + declared), "a define in the else branch");
        assertEquals(Map.of(), GlShaderSources.declaredUniforms("#if SOMETHING\n" + define + "#endif\n" + declared),
                "a define in a branch whose condition is not known");
    }

    @Test
    void uniformDeclarationsKeepTheirTypesIndependentlyOfShaderUse() {
        String vertex = """
                #version 120
                // uniform vec4 commented;
                uniform mat4 uViewProj;
                uniform vec4 uTint[4];
                attribute vec3 position;
                void main() { gl_Position = uViewProj * vec4(position, 1.0) * uTint[0]; }
                """;
        String fragment = """
                #version 120
                uniform sampler2D image, /* uniform int fake; */ unusedImage;
                uniform highp float uUnlit;
                uniform vec2 origin = vec2(1.0, 2.0), stepSize;
                #if 0
                uniform sampler2D ghost;
                #endif
                #define HIDDEN uniform sampler2D alsoNotDeclared;
                #define DROP(x)
                DROP(uniform sampler2D macroGhost;)
                uniform sampler2D keptAfterMacro;
                void main() { gl_FragColor = texture2D(image, vec2(0.0)) * uUnlit; }
                """;

        assertEquals(Map.of("uViewProj", "mat4", "uTint", "vec4[]", "image", "sampler2D",
                        "unusedImage", "sampler2D", "uUnlit", "float", "origin", "vec2", "stepSize", "vec2",
                        "keptAfterMacro", "sampler2D"),
                GlShaderSources.declaredUniforms(vertex, fragment));
    }
}
