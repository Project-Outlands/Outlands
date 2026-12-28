package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.Stage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlShaderSourcesTest {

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

        String lowered = GlShaderSources.normalize(Stage.VERTEX, source);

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

        String lowered = GlShaderSources.normalize(Stage.VERTEX, source);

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

        String lowered = GlShaderSources.normalize(Stage.FRAGMENT, source);

        assertTrue(lowered.contains("varying vec2 uv;"));
        assertTrue(lowered.contains("#define fragColor gl_FragColor"));
        assertTrue(lowered.contains("texture2D(image, uv)"));
    }

    @Test
    void refusesMultipleFragmentOutputsWhenMrtIsAbsent() {
        String source = """
                #version 150
                out vec4 first;
                out vec4 second;
                void main() { first = second = vec4(1.0); }
                """;

        assertThrows(UnsupportedOperationException.class,
                () -> GlShaderSources.normalize(Stage.FRAGMENT, source));
    }

    @Test
    void refusesUniformBlocksInsteadOfCompilingDifferentSemantics() {
        String source = """
                #version 150
                layout(std140) uniform Globals { mat4 transform; };
                void main() { gl_Position = transform * vec4(0.0); }
                """;

        assertThrows(UnsupportedOperationException.class,
                () -> GlShaderSources.normalize(Stage.VERTEX, source));
    }
}
