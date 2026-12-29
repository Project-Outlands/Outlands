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
    void stageIdsStayStableWhileDrawOrderIsSeparate() {
        assertEquals(8, RenderStages.WEATHER);
        assertEquals(9, RenderStages.TERRAIN_TRANSLUCENT);
        assertEquals(10, RenderStages.PARTICLES);
        assertEquals(11, RenderStages.HAND);
        assertEquals(12, RenderStages.BLOCK_HIGHLIGHT);
        assertEquals(13, RenderStages.GUI);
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
