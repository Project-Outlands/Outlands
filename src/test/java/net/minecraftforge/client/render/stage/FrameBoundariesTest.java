package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameBoundariesTest {

    @Test
    void beforeAndAfterNamesCanDescribeTheSameGap() {
        assertEquals(FrameBoundaries.gapOf("before:gui"), FrameBoundaries.gapOf("after:block_highlight"));
        assertEquals(FrameBoundaries.gapOf("before:present"), FrameBoundaries.gapOf("after:gui"));
        assertEquals(FrameBoundaries.gapCount() - 1, FrameBoundaries.gapOf("before:present"));
    }

    @Test
    void cursorFiresEveryGapOnceEvenWhenAStageIsMissing() {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        int beforeTerrain = FrameBoundaries.gapOf("before:terrain_solid");
        int afterTerrain = FrameBoundaries.gapOf("after:terrain_solid");
        int beforeGui = FrameBoundaries.gapOf("before:gui");

        assertArrayEquals(new int[] {FrameBoundaries.gapOf("before:sky")},
                cursor.advance(RenderStages.SKY));
        assertArrayEquals(new int[] {FrameBoundaries.gapOf("before:clouds")},
                cursor.advance(RenderStages.CLOUDS));
        assertArrayEquals(new int[] {beforeTerrain}, cursor.advance(RenderStages.TERRAIN_SOLID));
        assertArrayEquals(new int[] {afterTerrain}, cursor.advance(RenderStages.TERRAIN_CUTOUT_MIPPED));
        assertArrayEquals(new int[0], cursor.advance(RenderStages.TERRAIN_SOLID));
        int[] crossedToGui = cursor.advance(RenderStages.GUI);
        boolean crossedBeforeGui = false;
        for (int gap : crossedToGui) {
            crossedBeforeGui |= gap == beforeGui;
        }
        assertTrue(crossedBeforeGui);
        assertTrue(cursor.hasFired(beforeGui));

        int[] remaining = cursor.finish();
        assertEquals(1, remaining.length);
        assertEquals(FrameBoundaries.gapOf("before:present"), remaining[0]);
    }

    @Test
    void unknownAnchorIsRejectedWithTheKnownStageNames() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> FrameBoundaries.gapOf("before:not_a_stage"));

        assertTrue(failure.getMessage().contains("terrain_solid"));
        assertTrue(failure.getMessage().contains("gui"));
    }
}
