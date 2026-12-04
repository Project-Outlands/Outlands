package net.minecraftforge.client.render.vertex;

import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.stage.FrameBoundaries;
import net.minecraftforge.client.render.stage.RenderStages;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where an anchored pass's operations end up in the frame's list.
 *
 * <p><b>What this pins.</b> The splice is the whole of "an anchored pass runs where it asked to": it decides the
 * index, the order when several gaps land on one position, and what a pass with a target of its own switches back to.
 * Each of those is wrong in a way that produces a plausible picture - an effect drawn one stage early, two effects
 * swapped, or a pass that leaves the frame bound to its own target - so each is asserted here rather than left to a
 * frame dump.</p>
 */
class AnchoredPassesTest {

    private static final Program PROGRAM = new Program() {
        @Override
        public ProgramDesc desc() {
            throw new UnsupportedOperationException("a test program has no descriptor");
        }

        @Override
        public void close() {
        }
    };

    private static final Mesh MESH = new Mesh() {
        @Override
        public MeshDesc desc() {
            throw new UnsupportedOperationException("a test mesh has no descriptor");
        }

        @Override
        public void upload(ByteBuffer vertices, ByteBuffer indices) {
        }

        @Override
        public void close() {
        }
    };

    /** An operation that carries a stage, which is what the boundaries are derived from. */
    private static FrameDraws.Operation staged(int stage) {
        return new FrameDraws.ApiDraw(new DrawCall(PROGRAM, null, MESH, Blend.REPLACE, Depth.OFF, Cull.NONE, 1,
                false, null), stage);
    }

    /** A clear whose target is the number handed in, so the list says where each one came from. */
    private static FrameDraws.Operation clear(int target) {
        return new FrameDraws.Clear(0x4000, new float[] {0, 0, 0, 1}, 0.0, 0, false, new int[4], 0, target);
    }

    private static int beforeGui() {
        return FrameBoundaries.gapOf("before:gui");
    }

    @Test
    void nothingIsSplicedWhenNothingIsAnchored() {
        AnchoredPasses anchored = new AnchoredPasses();
        assertTrue(anchored.isEmpty(), "a frame with no anchored pass has nothing waiting");

        List<FrameDraws.Operation> ops = new ArrayList<>(List.of(staged(RenderStages.SKY), staged(RenderStages.GUI)));
        anchored.splice(ops);

        assertEquals(2, ops.size(), "the list is untouched");
    }

    @Test
    void aBundleLandsBeforeTheFirstOperationOfItsStage() {
        AnchoredPasses anchored = new AnchoredPasses();
        anchored.open(beforeGui(), 0, 0, 0).ops().add(clear(1));

        List<FrameDraws.Operation> ops = new ArrayList<>(List.of(
                staged(RenderStages.TERRAIN_SOLID),
                staged(RenderStages.ENTITIES),
                staged(RenderStages.GUI)));
        anchored.splice(ops);

        assertEquals(4, ops.size());
        assertEquals(1, ((FrameDraws.Clear) ops.get(2)).target(), "the bundle sits immediately before the GUI");
        assertTrue(ops.get(3) instanceof FrameDraws.ApiDraw, "and the GUI still follows it");
    }

    @Test
    void aGapNothingReachesLandsAtTheEndOfTheFrame() {
        AnchoredPasses anchored = new AnchoredPasses();
        anchored.open(beforeGui(), 0, 0, 0).ops().add(clear(1));

        // A frame with no GUI at all: the anchor still has to run, and the end of the frame is where it is.
        List<FrameDraws.Operation> ops = new ArrayList<>(List.of(staged(RenderStages.SKY),
                staged(RenderStages.ENTITIES)));
        anchored.splice(ops);

        assertEquals(3, ops.size());
        assertEquals(1, ((FrameDraws.Clear) ops.get(2)).target(), "the bundle is the last thing in the frame");
    }

