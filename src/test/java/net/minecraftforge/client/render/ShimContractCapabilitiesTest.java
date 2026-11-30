package net.minecraftforge.client.render;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.ContextCapabilities;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shim's contract as the two tables that have to agree about it.
 *
 * <p><b>Why this exists.</b> The contract was declared once, as flags on a {@link ContextCapabilities} that
 * {@link GlAnswers} hands to callers inside this project. Mods do not ask this project: they ask
 * {@code GLContext.getCapabilities()}, which builds its table from the native context or from the names installed
 * through {@code GLCapabilitiesOverride}, and nothing installed any. Everything a mod branched on was false, and
 * OpenBlocks' framebuffer blitter - which picks its implementation from those flags - chose the one whose
 * {@code getReadConst} throws. The game died on entering a world.</p>
 *
 * <p>The pair is asserted here because the failure mode is silent in exactly one direction: a flag this project sets
 * but never advertises is a mod quietly taking its degraded path.</p>
 */
class ShimContractCapabilitiesTest {

    private static ContextCapabilities fromNames() {
        return new ContextCapabilities(GlAnswers.declaredCapabilityNames());
    }

    @Test
    void theDeclaredFlagsAndTheAdvertisedNamesAreTheSameTable() {
        ContextCapabilities flags = GlAnswers.declareShimContract();
        ContextCapabilities names = fromNames();

        assertEquals(flags.OpenGL13, names.OpenGL13);
        assertEquals(flags.OpenGL14, names.OpenGL14);
        assertEquals(flags.OpenGL15, names.OpenGL15);
        assertEquals(flags.OpenGL20, names.OpenGL20);
        assertEquals(flags.OpenGL21, names.OpenGL21);
        assertEquals(flags.GL_ARB_shader_objects, names.GL_ARB_shader_objects);
        assertEquals(flags.GL_ARB_vertex_shader, names.GL_ARB_vertex_shader);
        assertEquals(flags.GL_ARB_fragment_shader, names.GL_ARB_fragment_shader);
        assertEquals(flags.GL_ARB_framebuffer_object, names.GL_ARB_framebuffer_object);
        assertEquals(flags.GL_EXT_blend_func_separate, names.GL_EXT_blend_func_separate);
        assertEquals(flags.GL_NV_fog_distance, names.GL_NV_fog_distance);
        assertEquals(flags.GL_ARB_multitexture, names.GL_ARB_multitexture);
        assertEquals(flags.GL_ARB_texture_env_combine, names.GL_ARB_texture_env_combine);
        assertEquals(flags.GL_ARB_vertex_buffer_object, names.GL_ARB_vertex_buffer_object);
        assertEquals(flags.GL_EXT_framebuffer_blit, names.GL_EXT_framebuffer_blit);
    }

    @Test
    void vanillaWouldEnableFramebuffersAndShaders() {
        ContextCapabilities caps = fromNames();

        // OpenGlHelper.framebufferSupported = OpenGL14 && (ARB_framebuffer_object || EXT_framebuffer_object || OpenGL30)
        assertTrue(caps.OpenGL14);
        assertTrue(caps.GL_ARB_framebuffer_object);
        // shadersAvailable = OpenGL21 || (ARB vertex && fragment && shader objects)
        assertTrue(caps.OpenGL21);
    }

    @Test
    void theExtensionsModsBranchOnAreAdvertised() {
        Set<String> names = GlAnswers.declaredCapabilityNames();

        // OpenBlocks' FramebufferBlitter: GL30Impl, else ExtImpl, else the implementation that throws.
        assertTrue(names.contains("GL_EXT_framebuffer_blit"),
                "without this OpenBlocks' blitter takes its unsupported branch and throws during the world render");
        // Immersive Engineering branches on this for its flashed effect's fog.
        assertTrue(names.contains("GL_NV_fog_distance"));
    }

    @Test
    void nothingAboveTheContractIsAdvertised() {
        // GL 3.x stays unanswered: VAOs and instancing are not implemented, and OpenBlocks' ArraysHelper picks its
        // implementation from exactly these flags. Advertising them would send it to calls the facade reports gaps for.
        ContextCapabilities caps = fromNames();
        assertFalse(caps.OpenGL30);
        assertFalse(caps.OpenGL31);
        assertFalse(caps.OpenGL32);
        assertFalse(caps.GL_ARB_vertex_array_object);
        assertFalse(caps.GL_ARB_instanced_arrays);
        assertFalse(caps.GL_ARB_debug_output);
    }
}
