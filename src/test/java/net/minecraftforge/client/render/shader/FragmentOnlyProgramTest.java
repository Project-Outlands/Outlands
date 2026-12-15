package net.minecraftforge.client.render.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A program with only a fragment stage, a legacy pattern that relies on fixed-function vertex processing.
 *
 * <p>GL allows it - the fixed-function pipeline supplied the vertex processing - and the shader is written to read
 * {@code gl_TexCoord}/{@code gl_Color}, which is exactly what the fixed-function vertex stage writes. Without a
 * stand-in, the backend died with "program N is missing a stage: no vertex stage" and took the frame with it.</p>
 */
class FragmentOnlyProgramTest {

    private static final String ALPHA_FRAG = """
            #version 130
            uniform float opacity;
            uniform sampler2D colorTexture;
            uniform sampler2D lightTexture;
            void main() {
                vec4 color = texture2D(colorTexture, gl_TexCoord[0].xy);
                vec4 light = texture2D(lightTexture, gl_TexCoord[1].xy);
                gl_FragColor = color * gl_Color * light;
                gl_FragColor.a *= opacity;
            }
            """;

    @Test
    void aFragmentOnlyProgramLinksAgainstTheFixedFunctionVertexStage() {
        GlShaders.reset();
        int program = GlShaders.createProgram();
        int fragment = GlShaders.createShader(GlShaders.FRAGMENT_SHADER);
        GlShaders.shaderSource(fragment, ALPHA_FRAG);
        GlShaders.compileShader(fragment);
        assertEquals(1, GlShaders.shaderStatus(fragment, GlShaders.COMPILE_STATUS),
                GlShaders.shaderLog(fragment));
        GlShaders.attachShader(program, fragment);
        GlShaders.linkProgram(program);

        assertEquals(1, GlShaders.programStatus(program, GlShaders.LINK_STATUS),
                "linked: " + GlShaders.programLog(program));
        assertNotNull(GlShaders.program(program).stageModule(GlShaders.VERTEX_SHADER),
                "and the program has a vertex stage to build a pipeline from");
        assertTrue(GlShaders.program(program).vertexInputLocations().length > 0,
                "the stand-in declares the canonical attributes, so the pipeline can feed it");
    }

    @Test
    void aFragmentOnlyProgramWithCustomVaryingsDoesNotLink() {
        GlShaders.reset();
        int program = GlShaders.createProgram();
        int fragment = GlShaders.createShader(GlShaders.FRAGMENT_SHADER);
        GlShaders.shaderSource(fragment, """
                #version 120
                varying vec2 texCoord0;
                void main() {
                    gl_FragColor = vec4(texCoord0, 0.0, 1.0);
                }
                """);
        GlShaders.compileShader(fragment);
        assertEquals(1, GlShaders.shaderStatus(fragment, GlShaders.COMPILE_STATUS),
                GlShaders.shaderLog(fragment));
        GlShaders.attachShader(program, fragment);
        GlShaders.linkProgram(program);

        assertEquals(0, GlShaders.programStatus(program, GlShaders.LINK_STATUS),
                "the stand-in does not write the shader's custom varying");
        assertTrue(GlShaders.programLog(program).contains("texCoord0"), GlShaders.programLog(program));
        assertNull(GlShaders.program(program), "an unlinked program must not reach a pipeline");
    }
}
