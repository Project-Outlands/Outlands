package net.minecraftforge.client.render.vulkan;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The draw order a terrain layer asks for is the draw order it gets, even when the arena spreads it over several slabs.
 *
 * <p><b>What went wrong without this.</b> A draw binds one vertex buffer, and the arena allocates chunk meshes into
 * slabs, so a layer whose slices live in two slabs cannot be one draw. The renderer resolved that by grouping: every
 * slab's slices first, then the next slab's. That is a permutation of the order it had just been given, and for the
 * translucent layer the permutation <i>is</i> the picture - the pass writes no depth, so whichever translucent surface
 * is drawn last covers the others. Sorted far-to-near, then reordered by slab, is sorted by nothing.</p>
 *
 * <p><b>Why it survived three rounds of measurement.</b> Every layer below this one was checked and found correct: the
 * game's chunk order, the game's per-chunk quad sort, and the set of chunks drawn all matched OpenGL. The order was
 * lost only at the last step, on the way out. A measurement of the data cannot find that; an assertion on the
 * transformation can, and this is it.</p>
 *
 * <p>What it pins: laid end to end, the runs reproduce the input, in order. Any grouping scheme that reorders - by
 * slab, by size, by anything - fails that in one line.</p>
 */
class DrawRunOrderTest {

    /** The positions covered by the runs, in the order the runs would submit them. */
    private static List<Integer> flatten(List<VulkanTerrainLayer.DrawRun> runs) {
        List<Integer> order = new ArrayList<>();
        for (VulkanTerrainLayer.DrawRun run : runs) {
            for (int i = run.from(); i < run.to(); i++) {
                order.add(i);
            }
        }
        return order;
    }

    private static List<Integer> sequence(int count) {
        List<Integer> expected = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            expected.add(i);
        }
        return expected;
    }

    @Test
    void alternatingSlabsKeepTheirOrder() {
        // The worst case, and the one that used to break: nothing is contiguous, so every slice is its own run. Grouping
        // by slab would produce 0,2,4,1,3,5 - a different picture wherever two translucent surfaces overlap.
        int[] slabs = {0, 1, 0, 1, 0, 1};
        List<VulkanTerrainLayer.DrawRun> runs = VulkanTerrainLayer.drawRuns(slabs, slabs.length);

        assertEquals(6, runs.size(), "one run per slice, because no two neighbours share a slab");
        assertEquals(sequence(6), flatten(runs), "and laid end to end they are the input, in order");
        for (int i = 0; i < runs.size(); i++) {
            assertEquals(slabs[i], runs.get(i).slab(), "run " + i + " declares the slab it reads");
        }
    }

    @Test
    void oneRunPerContiguousGroup() {
        // The common shape: allocation follows drop order, so the slices are contiguous per slab even when there are
        // several slabs. Two runs, not six.
        int[] slabs = {0, 0, 0, 1, 1, 1};
        List<VulkanTerrainLayer.DrawRun> runs = VulkanTerrainLayer.drawRuns(slabs, slabs.length);

        assertEquals(2, runs.size(), "two contiguous groups, two draws");
        assertEquals(0, runs.get(0).slab());
        assertEquals(1, runs.get(1).slab());
        assertEquals(sequence(6), flatten(runs));
    }

    @Test
    void aSingleSlabIsOneRun() {
        int[] slabs = {0, 0, 0, 0};
        List<VulkanTerrainLayer.DrawRun> runs = VulkanTerrainLayer.drawRuns(slabs, slabs.length);
        assertEquals(1, runs.size());
        assertEquals(4, runs.get(0).to(), "the run covers every entry");
    }

    @Test
    void noEntriesMeansNoDraws() {
        // An empty layer must not produce a zero-count draw: some drivers treat that as a validation error and every
        // one treats it as wasted work.
        assertTrue(VulkanTerrainLayer.drawRuns(new int[0], 0).isEmpty());
        assertTrue(VulkanTerrainLayer.drawRuns(new int[] {3, 3, 3}, 0).isEmpty(),
                "the count is what decides, not the array's length");
    }

    @Test
    void aReturningSlabStartsItsOwnRun() {
        // A slab can come back - the allocator hands out from the first slab with room, so a later chunk can land in an
        // earlier slab. That must be a new run rather than being folded in with the first one, or the order changes
        // again.
        int[] slabs = {1, 0, 1};
        List<VulkanTerrainLayer.DrawRun> runs = VulkanTerrainLayer.drawRuns(slabs, slabs.length);

        assertEquals(3, runs.size(), "1, then 0, then 1 again: three runs");
        assertEquals(List.of(1, 0, 1), List.of(runs.get(0).slab(), runs.get(1).slab(), runs.get(2).slab()));
        assertEquals(sequence(3), flatten(runs));
    }
}
