package net.minecraftforge.client.render.vulkan;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The barriers a sequence of uses of one resource needs, derived rather than hand-written.
 *
 * <p><b>Why this is a fold and not a graph.</b> A render graph earns its keep by reordering, by culling nodes nothing
 * reads, and by aliasing transient memory - and every one of those needs a scheduler that is free to choose an order.
 * Here the order is not free: it is the order the game drew in, recorded in {@code FrameDraws}, and the compatibility
 * lane's sequence has been measured. So the only thing a graph would contribute is the dependency derivation, and that
 * part needs no graph: given the sequence and the accesses, "which barrier belongs between these two uses" is a fold
 * over the list. A graph would be this derivation with a topological sort on top, and the sort would be the identity.</p>
 *
 * <p><b>What makes this usable where the current code is not.</b> The place that synchronised API compute work by hand
 * put {@code ALL_COMMANDS}/{@code MEMORY_WRITE} on both sides of a dispatch. That is correct and costs a full pipeline
 * flush; it is also a statement that the caller does not know what is being synchronised. This knows: a storage buffer
 * declares its {@code Access}, an indirect draw reads its command buffer at one stage, and a dispatch reads and writes
 * at another.</p>
 *
 * <p><b>Read and write are separate masks, not "access is nonzero".</b> That distinction was the first thing the tests
 * found: an indirect-command read is a nonzero access bit, so inferring "this use writes" from a nonzero access makes
 * the second read of a command buffer look like a write and emit a barrier for nothing. What a barrier needs is the
 * write that has to be made visible ({@code srcAccess}) and the accesses the reader performs ({@code dstAccess}), and
 * those are two different questions about the same use.</p>
 *
 * <p><b>What it does not cover, and why that is not a hole.</b> A resource the tracker has no record of is treated as
 * "written by something at an unknown stage", which produces the conservative barrier - the same one the hand-written
 * code emitted. API storage buffers are reachable only through the API (the game addresses textures by GL name and has
 * no way to name a buffer the API created), so the first use in a frame is conservative and every use after it is
 * precise. Image layouts are <i>not</i> derived here: their state machine lives in the render targets, is shared with
 * the compatibility lane, and already names precise stages. A second opinion on layouts is how a pipeline ends up with
 * two sources of truth about one image.</p>
 */
final class BarrierPlan {

    /** The conservative barrier: everything before, made visible to this use. What the hand-written code emits. */
    private static final long ANY_STAGE = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
    private static final long ANY_WRITE = org.lwjgl.vulkan.VK13.VK_ACCESS_2_MEMORY_WRITE_BIT;

    private BarrierPlan() {
    }

    /**
     * One use of one resource by one command.
     *
     * @param resource  the buffer handle, which is what identifies the resource
     * @param stage     the Vulkan pipeline stage that does the reading or writing
     * @param readAccess  the access bits this use reads with; zero when it only writes
     * @param writeAccess the access bits this use writes with; zero when it only reads - and that zero is what tells a
     *                    following use there is nothing to wait for beyond the order
     */
    record Use(long resource, long stage, long readAccess, long writeAccess) {

        static Use read(long resource, long stage, long access) {
            return new Use(resource, stage, access, 0L);
        }

        static Use write(long resource, long stage, long access) {
            return new Use(resource, stage, 0L, access);
        }

        boolean writes() {
            return writeAccess != 0L;
        }

        /** Everything this use touches, which is what a barrier names as its destination. */
        long accessMask() {
            return readAccess | writeAccess;
        }
    }

    /**
     * One barrier that has to precede a use.
     *
     * <p>The source is the last write, plus every stage that has read since it: the write has to be made visible to
     * whatever reads next, and whatever read has to have finished before a following write overwrites its input.</p>
     */
    record Barrier(long resource, long srcStage, long srcAccess, long dstStage, long dstAccess) {}

    /**
     * The barriers for one resource, in the order they are needed.
     *
     * <p>One tracker per resource, used incrementally by the frame's replay. The same class answers {@link #plan} so
     * that the thing the tests assert and the thing the frame emits are one implementation.</p>
     */
    static final class Tracker {

        private final long resource;
        /** The most recent write, or {@code null} when nothing has been written since the frame's start. */
        private @Nullable Use lastWrite;
        /** The stages that have read since {@link #lastWrite}, which is what a following write has to wait for. */
        private long readStages;
        /** Whether anything is known about the current contents at all. */
        private boolean known;

        Tracker(long resource) {
            this.resource = resource;
        }

        /**
         * The barrier that has to precede {@code next}, or {@code null} when there is none.
         *
         * <p>Updates the record, so calls have to happen in the order the commands will be recorded.</p>
         */
        @Nullable Barrier before(Use next) {
            Barrier barrier = barrierFor(next);
            if (next.writes()) {
                lastWrite = next;
                readStages = 0L;
            } else {
                readStages |= next.stage();
            }
            known = true;
            return barrier;
        }

        private @Nullable Barrier barrierFor(Use next) {
            if (!known) {
                // Nothing known about what produced the current contents, which is not the same as "nothing wrote
                // it": the upload path, a previous frame, or an op outside this lane could all have. So the barrier
                // says "everything before, visible to this", which is correct whatever the truth is. The record then
                // pretends the unknown writer was at every stage, so a later use at a stage this one did not cover
                // still gets its barrier - and a later use at a stage this one did cover does not.
                if (!next.writes()) {
                    lastWrite = Use.write(resource, ANY_STAGE, ANY_WRITE);
                }
                return new Barrier(resource, ANY_STAGE, ANY_WRITE, next.stage(), next.accessMask());
            }
            if (!next.writes()) {
                // A read: it needs the last write made visible, unless that write was already made visible to this
                // stage - which is what a repeat read at the same stage amounts to, and why a hundred draws reading
                // one buffer do not cost a hundred barriers.
                if (lastWrite == null) {
                    return null;
                }
                if ((readStages & next.stage()) == next.stage()) {
                    return null;
                }
                return new Barrier(resource, lastWrite.stage(), lastWrite.writeAccess(), next.stage(),
                        next.accessMask());
            }
            // A write: it has to wait for the last write, and for whatever has read since it. Both are in the source,
            // because they are two different requirements of one barrier - the write is what gets made available, the
            // reads are what has to have finished. A first use is never reached here: an unknown one is recorded as an
            // unknown write, so by the time a real write arrives there is always something to name.
            return new Barrier(resource, lastWrite.stage() | readStages, lastWrite.writeAccess(), next.stage(),
                    next.accessMask());
        }
    }

    /**
     * Every barrier an ordered sequence of uses of one resource needs, in order.
     *
     * <p>The list shape is what makes the derivation assertable: a test says "these uses need these barriers, with
     * these stage masks", and no GPU is involved.</p>
     */
    static List<Barrier> plan(long resource, List<Use> uses) {
        Tracker tracker = new Tracker(resource);
        List<Barrier> barriers = new ArrayList<>();
        for (Use use : uses) {
            Barrier barrier = tracker.before(use);
            if (barrier != null) {
                barriers.add(barrier);
            }
        }
        return barriers;
    }
}
