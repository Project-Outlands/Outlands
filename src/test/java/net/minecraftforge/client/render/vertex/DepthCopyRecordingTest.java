package net.minecraftforge.client.render.vertex;

import net.minecraftforge.client.render.NonGlTestBackend;
import net.minecraftforge.client.render.shim.ShimGl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A depth capture is recorded as a depth capture, not as a colour copy.
 *
 * <p>Betweenlands' post-processing reads the world's depth through
 * {@code glCopyTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT, ...)}. The internal format used to be dropped, so that
 * call became "copy the colour picture into a texture" and every shader that reconstructed depth from it read the
 * picture instead - a fault with no error anywhere, on a texture that looks like it holds something.</p>
 */
class DepthCopyRecordingTest {

    private static final int GL_TEXTURE_2D = 3553;
    private static final int GL_DEPTH_COMPONENT = 6402;
    private static final int GL_DEPTH_COMPONENT24 = 33190;
    private static final int GL_RGBA = 6408;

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
    void theDepthInternalFormatMakesItADepthCopy() {
        int texture = ShimGl.glGenTextures();
        ShimGl.glBindTexture(GL_TEXTURE_2D, texture);

        ShimGl.glCopyTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT, 0, 0, 320, 240, 0);

        FrameDraws.FramebufferCopy copy = onlyCopy();
        assertTrue(copy.depth(), "GL_DEPTH_COMPONENT means the depth attachment, not the colour one");
        assertEquals(texture, copy.texture());
        assertEquals(320, copy.width());
        assertEquals(240, copy.height());
    }

    @Test
    void aSizedDepthFormatIsAlsoADepthCopy() {
        int texture = ShimGl.glGenTextures();
        ShimGl.glBindTexture(GL_TEXTURE_2D, texture);

        ShimGl.glCopyTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT24, 0, 0, 8, 8, 0);

        assertTrue(onlyCopy().depth(), "GL_DEPTH_COMPONENT24 is a depth format too");
    }

    @Test
    void aColourFormatStaysAColourCopy() {
        int texture = ShimGl.glGenTextures();
        ShimGl.glBindTexture(GL_TEXTURE_2D, texture);

        ShimGl.glCopyTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 0, 0, 16, 16, 0);

        assertFalse(onlyCopy().depth(), "the main menu's blur is a colour copy and must stay one");
    }

    private static FrameDraws.FramebufferCopy onlyCopy() {
        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(1, ops.size(), "expected one operation, got " + ops);
        return (FrameDraws.FramebufferCopy) assertInstanceOf(FrameDraws.FramebufferCopy.class, ops.get(0));
    }
}
