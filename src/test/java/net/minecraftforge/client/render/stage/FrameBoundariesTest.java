package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameBoundariesTest {

    // Fixed first crossings in EntityRenderer.renderWorldPass, then the first GUI scope.
    private static final List<String> ORDERED = List.of(
            "sky", "terrain_solid", "terrain_cutout_mipped", "terrain_cutout", "entities", "block_entities",
            "block_highlight", "particles", "weather", "terrain_translucent", "hand", "gui");

    /** Representative patched enter/exit events (empty string = exit), at one camera height per frame. */
    private static List<String> frame(boolean earlyClouds) {
        List<String> events = new ArrayList<>(List.of("sky", ""));
        if (earlyClouds) {
            events.addAll(List.of("clouds", ""));
        }
        events.addAll(List.of(
                "terrain_solid", "", "terrain_cutout_mipped", "", "terrain_cutout", "",
                "entities", "block_entities", "", "", "block_highlight", "", "particles", "", "weather", "",
                "terrain_translucent", "", "entities", "block_entities", "", ""));
        if (!earlyClouds) {
            events.addAll(List.of("clouds", ""));
        }
        events.addAll(List.of("hand", "", "gui", "", "gui", "", "gui", "")); // HUD, screen, then toasts
        return events;
    }

    @AfterEach
    void clearListener() {
        RenderStages.listener(null);
        RenderStages.reset();
    }

    @Test
    void beforeAndAfterNamesCanDescribeTheSameGap() {
        assertEquals(FrameBoundaries.gapOf("before:gui"), FrameBoundaries.gapOf("after:hand"));
        assertEquals(FrameBoundaries.gapOf("before:present"), FrameBoundaries.gapOf("after:gui"));
        assertEquals(FrameBoundaries.gapOf("after:sky"), FrameBoundaries.gapOf("before:terrain_solid"));
        assertEquals(FrameBoundaries.gapCount() - 1, FrameBoundaries.gapOf("before:present"));
    }

    @Test
    void ambiguousAndPostBlitNamesAreNotPublishedOrAccepted() {
        assertFalse(FrameBoundaries.stageNames().contains("clouds"));
        for (String anchor : List.of("before:clouds", "after:clouds", "after:present")) {
            assertFalse(FrameBoundaries.describe().toString().contains(anchor));
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> FrameBoundaries.gapOf(anchor));
            assertTrue(failure.getMessage().contains(anchor));
            assertTrue(failure.getMessage().contains(anchor.endsWith("clouds") ? "before:terrain_solid" : "before:present"));
        }
    }

    @Test
    void anchorsLandOnTheFirstOrderedCrossingWithEarlyClouds() {
        assertCrossings(frame(true));
    }

    @Test
    void anchorsLandOnTheFirstOrderedCrossingWithLateClouds() {
        assertCrossings(frame(false));
    }

    private static void assertCrossings(List<String> events) {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        Map<Integer, Integer> firedAt = new HashMap<>();
        int[] step = {0};
        RenderStages.listener(stage -> {
            for (int gap : cursor.advance(stage)) {
                assertNull(firedAt.put(gap, step[0]), "gap " + FrameBoundaries.describe().get(gap) + " fired twice");
            }
        });
        for (int event = 0; event < events.size(); event++) {
            step[0] = event;
            String stage = events.get(event);
            if (stage.isEmpty()) {
                RenderStages.exit();
            } else {
                RenderStages.enter(stageNamed(stage));
                assertEquals(stage, RenderStages.name(RenderStages.current()));
            }
        }
        for (int gap : cursor.finish()) {
            assertNull(firedAt.put(gap, events.size()), "gap " + FrameBoundaries.describe().get(gap) + " fired twice");
        }

        assertEquals(FrameBoundaries.gapCount(), firedAt.size());
        for (int i = 0; i < ORDERED.size(); i++) {
            String stage = ORDERED.get(i);
            assertEquals(events.indexOf(stage), firedAt.get(FrameBoundaries.gapOf("before:" + stage)), "before:" + stage);
            int next = i + 1 < ORDERED.size() ? events.indexOf(ORDERED.get(i + 1)) : events.size();
            assertEquals(next, firedAt.get(FrameBoundaries.gapOf("after:" + stage)), "after:" + stage);
        }
        int present = firedAt.get(FrameBoundaries.gapOf("before:present"));
        assertEquals(events.size(), present);
    }

    @Test
    void cursorFiresEveryGapOnceEvenWhenAStageIsMissing() {
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        int beforeTerrain = FrameBoundaries.gapOf("before:terrain_solid");
        int afterTerrain = FrameBoundaries.gapOf("after:terrain_solid");
        int beforeGui = FrameBoundaries.gapOf("before:gui");

        assertArrayEquals(new int[] {FrameBoundaries.gapOf("before:sky")},
                cursor.advance(RenderStages.SKY));
        assertArrayEquals(new int[0], cursor.advance(RenderStages.CLOUDS));
        assertArrayEquals(new int[] {beforeTerrain}, cursor.advance(RenderStages.TERRAIN_SOLID));
        assertArrayEquals(new int[] {afterTerrain}, cursor.advance(RenderStages.TERRAIN_CUTOUT_MIPPED));
        assertArrayEquals(new int[0], cursor.advance(RenderStages.TERRAIN_SOLID));
        assertArrayEquals(IntStream.rangeClosed(afterTerrain + 1, beforeGui).toArray(), cursor.advance(RenderStages.GUI));
        assertTrue(cursor.hasFired(beforeGui));
        assertArrayEquals(new int[0], cursor.advance(RenderStages.CLOUDS));
        assertEquals(beforeGui, cursor.position());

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
