package net.minecraftforge.client.render.stage;

import java.util.ArrayList;
import java.util.List;

/**
 * Where in a frame an anchored pass runs, derived from the stages the frame's operations carry.
 *
 * <p><b>Why derived and not recorded.</b> Every operation in a frame's list already carries the stage its call site
 * was in ({@link RenderStages#current()} at record time). So the boundary between two stages is visible in the list
 * without anything being recorded for it: the previous operation's stage differs from this one's. A recorded marker
 * would need a line at every call site that ends a stage, and a call site that forgot its marker is an anchor that
 * never fires - silently.</p>
 *
 * <p><b>Gaps.</b> The frame is a sequence of stages in {@link RenderStages#order()}. A <i>gap</i> is a position
 * between two of them: gap 0 is before the first stage, gap {@code i} is after {@code order()[i - 1]} and before
 * {@code order()[i]}, and the last gap is after the last stage - which is where {@code before:present} lives. An
 * anchor names a gap: {@code before:X} is the gap before {@code X}, {@code after:X} the gap after it, so
 * {@code after:block_highlight} and {@code before:particles} are the same gap under two names.</p>
 *
 * <p><b>A gap fires when the cursor first crosses it</b>, which is the moment the next stage in
 * {@link RenderStages#order()} is entered - not when the stage before it is left. That is the same instant for every
 * stage pair except the ones that nest: {@code block_entities} is drawn inside the entities pass, so
 * {@code after:entities} (the gap before it) fires when the block-entity batch begins, after the ordinary entities and
 * before the tile entities, and {@code after:block_entities} is the position after the whole entities pass.</p>
 *
 * <p><b>Three rules that are easy to get wrong, and are the reason this is a class rather than a comparison.</b></p>
 *
 * <ol>
 *   <li><b>A stage that produced nothing still has a position.</b> A frame with no weather never carries a
 *       {@code weather} operation, so {@code after:weather} is never crossed on its own. The gap fires at the first
 *       crossing that reaches past it - the next stage that does appear - and a gap nothing reaches fires when the
 *       frame ends. So <b>every anchor fires exactly once per frame</b>, which is a promise a mod can rely on.</li>
 *   <li><b>A gap fires once.</b> Stages nest: a tile entity drawn during the entities pass may open a framebuffer and
 *       draw, and a mod's screen may be drawn from inside a renderer. When the stage goes backwards the cursor goes
 *       back with it and nothing fires; when it comes forward again the gaps it crosses have already fired, so an
 *       effect anchored after a stage does not run twice because a mod redrew that stage.</li>
 *   <li><b>An unattributed operation moves nothing.</b> {@link RenderStages#UNKNOWN} means "this does not belong to a
 *       visual class" - a copy, a clear, a target switch, or a draw from a mod that is not inside a patched loop. It
 *       is not a position, so it leaves the cursor where it was.</li>
 * </ol>
 *
 * <p>Deliberately no Vulkan in here: the walk over a frame's operations is the only thing that decides where an
 * anchored pass lands, and it has to be checkable without a device.</p>
 */
public final class FrameBoundaries {

    /** The prefix naming the gap before a stage. */
    public static final String BEFORE = "before:";

    /** The prefix naming the gap after a stage. */
    public static final String AFTER = "after:";

    /** The one anchor that is not a stage: the end of the frame, before the image is presented. */
    public static final String PRESENT = "present";

    private static final int[] ORDER = RenderStages.order();

    private FrameBoundaries() {
    }

    /** How many gaps a frame has: one before every stage, and one after the last. */
    public static int gapCount() {
        return ORDER.length + 1;
    }

    /**
     * The gap an anchor names.
     *
     * <p>Refuses a name it does not know, and says what it does know: an anchor that silently never fires is the one
     * failure a mod cannot diagnose from a picture. Both {@code before:present} and {@code after:present} name the
     * end of the frame; {@code after:<last stage>} is the same gap as well.</p>
     */
    public static int gapOf(String anchor) {
        if (anchor == null) {
            throw new IllegalArgumentException("an anchor name is null");
        }
        if (anchor.equals(BEFORE + PRESENT) || anchor.equals(AFTER + PRESENT)) {
            return ORDER.length;
        }
        String prefix = anchor.startsWith(BEFORE) ? BEFORE : anchor.startsWith(AFTER) ? AFTER : null;
        if (prefix == null) {
            throw new IllegalArgumentException("the anchor '" + anchor + "' does not say which side of a stage it"
                    + " means: write " + BEFORE + "<stage> or " + AFTER + "<stage>, or " + BEFORE + PRESENT
                    + " for the end of the frame");
        }
        String name = anchor.substring(prefix.length());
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
     * <p>Not thread-safe and not reused across frames: a frame's list is walked once, on the thread that replays it.</p>
     */
    public static final class Cursor {

        private final boolean[] fired = new boolean[gapCount()];
        private int position = -1;

        /** Forgets the frame. */
        public void reset() {
            java.util.Arrays.fill(fired, false);
            position = -1;
        }

        /**
         * The gaps this operation's stage crosses, in ascending order, each at most once per frame.
         *
         * <p>A fresh array, so a caller may keep it; empty when nothing was crossed.</p>
         */
        public int[] advance(int stage) {
            if (stage == RenderStages.UNKNOWN) {
                // Not a position: see rule 3.
                return NONE;
            }
            int at = indexOf(stage);
            if (at < 0) {
                // A stage this class does not know cannot be placed, and saying so is better than guessing a
                // position from an integer that came from somewhere else.
                throw new IllegalArgumentException("the stage " + stage + " is not one RenderStages defines");
            }
            if (at <= position) {
                // Backwards or nowhere: see rule 2.
                position = at;
                return NONE;
            }
            int[] crossed = new int[at - position];
            int count = 0;
            for (int gap = position + 1; gap <= at; gap++) {
                if (!fired[gap]) {
                    fired[gap] = true;
                    crossed[count++] = gap;
                }
            }
            position = at;
            return count == crossed.length ? crossed : java.util.Arrays.copyOf(crossed, count);
        }

        /** The gaps the frame never reached, in ascending order: it is over, and every anchor has to have run. */
        public int[] finish() {
            int[] crossed = new int[gapCount() - 1 - position];
            int count = 0;
            for (int gap = position + 1; gap < gapCount(); gap++) {
                if (!fired[gap]) {
                    fired[gap] = true;
                    crossed[count++] = gap;
                }
            }
            position = gapCount() - 1;
            return count == crossed.length ? crossed : java.util.Arrays.copyOf(crossed, count);
        }

        /** Whether a gap has fired this frame. */
        public boolean hasFired(int gap) {
            return fired[gap];
        }

        /**
         * The gap immediately before the last stage whose operations were seen, -1 before the first one, and the
         * last gap once {@link #finish()} has run.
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
