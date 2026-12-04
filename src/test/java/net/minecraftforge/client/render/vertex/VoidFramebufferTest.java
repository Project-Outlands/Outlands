package net.minecraftforge.client.render.vertex;

import net.minecraftforge.client.render.NonGlTestBackend;
import net.minecraftforge.client.render.shim.ShimGl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The framebuffer a mod creates for itself has no render target, and its name must not say otherwise.
 *
 * <p><b>Why the name matters.</b> {@code glGenFramebuffers} used to answer 0, and 0 is GL's name for the default
 * framebuffer - the window. A mod that created a framebuffer, attached a texture and rendered into it therefore
 * rendered into the screen, and the picture it read back was the game's, not its own. A name that is not the window's
 * fixes that; the draws into it are discarded, which is what GL does with a framebuffer that has no attachment.</p>
 */
class VoidFramebufferTest {

    private static final int GL_FRAMEBUFFER = 36160;

    @BeforeEach
    void begin() {
        NonGlTestBackend.select();
        FrameDraws.beginCollecting();
        ShimGl.setImpl(new net.minecraftforge.client.render.shim.FrameShim());
    }

    @AfterEach
    void end() {
        FrameDraws.drain();
        ShimGl.setImpl(null);
        NonGlTestBackend.restore();
    }

    @Test
    void theNameIsNotTheWindows() {
        int framebuffer = ShimGl.glGenFramebuffers();
        assertNotEquals(0, framebuffer, "0 is the window, and a mod's own framebuffer is not the window");
        assertTrue(framebuffer < 0, "GL's names are unsigned, so a negative one cannot be one of them");
    }

    @Test
    void twoFramebuffersGetTwoNames() {
        assertNotEquals(ShimGl.glGenFramebuffers(), ShimGl.glGenFramebuffers(),
                "each framebuffer a mod creates is its own object");
    }

    @Test
    void bindingItIsRecordedAsATargetSwitch() {
        int framebuffer = ShimGl.glGenFramebuffers();
        ShimGl.glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(1, ops.size(), "expected one operation, got " + ops);
        FrameDraws.TargetBind bind = assertInstanceOf(FrameDraws.TargetBind.class, ops.get(0));
        assertEquals(framebuffer, bind.target(), "the binding names the framebuffer the mod created");
    }
}
