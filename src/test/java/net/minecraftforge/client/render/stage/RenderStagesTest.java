package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
