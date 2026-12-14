package net.minecraftforge.fml.common.cache;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The corpus takes a slice per tick because the strings it stores come from tooltips, which run mod code on the main
 * thread. These tests are about the slicing, the bounds and what happens when there is no budget to spend.
 */
public class SearchCorpusBuilderTest {

    /** A clock the test moves by hand, so a budget means something. */
    private static final class Clock {
        private final AtomicLong now = new AtomicLong();

        long get() {
            return now.get();
        }

        void advance(long nanos) {
            now.addAndGet(nanos);
        }
    }

    @Test
    public void aSliceDoesAtLeastOneElementAndStopsAtTheBudget(@TempDir Path dir) {
        Clock clock = new Clock();
        Path file = dir.resolve(SearchCorpus.FILE);
        AtomicBoolean done = new AtomicBoolean();
        List<String> elements = List.of("a", "b", "c");

        // Every element costs a millisecond, the budget is one: one element per call.
        SearchCorpusBuilder.schedule(file, 7L, elements, index -> {
            clock.advance(1_000_000L);
            return List.of(elements.get(index));
        }, () -> done.set(true), () -> true, clock::get);

        SearchCorpusBuilder.tick(1_000_000L);
        Assertions.assertTrue(SearchCorpusBuilder.isPending());
        Assertions.assertFalse(done.get());

        SearchCorpusBuilder.tick(1_000_000L);
        Assertions.assertTrue(SearchCorpusBuilder.isPending(), "the third element is still to come");

        SearchCorpusBuilder.tick(1_000_000L);
        Assertions.assertFalse(SearchCorpusBuilder.isPending());
        Assertions.assertTrue(done.get());
        Assertions.assertEquals(
            java.util.Map.of("a", List.of("a"), "b", List.of("b"), "c", List.of("c")),
            SearchCorpus.load(file, 7L));
    }

    @Test
    public void aZeroBudgetStillMakesProgress(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);
        List<String> elements = List.of("a", "b");

        SearchCorpusBuilder.schedule(file, 1L, elements, index -> List.of(elements.get(index)),
            () -> { }, () -> true, () -> 0L);

        SearchCorpusBuilder.tick(0L);
        SearchCorpusBuilder.tick(0L);

        Assertions.assertFalse(SearchCorpusBuilder.isPending());
        Assertions.assertEquals(java.util.Map.of("a", List.of("a"), "b", List.of("b")), SearchCorpus.load(file, 1L));
    }

    @Test
    public void nothingRunsWhereTheCallerSaysNotTo(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);
        AtomicBoolean allowed = new AtomicBoolean();
        AtomicBoolean done = new AtomicBoolean();

        SearchCorpusBuilder.schedule(file, 1L, List.of("a", "b"), index -> List.of("x"),
            () -> done.set(true), allowed::get, () -> 0L);

        SearchCorpusBuilder.tick(1_000_000L);
        Assertions.assertTrue(SearchCorpusBuilder.isPending(), "no slice ran, so nothing was finished");

        allowed.set(true);
        SearchCorpusBuilder.tick(1_000_000L);
        Assertions.assertTrue(done.get());
    }

    @Test
    public void elementsThatShareAKeyKeepTheFirstLines(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);

        // Two stacks of the same item and metadata, as a pack with NBT variants would produce. Their tooltips are
        // the same lines, and the corpus keeps one set of them: keeping every set made the search tree, which
        // indexes those lines for every stack, grow with the number of stacks.
        SearchCorpusBuilder.schedule(file, 3L, List.of("stone#0", "stone#0"),
            index -> List.of("line " + index), () -> { }, () -> true, () -> 0L);

        SearchCorpusBuilder.tick(1_000_000L);

        Assertions.assertEquals(java.util.Map.of("stone#0", List.of("line 0")),
            SearchCorpus.load(file, 3L));
    }

    @Test
    public void schedulingTheSameCorpusAgainKeepsTheProgressThereIs(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);
        List<String> elements = List.of("a", "b", "c");

        SearchCorpusBuilder.schedule(file, 9L, elements, index -> List.of(elements.get(index)),
            () -> { }, () -> true, () -> 0L);
        SearchCorpusBuilder.tick(0L);
        Assertions.assertTrue(SearchCorpusBuilder.progress() > 0.0F, "one element is in");

        // The client registers its trees twice; the second call must not throw the work away.
        SearchCorpusBuilder.schedule(file, 9L, elements, index -> List.of(elements.get(index)),
            () -> { }, () -> true, () -> 0L);
        Assertions.assertTrue(SearchCorpusBuilder.progress() > 0.0F);

        SearchCorpusBuilder.tick(0L);
        SearchCorpusBuilder.tick(0L);

        Assertions.assertFalse(SearchCorpusBuilder.isPending());
        Assertions.assertEquals(java.util.Map.of("a", List.of("a"), "b", List.of("b"), "c", List.of("c")),
            SearchCorpus.load(file, 9L));
    }

    @Test
    public void anotherCorpusStartsOver(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);

        SearchCorpusBuilder.schedule(file, 1L, List.of("a", "b"), index -> List.of("old"),
            () -> { }, () -> true, () -> 0L);
        SearchCorpusBuilder.tick(0L);

        SearchCorpusBuilder.schedule(file, 2L, List.of("a", "b"), index -> List.of("new"),
            () -> { }, () -> true, () -> 0L);

        Assertions.assertEquals(0.0F, SearchCorpusBuilder.progress());
        SearchCorpusBuilder.tick(0L);
        SearchCorpusBuilder.tick(0L);

        Assertions.assertEquals(java.util.Map.of("a", List.of("new"), "b", List.of("new")),
            SearchCorpus.load(file, 2L));
    }

    @Test
    public void anEmptyCorpusIsWrittenRatherThanLeftPending(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);
        AtomicBoolean done = new AtomicBoolean();

        SearchCorpusBuilder.schedule(file, 5L, List.of(), index -> List.of(),
            () -> done.set(true), () -> true, () -> 0L);

        SearchCorpusBuilder.tick(1_000_000L);

        Assertions.assertTrue(done.get());
        Assertions.assertEquals(java.util.Map.of(), SearchCorpus.load(file, 5L));
    }
}
