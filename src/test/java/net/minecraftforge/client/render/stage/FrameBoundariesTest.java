package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where an anchored pass lands in a frame.
 *
 * <p><b>What this pins.</b> The three rules that make an anchor mean something: a stage that produced nothing still
 * has a position, a gap fires once even when a mod redraws the stage around it, and an unattributed operation moves
 * nothing. Each of them is a sentence in {@link FrameBoundaries} that a later change could quietly break, and each
 * one has a failure a mod cannot diagnose from a picture - an effect that runs twice, or never, or at the wrong end
 * of the frame.</p>
 */
class FrameBoundariesTest {

    private static final int[] ORDER = RenderStages.order();

    @Test
    void thereIsOneGapBeforeEveryStageAndOneAfterTheLast() {
        assertEquals(ORDER.length + 1, FrameBoundaries.gapCount());
        // The first gap is before the first stage, the last is after the last: the frame's two ends.
        assertEquals(0, FrameBoundaries.gapOf("before:" + RenderStages.name(ORDER[0])));
        assertEquals(ORDER.length, FrameBoundaries.gapOf("after:" + RenderStages.name(ORDER[ORDER.length - 1])));
    }

    @Test
    void beforeAndAfterNameTheGapsOnEitherSideOfAStage() {
        for (int i = 0; i < ORDER.length; i++) {
            String stage = RenderStages.name(ORDER[i]);
            assertEquals(i, FrameBoundaries.gapOf("before:" + stage), "before:" + stage);
            assertEquals(i + 1, FrameBoundaries.gapOf("after:" + stage), "after:" + stage);
        }
    }

    @Test
    void theEndOfTheFrameIsOneGapUnderTwoNames() {
        int last = FrameBoundaries.gapCount() - 1;
        assertEquals(last, FrameBoundaries.gapOf("before:present"));
        assertEquals(last, FrameBoundaries.gapOf("after:present"));
        // And it is the same position as "after the last stage": a pass that wants the finished frame can say it
        // either way.
        assertEquals(last, FrameBoundaries.gapOf("after:" + RenderStages.name(ORDER[ORDER.length - 1])));
    }

    @Test
    void anAnchorThatNamesNothingIsRefusedWithTheNamesThatExist() {
        IllegalArgumentException stage = assertThrows(IllegalArgumentException.class,
                () -> FrameBoundaries.gapOf("after:gbuffers_water"));
        assertTrue(stage.getMessage().contains("gbuffers_water"), stage.getMessage());
        assertTrue(stage.getMessage().contains("terrain_solid"),
                "the message lists the stages that do exist: " + stage.getMessage());

        IllegalArgumentException side = assertThrows(IllegalArgumentException.class,
                () -> FrameBoundaries.gapOf("terrain_solid"));
        assertTrue(side.getMessage().contains("before:"), side.getMessage());

        assertThrows(IllegalArgumentException.class, () -> FrameBoundaries.gapOf(null));
    }

    @Test
    void aFrameInOrderCrossesEveryGapOnce() {
        List<Integer> fired = cross(ORDER);

        List<Integer> every = new ArrayList<>();
        for (int gap = 0; gap < FrameBoundaries.gapCount(); gap++) {
            every.add(gap);
        }
        assertEquals(every, fired, "each gap fires exactly once, in ascending order");
    }

    @Test
    void aStageThatProducedNothingStillHasItsPosition() {
        // A frame with no weather and no translucent terrain: the gaps after them are never crossed by an operation
        // of their own, so they fire at the next stage that does appear - and the ones nothing reaches fire at the
        // end. Every anchor runs, exactly once.
        List<Integer> fired = cross(new int[] {RenderStages.SKY, RenderStages.TERRAIN_SOLID, RenderStages.ENTITIES,
                RenderStages.GUI});

        int afterWeather = FrameBoundaries.gapOf("after:weather");
        assertTrue(fired.contains(afterWeather), "after:weather fired even though nothing was weather");
        assertEquals(FrameBoundaries.gapCount() - 1, fired.get(fired.size() - 1),
                "and the last gap - the end of the frame - fired last");
        assertEquals(FrameBoundaries.gapCount(), fired.size(), "every gap fired exactly once");
    }

    @Test
    void aFrameWithNoOperationsStillRunsEveryAnchor() {
        List<Integer> fired = cross(new int[0]);
        assertEquals(FrameBoundaries.gapCount(), fired.size(),
                "an empty frame fires every gap, so an anchored pass is never silently skipped");
    }

    @Test
    void anUnattributedOperationMovesNothing() {
        List<Integer> with = cross(new int[] {RenderStages.SKY, RenderStages.UNKNOWN, RenderStages.UNKNOWN,
                RenderStages.ENTITIES});
        List<Integer> without = cross(new int[] {RenderStages.SKY, RenderStages.ENTITIES});
        assertEquals(without, with, "a copy, a clear or a mod's draw outside every stage is not a position");
    }

    @Test
    void aStageDrawnTwiceDoesNotRunItsAnchorTwice() {
        // The entities pass, then a mod's screen drawn from inside a renderer (which nests the GUI stage), then the
        // rest of the entities pass, then the hand.
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        List<Integer> fired = new ArrayList<>();
        collect(cursor.advance(RenderStages.ENTITIES), fired);
        collect(cursor.advance(RenderStages.GUI), fired);
        collect(cursor.advance(RenderStages.ENTITIES), fired);
        collect(cursor.advance(RenderStages.HAND), fired);
        collect(cursor.finish(), fired);

        int afterEntities = FrameBoundaries.gapOf("after:entities");
        assertEquals(1, count(fired, afterEntities), "after:entities fired once, not once per visit");
        assertEquals(FrameBoundaries.gapCount(), fired.size(), "and every gap fired exactly once");
        assertTrue(cursor.hasFired(afterEntities));
    }

    @Test
    void goingBackwardsCrossesNothing() {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        cursor.advance(RenderStages.TERRAIN_SOLID);
        cursor.advance(RenderStages.ENTITIES);

        assertArrayEquals(new int[0], cursor.advance(RenderStages.TERRAIN_SOLID),
                "a stage that is already behind the cursor crosses nothing");
        assertEquals(2, cursor.position(), "and the cursor follows it back");
    }

    @Test
    void aStageThisClassDoesNotKnowIsRefusedRatherThanPlaced() {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        assertThrows(IllegalArgumentException.class, () -> cursor.advance(RenderStages.count() + 7));
    }

    @Test
    void aCursorIsPerFrame() {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        cursor.advance(RenderStages.GUI);
        cursor.finish();
        assertTrue(cursor.hasFired(FrameBoundaries.gapOf("before:gui")));

        cursor.reset();
        assertFalse(cursor.hasFired(FrameBoundaries.gapOf("before:gui")), "a new frame starts with nothing fired");
        assertEquals(-1, cursor.position());
    }

    /** Every gap a frame of these stages fires, in the order it fires them. */
    private static List<Integer> cross(int[] stages) {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        List<Integer> fired = new ArrayList<>();
        for (int stage : stages) {
            collect(cursor.advance(stage), fired);
        }
        collect(cursor.finish(), fired);
        return fired;
    }

    private static void collect(int[] gaps, List<Integer> into) {
        for (int gap : gaps) {
            into.add(gap);
        }
    }

    private static int count(List<Integer> gaps, int gap) {
        int count = 0;
        for (int value : gaps) {
            if (value == gap) {
                count++;
            }
        }
        return count;
    }
}
