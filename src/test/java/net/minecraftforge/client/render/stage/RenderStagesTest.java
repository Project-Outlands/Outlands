package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderStagesTest {

    @AfterEach
    void clearThreadStage() {
        // The stack is thread-local and survives between tests on the same thread.
        while (RenderStages.current() != RenderStages.UNKNOWN) {
            RenderStages.exit();
        }
    }

    @Test
    void nothingIsCurrentUntilSomethingEnters() {
        assertEquals(RenderStages.UNKNOWN, RenderStages.current());
        assertEquals("unknown", RenderStages.name(RenderStages.UNKNOWN));
    }

    @Test
    void enterAndExitNest() {
        RenderStages.enter(RenderStages.ENTITIES);
        assertEquals(RenderStages.ENTITIES, RenderStages.current());

        // A tile entity rendered during the entities pass opens a framebuffer and draws: that draw is still an
        // entity, and when the inner scope ends the outer one is what is current again.
        RenderStages.enter(RenderStages.BLOCK_ENTITIES);
        assertEquals(RenderStages.BLOCK_ENTITIES, RenderStages.current());

        RenderStages.exit();
        assertEquals(RenderStages.ENTITIES, RenderStages.current());

        RenderStages.exit();
        assertEquals(RenderStages.UNKNOWN, RenderStages.current());
    }

    @Test
    void exitWithoutEnterIsHarmless() {
        // A patched call site that throws between enter and exit must not leave a negative depth behind, and an
        // unbalanced exit is what that finally block degenerates to.
        RenderStages.exit();
        assertEquals(RenderStages.UNKNOWN, RenderStages.current());
        RenderStages.enter(RenderStages.SKY);
        assertEquals(RenderStages.SKY, RenderStages.current());
        RenderStages.exit();
        RenderStages.exit();
        assertEquals(RenderStages.UNKNOWN, RenderStages.current());
    }

    @Test
    void deepNestingGrowsInsteadOfOverwriting() {
        int depth = 200;
        for (int i = 0; i < depth; i++) {
            RenderStages.enter(RenderStages.GUI);
        }
        assertEquals(RenderStages.GUI, RenderStages.current());
        for (int i = 0; i < depth; i++) {
            RenderStages.exit();
        }
        assertEquals(RenderStages.UNKNOWN, RenderStages.current());
    }

    @Test
    void everyStageHasAUniqueName() {
        Set<String> names = new HashSet<>();
        for (int stage = 0; stage < RenderStages.count(); stage++) {
            String name = RenderStages.name(stage);
            assertTrue(names.add(name), "duplicate stage name: " + name);
            assertFalse(name.isBlank());
        }
        // The two ends are what a dump prints when nothing was attributed, and what it prints for the GUI.
        assertEquals("unknown", RenderStages.name(RenderStages.UNKNOWN));
        assertEquals(RenderStages.count() - 1, RenderStages.GUI);
    }

    @Test
    void theOrderContainsEveryStageExactlyOnce() {
        int[] order = RenderStages.order();
        Set<Integer> seen = new HashSet<>();
        for (int stage : order) {
            assertTrue(RenderStages.isKnown(stage), "order names an unknown stage: " + stage);
            assertTrue(seen.add(stage), "order names a stage twice: " + RenderStages.name(stage));
        }
        // UNKNOWN is not a stage a frame draws, so it is the only one allowed to be absent.
        assertEquals(RenderStages.count() - 1, order.length);
    }

    @Test
    void theOrderMatchesHowTheGameDraws() {
        int[] order = RenderStages.order();
        assertTrue(indexOf(order, RenderStages.SKY) < indexOf(order, RenderStages.TERRAIN_SOLID));
        assertTrue(indexOf(order, RenderStages.TERRAIN_SOLID) < indexOf(order, RenderStages.TERRAIN_CUTOUT_MIPPED));
        assertTrue(indexOf(order, RenderStages.TERRAIN_CUTOUT_MIPPED) < indexOf(order, RenderStages.TERRAIN_CUTOUT));
        // Translucent terrain comes after the solid layers and after the weather that draws into it.
        assertTrue(indexOf(order, RenderStages.TERRAIN_CUTOUT) < indexOf(order, RenderStages.WEATHER));
        assertTrue(indexOf(order, RenderStages.WEATHER) < indexOf(order, RenderStages.TERRAIN_TRANSLUCENT));
        assertTrue(indexOf(order, RenderStages.TERRAIN_TRANSLUCENT) < indexOf(order, RenderStages.HAND));
        assertTrue(indexOf(order, RenderStages.HAND) < indexOf(order, RenderStages.GUI));
    }

    @Test
    void unknownIsNotAStage() {
        assertFalse(RenderStages.isKnown(RenderStages.UNKNOWN));
        assertFalse(RenderStages.isKnown(-1));
        assertFalse(RenderStages.isKnown(RenderStages.count()));
        assertTrue(RenderStages.isKnown(RenderStages.TERRAIN_SOLID));
    }

    private static int indexOf(int[] order, int stage) {
        for (int i = 0; i < order.length; i++) {
            if (order[i] == stage) {
                return i;
            }
        }
        throw new AssertionError("stage not in order: " + RenderStages.name(stage));
    }
}
