package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.vertex.FrameDraws;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The rectangle a framebuffer copy actually reads, after it has been clipped to the frame.
 *
 * <p><b>Why this is worth a test.</b> A capture is sized by the texture that receives it, and that texture may be
 * larger than the frame - a mod asking for the whole screen at 2048x2048 is asking a reasonable thing. The clip is
 * four numbers of arithmetic, and getting one of them wrong reads outside the image, which is undefined behaviour
 * rather than a wrong picture. The rectangle is also in GL's bottom-left coordinates while the copy path works
 * top-down, so "which edge is being clipped" is the part worth pinning.</p>
 */
class FramebufferCopyClipTest {

    private static FrameDraws.FramebufferCopy copy(int x, int y, int width, int height) {
        return new FrameDraws.FramebufferCopy(7, 0, 0, 0, x, y, width, height, false);
    }

    @Test
    void aRectangleInsideTheFrameIsPassedThroughUntouched() {
        FrameDraws.FramebufferCopy inside = copy(0, 0, 128, 128);

        assertSame(inside, VulkanTextures.clip(inside, 854, 480),
                "the common case allocates nothing and changes nothing");
    }

    @Test
    void aRectangleLargerThanTheFrameLosesWhatSticksOut() {
        FrameDraws.FramebufferCopy clipped = VulkanTextures.clip(copy(0, 0, 2048, 2048), 854, 480);

        assertNotNull(clipped);
        assertEquals(0, clipped.x());
        assertEquals(0, clipped.y());
        assertEquals(854, clipped.width(), "a capture larger than the frame takes all the frame there is");
        assertEquals(480, clipped.height());
    }

    @Test
    void anOffsetRectangleKeepsItsOriginAndLosesItsFarEdge() {
        FrameDraws.FramebufferCopy clipped = VulkanTextures.clip(copy(700, 400, 200, 200), 854, 480);

        assertNotNull(clipped);
        assertEquals(700, clipped.x(), "the origin is what the caller asked for");
        assertEquals(400, clipped.y());
        assertEquals(154, clipped.width(), "854 - 700");
        assertEquals(80, clipped.height(), "480 - 400");
    }

    @Test
    void aRectangleWhollyOutsideTheFrameIsDroppedRatherThanClampedToNothing() {
        assertNull(VulkanTextures.clip(copy(2000, 0, 128, 128), 854, 480),
                "a copy of zero width is a validation error; no copy is the honest answer");
        assertNull(VulkanTextures.clip(copy(0, 900, 128, 128), 854, 480));
        assertNull(VulkanTextures.clip(copy(-200, 0, 128, 128), 854, 480),
                "an origin left of the frame has no part inside it");
    }

    @Test
    void aRectangleStraddlingTheOriginKeepsOnlyThePartInside() {
        FrameDraws.FramebufferCopy clipped = VulkanTextures.clip(copy(-20, -10, 100, 100), 854, 480);

        assertNotNull(clipped);
        assertEquals(0, clipped.x());
        assertEquals(0, clipped.y());
        assertEquals(80, clipped.width());
        assertEquals(90, clipped.height());
    }
}
