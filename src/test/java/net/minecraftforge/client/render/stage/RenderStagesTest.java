package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RenderStagesTest {

    @AfterEach
    void clearListener() {
        RenderStages.listener(null);
        RenderStages.reset();
    }

    @Test
    void listenerSeesNestedTransitionsAndTheRestoredStage() {
        List<Integer> seen = new ArrayList<>();
        RenderStages.listener(seen::add);

        RenderStages.enter(RenderStages.ENTITIES);
        RenderStages.enter(RenderStages.BLOCK_ENTITIES);
        RenderStages.exit();
        RenderStages.exit();

        assertEquals(List.of(RenderStages.ENTITIES, RenderStages.BLOCK_ENTITIES,
                RenderStages.ENTITIES, RenderStages.UNKNOWN), seen);
    }
    @Test
    void failedEnterRestoresEnclosingStageWithoutNotifyingAgain() {
        RenderStages.enter(RenderStages.ENTITIES);
        AssertionError failure = new AssertionError("listener failed");
        List<Integer> seen = new ArrayList<>();
        RenderStages.listener(stage -> {
            seen.add(RenderStages.current());
            throw failure;
        });

        assertSame(failure, assertThrows(AssertionError.class, () -> RenderStages.enter(RenderStages.BLOCK_ENTITIES)));
        assertEquals(List.of(RenderStages.BLOCK_ENTITIES), seen);
        assertEquals(RenderStages.ENTITIES, RenderStages.current());
        RenderStages.listener(null);
        RenderStages.exit();
        assertEquals(RenderStages.UNKNOWN, RenderStages.current());
    }
}
