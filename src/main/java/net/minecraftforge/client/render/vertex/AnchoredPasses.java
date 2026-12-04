package net.minecraftforge.client.render.vertex;

import net.minecraftforge.client.render.stage.FrameBoundaries;

import java.util.ArrayList;
import java.util.List;

/**
 * The passes a mod anchored to a position in the frame, and where they go when the frame is replayed.
 *
 * <p><b>Why these are not in the frame's list.</b> An anchored pass is recorded at the moment the mod calls it, but
 * it runs at a position the frame reaches later - possibly before the call, possibly after it. Putting its operations
 * into the list at call time would be the bug the deleted graph had: everything it recorded replayed where it was
 * called, not where it asked to be. So an anchored pass records into a bundle here, and the bundle is spliced into
 * the frame's list at the position {@link FrameBoundaries} derives.</p>
 *
 * <p><b>Why the splice happens after the frame is drained and before it is replayed.</b> The list is built while the
 * game runs and is replayed afterwards; the positions are derived from the finished list. Splicing between the two
 * leaves the replay itself untouched, which matters because the order the replay sees is the order this renderer
 * was measured in.</p>
 *
 * <p><b>A bundle belongs to one frame.</b> Bundles are dropped when their frame is spliced, and recording into a
 * bundle whose frame is over is refused by name: a pass held across frames would otherwise be drawn one frame late,
 * which is a wrong picture rather than an error.</p>
 */
public final class AnchoredPasses {

    /**
     * What one anchored pass recorded: the target it draws into, if any, and its operations.
     *
     * <p>The target's switch and the clears are not stored as operations. They are emitted when the bundle is
     * spliced, because what the pass has to switch <i>back</i> to is the target the frame was drawing into at that
     * position - which is not known until the position is.</p>
     */
    public static final class Bundle {

        private final List<FrameDraws.Operation> ops = new ArrayList<>(4);
        private final List<FrameDraws.Operation> head = new ArrayList<>(2);
        private final long frame;
        private final int target;
        private final int width;
        private final int height;
        private boolean closed;

        private Bundle(long frame, int target, int width, int height) {
            this.frame = frame;
            this.target = target;
            this.width = width;
            this.height = height;
        }

        /** Whether this pass draws into a target of its own rather than wherever the frame is. */
        public boolean hasTarget() {
            return target != 0;
        }

        /** Whether the mod closed the pass. An unclosed pass leaves its target bound, as an unclosed pass always has. */
        public boolean closed() {
            return closed;
        }

        /** The frame this bundle belongs to. Recording into it after that frame was spliced is refused. */
        public long frame() {
            return frame;
        }

        /** The operations recorded so far, in the order they were recorded. */
        public List<FrameDraws.Operation> ops() {
            return ops;
        }

        /** The operations that belong before the draws: a target's clears, in the order the pass declared them. */
        public List<FrameDraws.Operation> head() {
            return head;
        }

        /** Marks the pass closed. */
        public void close() {
            closed = true;
        }

        /**
         * What this bundle contributes at its position: its target's switch, its clears, its operations, and the
         * switch back.
         *
         * @param targetAtPosition the target the frame's operations before this position draw into, which is what a
         *                         pass with a target of its own has to switch back to
         */
        public List<FrameDraws.Operation> emit(int targetAtPosition) {
            List<FrameDraws.Operation> out = new ArrayList<>(ops.size() + head.size() + 2);
            if (hasTarget()) {
                out.add(new FrameDraws.TargetBind(target, width, height, false));
            }
            out.addAll(head);
            out.addAll(ops);
            if (hasTarget() && closed) {
                out.add(new FrameDraws.TargetBind(targetAtPosition, 0, 0, false));
            }
            return out;
        }
    }

    private final List<Bundle>[] byGap;
    private long frame;

    @SuppressWarnings("unchecked")
    public AnchoredPasses() {
        byGap = new List[FrameBoundaries.gapCount()];
    }

    /** The frame a new bundle belongs to. */
    public long frame() {
        return frame;
    }

    /**
     * A bundle for a pass anchored at this gap, drawing into this target.
     *
     * @param target the target's texture handle, or {@code 0} for wherever the frame is
     */
    public Bundle open(int gap, int target, int width, int height) {
        checkGap(gap);
        Bundle bundle = new Bundle(frame, target, width, height);
        if (byGap[gap] == null) {
            byGap[gap] = new ArrayList<>(2);
        }
        byGap[gap].add(bundle);
        return bundle;
    }

    /** The bundles waiting at this gap, in the order they were opened. */
    public List<Bundle> at(int gap) {
        checkGap(gap);
        List<Bundle> bundles = byGap[gap];
        return bundles == null ? List.of() : bundles;
    }

    /** Whether anything at all is waiting. The splice is skipped entirely when nothing is. */
    public boolean isEmpty() {
        for (List<Bundle> bundles : byGap) {
            if (bundles != null && !bundles.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Inserts every waiting bundle into the frame's list, at the first position the frame reaches its gap.
     *
     * <p>Positions are derived from the stages the list's operations carry, so a gap whose stage produced nothing
     * lands at the next stage that did - and a gap nothing reaches lands at the end of the frame. Several gaps can
     * land on one position; they are inserted in ascending order, which is the order the frame's stages are in.</p>
     *
     * <p>Called once per frame, after the list is drained and before it is replayed. Every bundle is dropped
     * afterwards, so nothing is drawn twice.</p>
     */
    public void splice(List<FrameDraws.Operation> ops) {
        if (isEmpty()) {
            return;
        }
        FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
        List<int[]> insertions = new ArrayList<>(4);
        int target = 0;
        for (int i = 0; i < ops.size(); i++) {
            FrameDraws.Operation op = ops.get(i);
            for (int gap : cursor.advance(op.stage())) {
                if (!at(gap).isEmpty()) {
                    insertions.add(new int[] {i, gap, target});
                }
            }
            if (op instanceof FrameDraws.TargetBind bind) {
                // After the crossings, because a target switch is not a position: what the operations before this
                // one drew into is what a bundle spliced here has to switch back to.
                target = bind.target();
            }
        }
        int end = ops.size();
        for (int gap : cursor.finish()) {
            if (!at(gap).isEmpty()) {
                insertions.add(new int[] {end, gap, target});
            }
        }
        // From the last insertion backwards, so an earlier index still means what it meant when it was collected.
        for (int k = insertions.size() - 1; k >= 0; k--) {
            int[] insertion = insertions.get(k);
            ops.addAll(insertion[0], emit(insertion[1], insertion[2]));
        }
        drop();
        frame++;
    }

    /** Forgets every bundle. The next frame starts with nothing waiting. */
    public void drop() {
        for (int gap = 0; gap < byGap.length; gap++) {
            if (byGap[gap] != null) {
                byGap[gap].clear();
            }
        }
    }

    private List<FrameDraws.Operation> emit(int gap, int targetAtPosition) {
        List<Bundle> bundles = at(gap);
        if (bundles.size() == 1) {
            return bundles.get(0).emit(targetAtPosition);
        }
        List<FrameDraws.Operation> out = new ArrayList<>();
        for (Bundle bundle : bundles) {
            out.addAll(bundle.emit(targetAtPosition));
        }
        return out;
    }

    private static void checkGap(int gap) {
        if (gap < 0 || gap >= FrameBoundaries.gapCount()) {
            throw new IllegalArgumentException("the gap " + gap + " is not a position in a frame: there are "
                    + FrameBoundaries.gapCount());
        }
    }
}
