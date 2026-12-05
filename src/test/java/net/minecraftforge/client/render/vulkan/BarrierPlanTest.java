package net.minecraftforge.client.render.vulkan;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_MEMORY_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT;

/**
 * The barriers a sequence of uses of one buffer needs, as a list.
 *
 * <p><b>Why this can be asserted without a device.</b> The derivation is arithmetic on stage and access bits: given
 * what read and what wrote, "which barrier belongs between these two uses" is a question about the sequence, not about
 * a GPU. That is the whole value of writing it this way - the alternative, which the code had, is a pair of
 * {@code ALL_COMMANDS} barriers around every dispatch, whose correctness can only be observed as "the picture happens
 * to be right", and whose cost is a full pipeline flush.</p>
 *
 * <p><b>What the tests are pinning.</b> Three shapes that a hand-written barrier cannot distinguish and that a wrong
 * derivation gets wrong in a way no picture shows:</p>
 * <ol>
 *   <li>the first use of a buffer in a frame is conservative, because nothing is known about what produced its
 *       contents - the frame's own upload path, a previous frame, or a command outside this lane;</li>
 *   <li>a write then a read at a stage that has not seen it yet gets a barrier, but the <i>second</i> read at that
 *       same stage does not: the data was already made visible to that stage;</li>
 *   <li>a read then a write gets an execution-only barrier - nothing is made visible, because a read writes
 *       nothing.</li>
 * </ol>
 */
class BarrierPlanTest {

    private static final long BUFFER = 0xC0FFEEL;

    private static BarrierPlan.Use computeRead() {
        return BarrierPlan.Use.read(BUFFER, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_READ_BIT);
    }

    private static BarrierPlan.Use computeWrite() {
        return BarrierPlan.Use.write(BUFFER, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_WRITE_BIT);
    }

    private static BarrierPlan.Use computeReadWrite() {
        return new BarrierPlan.Use(BUFFER, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK_ACCESS_2_SHADER_READ_BIT, VK_ACCESS_2_SHADER_WRITE_BIT);
    }

