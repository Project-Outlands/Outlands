package net.minecraftforge.client.render.shader;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraftforge.client.render.vulkan.shader.GlslCompiler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Array uniforms, written the way GL's packed buffers mean them and the way std140 lays them out.
 *
 * <p>Both halves matter and both were wrong: only the first element of a caller's buffer was written, and even a first
 * element would land in the wrong place for an array whose elements std140 spreads out. A mod that uploads eight
 * lights got one lit and seven dark, which is the kind of failure that reads as "the effect is subtle" rather than as
 * a bug.</p>
 */
class UniformArrayTest {

    @AfterAll
    static void releaseCompiler() {
        GlslCompiler.release();
    }

    @BeforeEach
    void reset() {
        GlShaders.reset();
    }

    @Test
    void everyElementOfAVectorArrayIsWrittenAcrossStd140sSlots() {
        int program = program("""
                #version 120
                uniform vec3 Lights[4];
                void main() { gl_FragColor = vec4(Lights[0] + Lights[3], 1.0); }
                """);

        GlShaders.Uniform lights = GlShaders.program(program).uniform("Lights");
        assertNotNull(lights, "the array is addressable by name");
        assertEquals(64, lights.size(), "four vec3s occupy four 16-byte slots, padding included");
        assertEquals(64, GlShaders.program(program).blockBytes().length,
                "and the program's block has to be that large, or the last elements have nowhere to go");
        assertEquals(16, lights.arrayStride(), "and they sit in four 16-byte slots, which is what std140 does to them");

        int location = GlShaders.uniformLocation(program, "Lights");
        // GL's buffer is packed: twelve floats for four vectors, no padding.
        FloatBuffer packed = FloatBuffer.allocate(12);
        for (int i = 0; i < 12; i++) {
            packed.put(i, i + 1);
        }
        GlShaders.uniform3(location, packed);

        ByteBuffer block = ByteBuffer.wrap(GlShaders.program(program).blockBytes()).order(ByteOrder.nativeOrder());
        for (int element = 0; element < 4; element++) {
            for (int component = 0; component < 3; component++) {
                assertEquals(element * 3 + component + 1,
                        block.getFloat(lights.offset() + element * 16 + component * 4),
                        0.0001f,
                        "element " + element + " component " + component + " landed in the wrong place");
            }
        }
    }

    @Test
    void aSingleVectorIsStillWrittenPacked() {
        int program = program("""
                #version 120
                uniform vec3 Colour;
                void main() { gl_FragColor = vec4(Colour, 1.0); }
                """);

        GlShaders.Uniform colour = GlShaders.program(program).uniform("Colour");
        assertNotNull(colour);
        assertEquals(12, colour.size(), "a lone vec3 is twelve bytes, so there is nothing to spread out");

        GlShaders.uniform3(GlShaders.uniformLocation(program, "Colour"),
                FloatBuffer.wrap(new float[] {0.25f, 0.5f, 0.75f}));

        ByteBuffer block = ByteBuffer.wrap(GlShaders.program(program).blockBytes()).order(ByteOrder.nativeOrder());
        assertEquals(0.25f, block.getFloat(colour.offset()), 0.0001f);
        assertEquals(0.5f, block.getFloat(colour.offset() + 4), 0.0001f);
        assertEquals(0.75f, block.getFloat(colour.offset() + 8), 0.0001f);
    }

    /** A fragment-only program whose block holds one array, linked the way the game links one. */
    private static int program(String fragmentSource) {
        int fragment = GlShaders.createShader(GlShaders.FRAGMENT_SHADER);
        GlShaders.shaderSource(fragment, fragmentSource);
        GlShaders.compileShader(fragment);
        int program = GlShaders.createProgram();
        GlShaders.attachShader(program, fragment);
        GlShaders.linkProgram(program);
        assertEquals(1, GlShaders.programStatus(program, GlShaders.LINK_STATUS),
                "link must succeed: " + GlShaders.programLog(program));
        return program;
    }
}
