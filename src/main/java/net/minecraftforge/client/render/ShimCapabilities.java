package net.minecraftforge.client.render;

import net.minecraft.client.renderer.OpenGlHelper;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GLCapabilitiesOverride;
import org.lwjgl.opengl.GLContext;

/**
 * Installs the shim's contract into the two places that answer "is this feature available".
 *
 * <p><b>There are two, and only one of them was being told.</b> {@link GlAnswers} builds the contract's table and hands
 * it to callers inside this project. {@code GLContext.getCapabilities()} is what mods ask, and it reads the native
 * context or the names installed through {@link GLCapabilitiesOverride} - which nothing installed. So a mod that
 * branched on a capability was told nothing was supported; OpenBlocks' sky block renderer gave up with "Framebuffer not
 * enabled" and drew a plain grey block instead of the sky.</p>
 *
 * <p><b>And a third place caches it.</b> {@code OpenGlHelper}'s static initialiser copies the flags it cares about into
 * fields - {@code framebufferSupported}, {@code shadersSupported}, {@code vboSupported} - once, at whatever moment the
 * class is first touched. If that moment came before this ran, the fields hold the answers from an empty table for the
 * life of the process. Touching the class here forces it to initialise, and then the flags are re-derived from the table
 * this just installed, so the order the two initialisers happen in stops mattering.</p>
 */
public final class ShimCapabilities {

    private static final Logger LOGGER = LogManager.getLogger("Outlands|render");

    private ShimCapabilities() {}

    /**
     * Declares the contract, then brings the derived flags in line with it. Idempotent; called once when a non-GL
     * backend takes the frame.
     */
    public static void install() {
        GLCapabilitiesOverride.set(GlAnswers.declaredCapabilityNames());
        GLContext.refreshCapabilities();

        // Touching OpenGlHelper runs its initialiser if it has not run yet, which reads the table installed above.
        ContextCapabilities caps = GLContext.getCapabilities();
        boolean framebuffer = (caps.OpenGL14 || caps.GL_EXT_blend_func_separate)
                && (caps.GL_ARB_framebuffer_object || caps.GL_EXT_framebuffer_object || caps.OpenGL30);
        OpenGlHelper.framebufferSupported = framebuffer;
        OpenGlHelper.openGL21 = caps.OpenGL21;
        OpenGlHelper.shadersSupported = framebuffer && (caps.OpenGL21
                || caps.GL_ARB_vertex_shader && caps.GL_ARB_fragment_shader && caps.GL_ARB_shader_objects);
        OpenGlHelper.extBlendFuncSeparate = caps.GL_EXT_blend_func_separate && !caps.OpenGL14;
        // vboSupported follows the contract's OpenGL15, and vanilla's own path already assumes it: answering false
        // selects display lists, which no backend implements.
        OpenGlHelper.vboSupported = caps.OpenGL15 || caps.GL_ARB_vertex_buffer_object;

        // Logged with the state it was derived from, because the interesting failure is not this line but a later
        // reader disagreeing with it: the table, the native context and the override are three different things that
        // all claim to answer "is there a framebuffer".
        LOGGER.info("Declared the shim contract: framebuffer={}, shaders={}, vbo={} (hasGLContext={}, override={} names)",
                framebuffer, OpenGlHelper.shadersSupported, OpenGlHelper.vboSupported,
                org.lwjgl.opengl.Display.hasGLContext(), GLCapabilitiesOverride.get().size());
    }
}