    private static BarrierPlan.Use indirectRead() {
        return BarrierPlan.Use.read(BUFFER, VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT,
                VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
    }

    @Test
    void theFirstUseOfAFrameIsConservative() {
        // Nothing is known about the contents, so the barrier names everything as the source. This is what the
        // hand-written code emitted, and it is the honest answer to "something wrote this and you do not know what".
        BarrierPlan.Barrier barrier = new BarrierPlan.Tracker(BUFFER).before(computeRead());

        assertNotNull(barrier, "an unknown previous use needs a barrier");
        assertEquals(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, barrier.srcStage(), "every stage may be the source");
        assertEquals(VK_ACCESS_2_MEMORY_WRITE_BIT, barrier.srcAccess(), "any write may be");
        assertEquals(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, barrier.dstStage(), "and this is where it is read");
    }

    @Test
    void aComputeWriteReachesTheIndirectStageOnceAndNotTwice() {
        // Compute writes a draw's parameters, the draw reads them. This is the shape the API exists for - a GPU that
        // decides its own draw parameters - and the barrier is the whole of the synchronisation between the two.
        BarrierPlan.Tracker tracker = new BarrierPlan.Tracker(BUFFER);
        tracker.before(computeWrite());
        BarrierPlan.Barrier barrier = tracker.before(indirectRead());

        assertNotNull(barrier, "a write followed by a read at another stage is a hazard");
        assertEquals(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, barrier.srcStage());
        assertEquals(VK_ACCESS_2_SHADER_WRITE_BIT, barrier.srcAccess());
        assertEquals(VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, barrier.dstStage());
        assertEquals(VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT, barrier.dstAccess());

        assertNull(tracker.before(indirectRead()),
                "a second read at the same stage: the write was already made visible to it");
    }

    @Test
    void aSecondReadAtANewStageStillNeedsItsOwnBarrier() {
        // One compute write, read from two different stages. The second read is at a stage the first barrier did not
        // name, so it needs its own - this is the case a naive "remember the last use" loses.
        BarrierPlan.Tracker tracker = new BarrierPlan.Tracker(BUFFER);
        tracker.before(computeWrite());
        assertNotNull(tracker.before(indirectRead()), "the indirect stage has not seen the write");

        BarrierPlan.Barrier later = tracker.before(computeRead());
        assertNotNull(later, "the compute stage has not seen it either");
        assertEquals(VK_ACCESS_2_SHADER_WRITE_BIT, later.srcAccess(),
                "and the source is still the write, not the intervening read");
        assertEquals(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, later.dstStage());
    }

    @Test
    void aWriteAfterAReadWaitsForTheReaderToo() {
        // Compute writes, the indirect stage reads, compute writes again. The second write has to wait for the reader
        // as well as for the first write: a barrier that named only the first write would leave the read free to
        // observe the overwrite.
        BarrierPlan.Tracker tracker = new BarrierPlan.Tracker(BUFFER);
        tracker.before(computeWrite());
        tracker.before(indirectRead());
        BarrierPlan.Barrier barrier = tracker.before(computeWrite());

        assertNotNull(barrier, "a read followed by a write is a hazard for the order");
        assertEquals(VK_ACCESS_2_SHADER_WRITE_BIT, barrier.srcAccess(), "the first write is what gets made available");
        assertEquals(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT,
                barrier.srcStage(), "and the reader is in the source, so it has to have finished");
        assertEquals(VK_ACCESS_2_SHADER_WRITE_BIT, barrier.dstAccess());
    }

    @Test
    void twoReadsAtTheSameStageCostNothing() {
        // The case worth being cheap: a mod draws a hundred times through one storage buffer. One barrier, not a
        // hundred - which is what the hand-written version emitted.
        BarrierPlan.Tracker tracker = new BarrierPlan.Tracker(BUFFER);
        tracker.before(computeRead());
        for (int i = 0; i < 100; i++) {
            assertNull(tracker.before(computeRead()), "read " + i + " is not a hazard");
        }
    }

    @Test
    void aWriteAfterAWriteIsAHazardEvenAtTheSameStage() {
        // Two dispatches writing the same buffer: the second's read-modify-write has to see the first's result.
        BarrierPlan.Tracker tracker = new BarrierPlan.Tracker(BUFFER);
        tracker.before(computeWrite());
        BarrierPlan.Barrier barrier = tracker.before(computeReadWrite());
        assertNotNull(barrier, "write after write has to be ordered");
        assertEquals(VK_ACCESS_2_SHADER_WRITE_BIT, barrier.srcAccess());
    }

    @Test
    void thePlanIsTheSameFoldInBothEntryPoints() {
        // The list form is what the tests read and the tracker is what the frame uses. If they could disagree, the
        // tests would be pinning something the frame does not run.
        List<BarrierPlan.Use> uses = List.of(computeWrite(), indirectRead(), indirectRead(), computeRead());
        List<BarrierPlan.Barrier> planned = BarrierPlan.plan(BUFFER, uses);

        List<BarrierPlan.Barrier> stepped = new java.util.ArrayList<>();
        BarrierPlan.Tracker tracker = new BarrierPlan.Tracker(BUFFER);
        for (BarrierPlan.Use use : uses) {
            BarrierPlan.Barrier barrier = tracker.before(use);
            if (barrier != null) {
                stepped.add(barrier);
            }
        }
        assertEquals(stepped, planned, "the fold and the incremental tracker produce one answer");
        assertEquals(3, planned.size(),
                "the unknown first use, the write reaching the indirect stage, and the write reaching compute");
    }

    @Test
    void anUnknownFirstReadStillCoversLaterStages() {
        // The unknown barrier made everything visible to the stage that read first - and to that stage only. A later
        // read at another stage has to wait as well, even though the first use was a read and not a write. Treating
        // "unknown" as "nothing was written" would leave it out.
        BarrierPlan.Tracker tracker = new BarrierPlan.Tracker(BUFFER);
        tracker.before(computeRead());
        BarrierPlan.Barrier later = tracker.before(indirectRead());
        assertNotNull(later, "a different stage has not seen whatever wrote the buffer");
        assertEquals(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, later.srcStage(), "still unknown, still everything");
    }
}
