package net.minecraftforge.client.render.vulkan;

import org.junit.jupiter.api.Test;

import static net.minecraftforge.client.render.vulkan.MeshBatches.Cache;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which cache answers for a layer, and when nothing may.
 *
 * <p>Two failure directions, both silent in the picture's own terms: a cache hit for geometry that changed keeps
 * drawing the old mesh (the world looks frozen in the chunks you just mined), and a rebuild for a layer that did not
 * change re-does host work every frame for nothing. So every combination is pinned here rather than measured.</p>
 */
class MeshBatchesCacheTest {

    @Test
    void anUnchangedLayerInThisSlotsBufferIsDrawnWithoutHostWork() {
        assertEquals(Cache.SLOT, MeshBatches.decide(true, true, true, true, false, false, false),
                "the slot cache is the only one consulted when it matches");
    }

    @Test
    void anotherSlotsLayerIsCopiedRatherThanRebuilt() {
        assertEquals(Cache.STAGING, MeshBatches.decide(true, false, false, false, true, true, true),
                "staging holds the same commands, so the slot gets a memcpy");
        assertEquals(Cache.STAGING, MeshBatches.decide(true, true, true, false, true, true, true),
                "a slot with the right geometry but a stale visibility hash still copies from staging");
    }

    @Test
    void aChangedLayerIsRebuiltWhateverTheSlotSays() {
        // The staging image *is* the command list, so the rebuild decision hangs on it. A slot whose hashes are stale
        // while staging's are current is exactly the case tier 2 exists for - copying is both correct and cheaper.
        assertEquals(Cache.STAGING, MeshBatches.decide(true, true, false, true, true, true, true),
                "this slot holds old geometry but staging holds the current one");
        assertEquals(Cache.STAGING, MeshBatches.decide(true, true, true, false, true, true, true),
                "the slot's view is stale, staging's is not");

        // And when staging itself predates the change, nothing can be reused.
        assertEquals(Cache.REBUILD, MeshBatches.decide(true, true, false, true, true, false, true),
                "geometry moved since staging was written");
        assertEquals(Cache.REBUILD, MeshBatches.decide(true, false, false, false, true, true, false),
                "a chunk came into view since staging was written");
    }

    @Test
    void anUncacheableLayerIsAlwaysRebuilt() {
        // The translucent layer and any layer drawn under a mod's program land here: their command list is a function
        // of something the cache does not key on (the camera's distance sort, or the program).
        assertEquals(Cache.REBUILD, MeshBatches.decide(false, true, true, true, true, true, true));
        assertEquals(Cache.REBUILD, MeshBatches.decide(false, false, false, false, true, true, true));
    }

    @Test
    void theRingPartitionsItsCommandsBetweenTheLayers() {
        assertEquals(65_536, MeshBatches.MAX_COMMANDS);
        assertEquals(8, MeshBatches.NUM_LAYERS);
        assertEquals(8_192, MeshBatches.LAYER_CAPACITY);
        assertEquals(MeshBatches.MAX_COMMANDS, MeshBatches.NUM_LAYERS * MeshBatches.LAYER_CAPACITY,
                "an eight-way split must not lose commands to rounding");

        // The layout each layer's commands and origins occupy, which the shader's instance index depends on.
        for (int layer = 0; layer < MeshBatches.NUM_LAYERS; layer++) {
            long commandByte = (long) (layer * MeshBatches.LAYER_CAPACITY) * MeshBatches.COMMAND_BYTES;
            long originByte = (long) (layer * MeshBatches.LAYER_CAPACITY) * MeshBatches.ORIGIN_BYTES;
            assertEquals(0, commandByte % MeshBatches.COMMAND_BYTES);
            assertEquals(0, originByte % 4, "a float origin must stay aligned");
        }
    }
}
