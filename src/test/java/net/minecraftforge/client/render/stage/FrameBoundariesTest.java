package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameBoundariesTest {

    /**
     * The stages in the order the patched frame draws them, from the call sites rather than from
     * {@link RenderStages#order()}: {@code EntityRenderer.renderWorldPass} (sky, clouds, the three opaque terrain
     * layers, entities, the selection box, particles, rain and snow, the translucent layer, the second entities pass,
     * the clouds from above the cloud layer, the hand) and the GUI pass.
     */
    private static final List<String> DRAWN = List.of(
            "sky",
            "clouds",
            "terrain_solid",
            "terrain_cutout_mipped",
            "terrain_cutout",
            "entities",
            "block_entities",
            "block_highlight",
            "particles",
            "weather",
            "terrain_translucent",
            "hand",
            "gui");

    /** One frame as enter/exit events; an empty string is the exit that closes the stage entered before it. */
    private static final List<String> FRAME = List.of(
            "sky", "",
            "clouds", "",
            "terrain_solid", "",
            "terrain_cutout_mipped", "",
            "terrain_cutout", "",
            "entities", "block_entities", "", "",
            "block_highlight", "",
            "particles", "",
            "weather", "",
            "terrain_translucent", "",
            "entities", "block_entities", "", "",
            "clouds", "",
            "hand", "",
            "gui", "");

    @AfterEach
    void clearListener() {
        RenderStages.listener(null);
        RenderStages.reset();
    }

    @Test
    void beforeAndAfterNamesCanDescribeTheSameGap() {
        assertEquals(FrameBoundaries.gapOf("before:gui"), FrameBoundaries.gapOf("after:hand"));
        assertEquals(FrameBoundaries.gapOf("before:present"), FrameBoundaries.gapOf("after:gui"));
        assertEquals(FrameBoundaries.gapOf("before:present"), FrameBoundaries.gapOf("after:present"));
        assertEquals(FrameBoundaries.gapCount() - 1, FrameBoundaries.gapOf("before:present"));
    }

    @Test
    void stageOrderMatchesTheOrderThePatchedFrameDrawsIn() {
        List<String> order = new ArrayList<>();
        for (int stage : RenderStages.order()) {
            order.add(RenderStages.name(stage));
        }

        assertEquals(DRAWN, order);
    }

    @Test
    void anchorsLandWhereThePatchedFrameActuallyDraws() {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        Map<Integer, Integer> firedAt = new HashMap<>();
        int[] step = {0};
        RenderStages.listener(stage -> {
            for (int gap : cursor.advance(stage)) {
                assertNull(firedAt.put(gap, step[0]), "gap " + FrameBoundaries.describe().get(gap) + " fired twice");
            }
        });
        for (int event = 0; event < FRAME.size(); event++) {
            step[0] = event;
            String stage = FRAME.get(event);
            if (stage.isEmpty()) {
                RenderStages.exit();
            } else {
                RenderStages.enter(stageNamed(stage));
            }
        }
        for (int gap : cursor.finish()) {
            assertNull(firedAt.put(gap, FRAME.size()), "gap " + FrameBoundaries.describe().get(gap) + " fired twice");
        }

        // Every anchor runs exactly once, and after its own stage: at the first event that draws something later in
        // the frame than the stage it names.
        assertEquals(FrameBoundaries.gapCount(), firedAt.size());
        for (int position = 0; position < DRAWN.size(); position++) {
            String stage = DRAWN.get(position);
            int expected = FRAME.size();
            for (int event = 0; event < FRAME.size(); event++) {
                String entered = FRAME.get(event);
                if (!entered.isEmpty() && DRAWN.indexOf(entered) > position) {
                    expected = event;
                    break;
                }
            }
            int actual = firedAt.get(FrameBoundaries.gapOf("after:" + stage));
            assertEquals(expected, actual, "after:" + stage + " fired at the wrong point in the frame");
        }
        int present = firedAt.get(FrameBoundaries.gapOf("before:present"));
        assertEquals(FRAME.size(), present);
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

    private static int stageNamed(String name) {
        for (int stage : RenderStages.order()) {
            if (RenderStages.name(stage).equals(name)) {
                return stage;
            }
        }
        throw new IllegalArgumentException("no stage named " + name);
    }
}
