package net.minecraftforge.client.render.stage;

import java.util.ArrayList;
import java.util.List;

/**
 * Logical gaps crossed by stage transitions in a frame. A gap fires on the first advance to the next
 * ordered stage or a later one, not on exit from the preceding stage. Missing stages therefore do not
 * lose their gaps; {@link Cursor#finish()} crosses any remaining gaps before the final framebuffer blit.
 * Repeated stages, including a return to an enclosing stage or a second world pass, do not re-fire gaps.
 *
 * <p>Clouds are attributed but have no fixed position: the camera height selects a call before the opaque
 * terrain or one after the translucent terrain and second entities pass. Neither clouds nor unattributed
 * work advance the cursor. Thus {@code after:sky} and {@code before:terrain_solid} are the same gap,
 * normally crossed on entry to solid terrain, not on entry to early clouds.</p>
 *
 * <p>{@code after:entities} normally fires on entry to the first nested block-entity batch;
 * {@code after:block_entities} waits for the next ordered stage. Neither waits for the second entities
 * pass. HUD, screen and toast draws may each enter GUI: {@code before:gui} is its first crossing, and
 * {@code after:gui} and {@code before:present} are the same final gap, not an exit from a GUI draw.</p>
 */
public final class FrameBoundaries {

    /** The prefix naming the gap before a stage. */
    public static final String BEFORE = "before:";

    /** The prefix naming the gap after a stage. */
    public static final String AFTER = "after:";

    /** The one anchor that is not a stage: the end of the frame, before the image is presented. */
    public static final String PRESENT = "present";

    private static final int[] ORDER = java.util.Arrays.stream(RenderStages.order())
            .filter(stage -> stage != RenderStages.CLOUDS).toArray();

    private FrameBoundaries() {
    }

    /** How many gaps a frame has: one before each ordered stage, and one after the last. */
    public static int gapCount() {
        return ORDER.length + 1;
    }

    /**
     * The gap an anchor names. Only ordered stages have before and after names; the end of the frame is
     * {@code before:present} (also {@code after:gui}). There is no crossing after presentation.
     */
    public static int gapOf(String anchor) {
        if (anchor == null) {
            throw new IllegalArgumentException("an anchor name is null");
        }
        if (anchor.equals(BEFORE + PRESENT)) {
            return ORDER.length;
        }
        if (anchor.equals(AFTER + PRESENT)) {
            throw new IllegalArgumentException("there is no after:present boundary; use before:present to run"
                    + " before the final framebuffer blit");
        }
        String prefix = anchor.startsWith(BEFORE) ? BEFORE : anchor.startsWith(AFTER) ? AFTER : null;
        if (prefix == null) {
            throw new IllegalArgumentException("the anchor '" + anchor + "' does not say which side of a stage it"
                    + " means: write " + BEFORE + "<stage> or " + AFTER + "<stage>, or " + BEFORE + PRESENT
                    + " for the end of the frame");
        }
        String name = anchor.substring(prefix.length());
        if (RenderStages.name(RenderStages.CLOUDS).equals(name)) {
            throw new IllegalArgumentException("the anchor '" + anchor + "' is ambiguous: clouds may draw before"
                    + " opaque terrain or after translucent terrain; choose a fixed boundary such as"
                    + " before:terrain_solid or before:hand");
        }
        for (int i = 0; i < ORDER.length; i++) {
            if (RenderStages.name(ORDER[i]).equals(name)) {
                return prefix.equals(BEFORE) ? i : i + 1;
            }
        }
        throw new IllegalArgumentException("the anchor '" + anchor + "' names the stage '" + name + "', and there is"
                + " no such stage: " + stageNames());
    }

    /** The stage names an anchor may use, for a message that has to be actionable. */
    public static String stageNames() {
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < ORDER.length; i++) {
            if (i > 0) {
                names.append(", ");
            }
            names.append(RenderStages.name(ORDER[i]));
        }
        return names.toString();
    }

    /** How many gaps one operation's stage crosses: the most a single step can ever be. */
    public static int maxCrossed() {
        return gapCount();
    }

    private static final int[] NONE = new int[0];

    /**
     * One frame's worth of crossings.
     *
     * <p>Not thread-safe. Reset before reusing for another frame.</p>
     */
    public static final class Cursor {

        // Every crossing consumes a contiguous prefix. Returning to an enclosing or repeated stage never
        // moves the high-water mark back, so no fired bitset or replay-time deduplication is needed.
        private int position = -1;

        /** Forgets the frame. */
        public void reset() {
            position = -1;
        }

        /**
         * The gaps this stage crosses, in ascending order, each at most once per frame.
         *
         * <p>A fresh array, so a caller may keep it; empty when nothing was crossed.</p>
         */
        public int[] advance(int stage) {
            return through(orderedIndex(stage));
        }

        /** Would entering this stage cross a new gap? Does not fire it (notably when refusing reentrant replay). */
        public boolean wouldAdvance(int stage) {
            return orderedIndex(stage) > position;
        }

        private static int orderedIndex(int stage) {
            if (stage == RenderStages.UNKNOWN || stage == RenderStages.CLOUDS) return -1;
            int at = indexOf(stage);
            if (at < 0) throw new IllegalArgumentException("the stage " + stage + " is not one RenderStages defines");
            return at;
        }

        /** The gaps the frame never reached, in ascending order: it is over, and every anchor has to have run. */
        public int[] finish() {
            return through(gapCount() - 1);
        }

        private int[] through(int at) {
            if (at <= position) return NONE;
            int[] crossed = new int[at - position];
            for (int i = 0; i < crossed.length; i++) crossed[i] = ++position;
            return crossed;
        }

        /** Whether the frame's final (before:present) gap has fired. */
        public boolean finished() {
            return position == gapCount() - 1;
        }

        /** Whether a gap has fired this frame. */
        public boolean hasFired(int gap) {
            return java.util.Objects.checkIndex(gap, gapCount()) <= position;
        }

        /**
         * The furthest gap crossed in this frame, -1 before the first, and the last gap after {@link #finish()}.
         */
        public int position() {
            return position;
        }
    }

    private static int indexOf(int stage) {
        for (int i = 0; i < ORDER.length; i++) {
            if (ORDER[i] == stage) {
                return i;
            }
        }
        return -1;
    }

    /** The gaps, in order, as a list - for a caller that wants to print them. */
    public static List<String> describe() {
        List<String> gaps = new ArrayList<>(gapCount());
        for (int gap = 0; gap < gapCount(); gap++) {
            String before = gap < ORDER.length ? BEFORE + RenderStages.name(ORDER[gap]) : BEFORE + PRESENT;
            String after = gap > 0 ? AFTER + RenderStages.name(ORDER[gap - 1]) : "the start of the frame";
            gaps.add(gap + ": " + after + " / " + before);
        }
        return gaps;
    }
}