    @Test
    void aPassWithATargetSwitchesBackToWhatTheFrameWasDrawingInto() {
        AnchoredPasses anchored = new AnchoredPasses();
        AnchoredPasses.Bundle bundle = anchored.open(beforeGui(), 7, 4, 4);
        bundle.head().add(clear(7));
        bundle.ops().add(staged(RenderStages.UNKNOWN));
        bundle.close();

        // The frame switched into a target of its own before the GUI, so the anchored pass has to switch back to
        // that target and not to the window.
        List<FrameDraws.Operation> ops = new ArrayList<>(List.of(
                staged(RenderStages.ENTITIES),
                new FrameDraws.TargetBind(9, 8, 8, false),
                staged(RenderStages.GUI)));
        anchored.splice(ops);

        assertEquals(7, ops.size(), "three operations and the bundle's four: " + ops);
        assertEquals(7, ((FrameDraws.TargetBind) ops.get(2)).target(), "into its own target");
        assertEquals(7, ((FrameDraws.Clear) ops.get(3)).target(), "cleared");
        assertEquals(9, ((FrameDraws.TargetBind) ops.get(5)).target(), "and back to what the frame was in");
        assertTrue(ops.get(6) instanceof FrameDraws.ApiDraw, "before the GUI");
    }

    @Test
    void anUnclosedPassLeavesItsTargetBound() {
        AnchoredPasses anchored = new AnchoredPasses();
        AnchoredPasses.Bundle bundle = anchored.open(beforeGui(), 7, 4, 4);
        bundle.ops().add(staged(RenderStages.UNKNOWN));

        List<FrameDraws.Operation> emitted = bundle.emit(0);

        assertEquals(2, emitted.size(), "the switch in and the draw, and no switch back");
        assertTrue(emitted.get(0) instanceof FrameDraws.TargetBind);
        assertFalse(bundle.closed());
    }

    @Test
    void severalGapsOnOnePositionKeepTheFrameSOrder() {
        AnchoredPasses anchored = new AnchoredPasses();
        int afterSky = FrameBoundaries.gapOf("after:sky");
        anchored.open(afterSky, 0, 0, 0).ops().add(clear(afterSky));
        anchored.open(beforeGui(), 0, 0, 0).ops().add(clear(beforeGui()));

        // A frame that jumps from the sky straight to the GUI crosses every gap between them at one operation, so
        // both bundles land on the same index and their order is decided by the insertion, not by the list.
        List<FrameDraws.Operation> ops = new ArrayList<>(List.of(staged(RenderStages.SKY), staged(RenderStages.GUI)));
        anchored.splice(ops);

        assertEquals(4, ops.size(), "two operations and two bundles: " + ops);
        assertEquals(afterSky, ((FrameDraws.Clear) ops.get(1)).target(), "the earlier gap first");
        assertEquals(beforeGui(), ((FrameDraws.Clear) ops.get(2)).target(), "the later gap second");
        assertTrue(ops.get(3) instanceof FrameDraws.ApiDraw, "and the GUI still follows both");
    }

    @Test
    void twoPassesAtOneGapRunInTheOrderTheyWereOpened() {
        AnchoredPasses anchored = new AnchoredPasses();
        anchored.open(beforeGui(), 0, 0, 0).ops().add(clear(1));
        anchored.open(beforeGui(), 0, 0, 0).ops().add(clear(2));

        List<FrameDraws.Operation> ops = new ArrayList<>(List.of(staged(RenderStages.GUI)));
        anchored.splice(ops);

        assertEquals(3, ops.size());
        assertEquals(1, ((FrameDraws.Clear) ops.get(0)).target());
        assertEquals(2, ((FrameDraws.Clear) ops.get(1)).target());
    }

    @Test
    void aBundleBelongsToOneFrameAndIsDroppedWhenItIsSpliced() {
        AnchoredPasses anchored = new AnchoredPasses();
        AnchoredPasses.Bundle bundle = anchored.open(beforeGui(), 0, 0, 0);
        long frame = bundle.frame();
        assertEquals(anchored.frame(), frame);

        List<FrameDraws.Operation> ops = new ArrayList<>(List.of(staged(RenderStages.GUI)));
        anchored.splice(ops);

        assertTrue(anchored.isEmpty(), "nothing is left to be drawn a second time");
        assertEquals(frame + 1, anchored.frame(), "and the next frame is a new one");
    }

    @Test
    void aGapThatIsNotAPositionIsRefused() {
        AnchoredPasses anchored = new AnchoredPasses();
        assertTrue(assertThrows(() -> anchored.open(-1, 0, 0, 0)).contains("not a position"));
        assertTrue(assertThrows(() -> anchored.open(FrameBoundaries.gapCount(), 0, 0, 0))
                .contains("not a position"));
    }

    private static String assertThrows(Runnable what) {
        try {
            what.run();
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        throw new AssertionError("nothing was thrown");
    }
}
