package net.minecraftforge.fml.common.cache;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;

import javax.annotation.Nullable;

/**
 * Produces the {@link SearchCorpus} a little at a time.
 *
 * <p>The strings come from tooltips, and a tooltip can run arbitrary mod code ({@code ItemTooltipEvent}), so this has
 * to happen on the main thread. Doing it in one go is a one to two second freeze, and doing it at startup is a
 * startup regression; so it runs a slice per tick, in the menus only, and the corpus it produces is used from the
 * next launch on.
 *
 * <p>Slices are budgeted in nanoseconds rather than counted per element, because what one element costs is up to the
 * mods: on a measured pack a single tooltip ran a recipe scan.
 */
public final class SearchCorpusBuilder {

    /** The strings for element {@code index}, in the order the corpus keys are given. */
    public interface Strings {
        List<String> of(int index);
    }

    private record Job(Path file, long key, List<String> elements, Strings strings, Runnable done,
                       BooleanSupplier canRun, LongSupplier clock) {
    }

    @Nullable
    private static Job job;
    private static Map<String, List<String>> corpus;
    private static int next;
    private static int reportedQuarter;

    private SearchCorpusBuilder() {
    }

    /**
     * Starts building, replacing any build that is already waiting.
     *
     * @param done   run on the main thread once the corpus is complete and stored
     * @param canRun whether a slice may run now; the builder is polled, so this is how a caller keeps it out of the
     *               way of gameplay
     */
    public static void schedule(Path file, long key, List<String> elements, Strings strings, Runnable done,
                                BooleanSupplier canRun, LongSupplier clock) {
        Job running = job;

        // The client registers its search trees twice - once from Minecraft, once from the client handler finishing
        // the load - and a build for the same corpus is worth keeping rather than starting over.
        if (running != null && running.key() == key && running.file().equals(file)
            && running.elements().size() == elements.size()) {
            job = new Job(file, key, running.elements(), running.strings(), done, canRun, clock);
            return;
        }

        job = new Job(file, key, List.copyOf(elements), strings, done, canRun, clock);
        corpus = new HashMap<>(elements.size() * 2);
        next = 0;
        reportedQuarter = 0;
    }

    public static boolean isPending() {
        return job != null;
    }

    @Nullable
    public static Map<String, List<String>> corpus() {
        return corpus;
    }

    public static void cancel() {
        job = null;
        corpus = null;
        next = 0;
    }

    /** Says how far the build is, a quarter at a time: the corpus takes a while and a silent one is hard to read in a
     *  log. */
    private static void report(Job current) {
        int quarter = next * 4 / current.elements().size();

        if (quarter > reportedQuarter && quarter < 4) {
            reportedQuarter = quarter;
            net.minecraftforge.fml.common.FMLLog.log.debug("Search corpus: {}% ({} of {})", quarter * 25, next,
                current.elements().size());
        }
    }

    /** How far the build got, for logging: 0 to 1. */
    public static float progress() {
        Job current = job;

        if (current == null || current.elements().isEmpty()) {
            return 1.0F;
        }

        return (float) next / current.elements().size();
    }

    /** Runs slices for at most {@code budgetNanos} each, as many as fit in one call. */
    public static void tick(long budgetNanos) {
        Job current = job;

        if (current == null || !current.canRun().getAsBoolean()) {
            return;
        }

        long start = current.clock().getAsLong();

        while (next < current.elements().size()) {
            int index = next++;
            List<String> lines = current.strings().of(index);

            if (lines != null && !lines.isEmpty()) {
                // The first lines seen for a key are the ones that are kept: several stacks share an item and its
                // metadata - a tool with two hundred materials is two hundred stacks of one item - and their
                // tooltips are the same lines. Keeping all of them made the corpus grow with the number of stacks,
                // and the search tree, which indexes those lines for every stack, grew with it: the suffix sort
                // of the tree took twenty-five seconds instead of one and a half.
                corpus.putIfAbsent(current.elements().get(index), lines);
            }

            report(current);

            // The budget is checked before giving up the tick, but never before the last element: finishing here is
            // cheaper than finishing on the next one.
            if (next < current.elements().size() && current.clock().getAsLong() - start >= budgetNanos) {
                return;
            }
        }

        SearchCorpus.store(current.file(), current.key(), corpus);
        job = null;
        current.done().run();
    }
}
