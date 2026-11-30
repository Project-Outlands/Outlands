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
 * {@code glBlitFramebuffer} becomes an operation in the frame, not a call.
 *
 * <p><b>Why it cannot be a call.</b> The frame is recorded before it is replayed, and the transfer has to happen where
 * the caller put it - between the draws that produced the source and the draws that read the destination. It is also
 * the one operation whose two ends can be different framebuffers, so it is the only place the read and draw bindings
 * have to be tracked separately.</p>
 */
class BlitRecordingTest {

    private static final int GL_COLOR_BUFFER_BIT = 0x4000;
    private static final int GL_DEPTH_BUFFER_BIT = 0x100;
    private static final int GL_NEAREST = 9728;
    private static final int GL_LINEAR = 9729;
    private static final int GL_READ_FRAMEBUFFER = 36008;
    private static final int GL_DRAW_FRAMEBUFFER = 36009;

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

    private static FrameDraws.Blit onlyBlit() {
        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(1, ops.size(), "expected one operation, got " + ops);
        return (FrameDraws.Blit) assertInstanceOf(FrameDraws.Blit.class, ops.get(0));
    }

    @Test
    void theReadAndDrawBindingsAreTheTwoEnds() {
        ShimGl.glBindFramebuffer(GL_READ_FRAMEBUFFER, 7);
        ShimGl.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 9);
        // The draw binding is a target switch in its place in the frame; the blit follows it.
        ShimGl.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 9);

        ShimGl.glBlitFramebuffer(0, 0, 64, 64, 10, 20, 74, 84, GL_COLOR_BUFFER_BIT, GL_LINEAR);

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertInstanceOf(FrameDraws.TargetBind.class, ops.get(0), "binding the draw side moves the frame's target");
        FrameDraws.Blit blit = (FrameDraws.Blit) assertInstanceOf(FrameDraws.Blit.class, ops.get(1));
        assertEquals(7, blit.source());
        assertEquals(9, blit.destination());
        assertEquals(64, blit.sourceX1());
        assertEquals(10, blit.destinationX0());
        assertEquals(74, blit.destinationX1());
        assertEquals(GL_LINEAR, blit.filter(), "the filter travels: a scaled blit needs it");
    }

    @Test
    void bindingTheWholeFramebufferMovesBothEnds() {
        ShimGl.glBindFramebuffer(36160, 5);

        ShimGl.glBlitFramebuffer(0, 0, 16, 16, 0, 0, 16, 16, GL_COLOR_BUFFER_BIT, GL_NEAREST);

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        FrameDraws.Blit blit = (FrameDraws.Blit) assertInstanceOf(FrameDraws.Blit.class, ops.get(1));
        assertEquals(5, blit.source(), "GL_FRAMEBUFFER binds read and draw together");
        assertEquals(5, blit.destination());
        assertEquals(GL_NEAREST, blit.filter());
    }

    @Test
    void theWindowIsZeroOnEitherSide() {
        ShimGl.glBindFramebuffer(36160, 3);
        ShimGl.glBindFramebuffer(36160, 0);

        ShimGl.glBlitFramebuffer(0, 0, 8, 8, 0, 0, 8, 8, GL_COLOR_BUFFER_BIT, GL_NEAREST);

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        FrameDraws.Blit blit = (FrameDraws.Blit) assertInstanceOf(FrameDraws.Blit.class, ops.get(ops.size() - 1));
        assertEquals(0, blit.source(), "the window's image is framebuffer 0, as in GL");
        assertEquals(0, blit.destination());
    }

    @Test
    void aDepthMaskIsReportedAndTheColourPartStillRuns() {
        ShimGl.glBindFramebuffer(36160, 3);

        ShimGl.glBlitFramebuffer(0, 0, 8, 8, 0, 0, 8, 8, GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT, GL_NEAREST);

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertTrue(ops.stream().anyMatch(op -> op instanceof FrameDraws.Blit),
                "the colour part is recorded even when depth was also asked for: " + ops);
    }

    @Test
    void theVanillaHelperEntryPointSharesTheSameState() {
        // OpenBlocks' blitter calls OpenGlHelper.glBindFramebuffer, not GL30's, so the tracking has to live where both
        // entry points reach it. With only the facade routing, the binding was reported as unsupported and the blit
        // read whatever had been bound before.
        net.minecraft.client.renderer.OpenGlHelper.glBindFramebuffer(GL_READ_FRAMEBUFFER, 11);
        net.minecraft.client.renderer.OpenGlHelper.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 13);

        ShimGl.glBlitFramebuffer(0, 0, 4, 4, 0, 0, 4, 4, GL_COLOR_BUFFER_BIT, GL_NEAREST);

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        FrameDraws.Blit blit = (FrameDraws.Blit) assertInstanceOf(FrameDraws.Blit.class, ops.get(ops.size() - 1));
        assertEquals(11, blit.source());
        assertEquals(13, blit.destination());
    }

    @Test
    void anImpossibleFramebufferNameIsIgnoredRatherThanRecorded() {
        // -1 is what a Framebuffer's name is before anything created it. Recording that as a target took the whole
        // frame down with "the frame asked to draw into render target -1", so it is dropped and reported instead.
        ShimGl.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, -1);

        assertTrue(FrameDraws.drain().isEmpty(), "a binding that names no framebuffer records nothing");
    }

    @Test
    void outsideAFrameNothingIsRecorded() {
        FrameDraws.drain();
        assertFalse(FrameDraws.isCollecting());
        ShimGl.glBlitFramebuffer(0, 0, 8, 8, 0, 0, 8, 8, GL_COLOR_BUFFER_BIT, GL_NEAREST);
        assertTrue(FrameDraws.pending() == 0, "a blit outside the frame has nowhere to go and records nothing");
    }
}
