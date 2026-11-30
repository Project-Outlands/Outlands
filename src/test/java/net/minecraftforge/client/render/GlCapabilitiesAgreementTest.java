package net.minecraftforge.client.render;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraftforge.client.render.NonGlTestBackend;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The three answers to "is there a framebuffer" have to agree.
 *
 * <p>They are {@link GlAnswers} (the contract, for callers inside this project), {@code OpenGlHelper.framebufferSupported}
 * (the field vanilla and half the pack read) and {@code GLContext.getCapabilities()} (what a mod reads). The middle one
 * is derived by {@code OpenGlHelper.initializeTextures}, which runs late - during texture setup - and used to recompute
 * from {@code GLContext.getCapabilities()} after the contract had already been declared, so the field ended up false
 * while the contract said true. OpenBlocks' sky block renderer read that field, gave up with "Framebuffer not enabled"
 * and drew a grey block instead of the sky.
 */
class GlCapabilitiesAgreementTest {

    @BeforeEach
    void nonGl() {
        NonGlTestBackend.select();
    }

    @AfterEach
    void restore() {
        NonGlTestBackend.restore();
    }

    @Test
    void initializeTexturesTakesTheContractNotTheContext() {
        // initializeTextures is the method that fills every flag in OpenGlHelper. Running it here is what the game does
        // during texture setup; on a backend with no GL context it must read the contract.
        OpenGlHelper.initializeTextures();

        assertTrue(OpenGlHelper.framebufferSupported,
                "the contract declares GL_ARB_framebuffer_object, so vanilla's framebuffer path must be on");
        assertTrue(OpenGlHelper.openGL21, "the contract declares GL 2.1");
        assertTrue(OpenGlHelper.shadersSupported, "shaders follow from 2.1 plus framebuffer support");
        assertTrue(OpenGlHelper.vboSupported, "the contract declares GL 1.5, and display lists are not implemented");
        assertTrue(net.minecraftforge.client.render.state.backend.FrameStates.forNonGl() != null,
                "the test still has a non-GL backend after initializeTextures");
        assertTrue(OpenGlHelper.isFramebufferEnabled(), "what mods actually call");
    }
}
