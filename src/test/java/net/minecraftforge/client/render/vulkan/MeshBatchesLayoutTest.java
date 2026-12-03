package net.minecraftforge.client.render.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where a layer's commands sit in the ring.
 *
 * <p><b>What broke here.</b> Three pieces touch this layout - the writer that produces a layer's commands, the rebuild
 * path that copies them into a slot, and the second cache tier that copies them from staging. Each computed its offset
 * itself, and the rebuild path subtracted the layer's base first while the writer had stored them at their absolute
 * position: a rebuild of any layer above zero therefore copied layer zero's commands into it, and the frames that took
 * that path drew one layer's geometry in another's place. They now share {@link MeshBatches#ringPosition} and one copy
 * function, so the layout is stated once - and this pins the statement.</p>
 */
class MeshBatchesLayoutTest {

    @Test
    void aLayerOwnsOneContiguousRunOfTheRing() {
        // The tier-2 copy depends on this: a layer's commands start at its base and run unbroken, which is what lets
        // one copy of `total` entries stand for every batch the writer produced.
        int layer = 3;
        int base = layer * MeshBatches.LAYER_CAPACITY;
        for (int drawn = 0; drawn < 5; drawn++) {
            assertEquals(base + drawn, MeshBatches.ringPosition(layer, drawn),
                    "command n of a layer sits at its base plus n");
        }
        assertTrue(MeshBatches.ringPosition(1, 0) > 0, "and a layer above zero does not start at zero");
    }
}
