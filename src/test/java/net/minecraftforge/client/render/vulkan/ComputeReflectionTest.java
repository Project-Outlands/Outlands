package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.shader.GlShaders;
import net.minecraftforge.client.render.vulkan.shader.SpirvReflection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a compute program's reflection says about its storage buffers, derived without a device.
 *
 * <p><b>Why this is worth testing off the GPU.</b> A dispatch binds its buffers by name, and every way of getting that
 * wrong draws nothing at all: the block's name and its instance's name are two different identifiers in GLSL
 * ({@code buffer Foo { uint x[]; } bar;}), reflection reports the instance's, and a mod will write whichever it happened
 * to type first. A miss is not an exception - it is a buffer bound to zero bytes, or not bound, and a frame that
 * produces an empty screen. The whole chain from source to name is a pure function of a linked program.</p>
 */
class ComputeReflectionTest {

    @BeforeEach
    void resetTheFacade() {
        GlShaders.reset();
    }

    @Test
    void aStorageBlockKeepsItsBindingAndBothOfItsNames() {
        GlShaders.Program program = linkCompute("""
                #version 450
                layout(local_size_x = 1) in;
                layout(set = 0, binding = 0) buffer Params { uint values[]; } params;
                layout(set = 0, binding = 1) buffer Commands { uint words[]; } commands;
                void main() {
                    commands.words[0] = params.values[0];
                }
                """);

        List<SpirvReflection.Block> blocks = program.storageBlocks();

        // By name, not by index: the blocks come back in the order the module declares its variables, which is not the
        // order the GLSL source writes them in and is not something a caller should have to know.
        java.util.Map<String, SpirvReflection.Block> byName = new java.util.HashMap<>();
        for (SpirvReflection.Block block : blocks) {
            byName.put(block.blockName(), block);
        }

        assertEquals(2, blocks.size(), "both buffers, one entry each");
        SpirvReflection.Block params = byName.get("Params");
        SpirvReflection.Block commands = byName.get("Commands");
        assertNotNull(params, "the block's own name is reported: " + byName.keySet());
        assertNotNull(commands);
        assertEquals("params", params.name(), "and the instance name, which is what the shader's expressions use");
        assertEquals("commands", commands.name());
        assertEquals(0, params.set());
        assertEquals(0, params.binding());
        assertEquals(1, commands.binding());
        assertTrue(params.storage(), "a storage block says so, or it is bound as a uniform block");
    }

    @Test
    void aStorageBlockIsNotTheProgramsUniformBlock() {
        GlShaders.Program program = linkCompute("""
                #version 450
                layout(local_size_x = 1) in;
                layout(set = 0, binding = 0) buffer Params { uint values[]; } params;
                void main() { params.values[0] = 1u; }
                """);

        assertFalse(program.hasBlock(), "a compute program's data is not a uniform block, and filling one would"
                + " have handed the dispatch bytes nobody asked it to send");
        assertEquals(0, program.blockSize());
        assertTrue(program.samplerUniforms().isEmpty());
    }

    @Test
    void aGraphicsProgramWithAStorageBufferKeepsItsUniformBlockIntact() {
        // The case that made this a bug rather than a feature: a fragment stage with both a uniform block and a
        // storage buffer. Reflection used to hand the storage block back as *the* block, so the program's uniforms
        // were read out of the wrong layout - by offset, silently.
        int program = GlShaders.createProgram();
        GlShaders.attachShader(program, shader(GlShaders.VERTEX_SHADER, """
                #version 450
                layout(location = 0) in vec3 Position;
                void main() { gl_Position = vec4(Position, 1.0); }
                """));
        GlShaders.attachShader(program, shader(GlShaders.FRAGMENT_SHADER, """
                #version 450
                uniform vec4 Tint;
                layout(set = 0, binding = 3) buffer Data { uint counts[]; } data;
                layout(location = 0) out vec4 fragColor;
                void main() { fragColor = Tint + float(data.counts[0]); }
                """));
        GlShaders.linkProgram(program);
        GlShaders.Program linked = GlShaders.program(program);

        assertNotNull(linked, "the program links: " + GlShaders.programLog(program));
        assertTrue(linked.hasBlock(), "the loose uniform is still collected into a block");
        assertEquals(16, linked.blockSize(), "one vec4, and not the storage block's size");
        assertNotNull(linked.uniform("Tint"), "the uniform is reachable by name");
        assertEquals(1, linked.storageBlocks().size(), "and the storage buffer is kept apart");
        assertEquals("Data", linked.storageBlocks().get(0).blockName());
    }

    private static GlShaders.Program linkCompute(String source) {
        int program = GlShaders.createProgram();
        GlShaders.attachShader(program, shader(GlShaders.COMPUTE_SHADER, source));
        GlShaders.linkProgram(program);
        assertEquals(1, GlShaders.programStatus(program, GlShaders.LINK_STATUS),
                "the program links: " + GlShaders.programLog(program));
        GlShaders.Program linked = GlShaders.program(program);
        assertNotNull(linked);
        return linked;
    }

    private static int shader(int type, String source) {
        int id = GlShaders.createShader(type);
        GlShaders.shaderSource(id, source);
        GlShaders.compileShader(id);
        assertEquals(1, GlShaders.shaderStatus(id, GlShaders.COMPILE_STATUS),
                "the stage compiles: " + GlShaders.shaderLog(id));
        return id;
    }
}
