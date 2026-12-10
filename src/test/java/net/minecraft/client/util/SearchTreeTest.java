package net.minecraft.client.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.util.ResourceLocation;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The search trees index every item of the game, and indexing means asking every item for its tooltip. That pass used
 * to run during startup, twice; it is deferred to the first search now, so these tests are about the deferral keeping
 * the answers the same.
 */
public class SearchTreeTest
{
    /** What a tooltip pass would produce, and what the tree is asked to index. */
    private final Map<String, List<String>> names = new HashMap<>();

    private SearchTree<String> tree(String... elements)
    {
        SearchTree<String> tree = new SearchTree<>(
            element -> this.names.getOrDefault(element, Collections.singletonList(element)),
            element -> Collections.singletonList(new ResourceLocation(element)));

        for (String element : elements)
        {
            tree.add(element);
        }

        return tree;
    }

    @Test
    public void aFreshTreeSearchesWithoutBeingToldToRebuild()
    {
        this.names.put("stone", List.of("stone", "a block of stone"));

        SearchTree<String> tree = tree("stone");

        Assertions.assertTrue(tree.isStale());
        Assertions.assertEquals(List.of("stone"), tree.search("stone"));
        Assertions.assertFalse(tree.isStale());
    }

    @Test
    public void elementsAddedAfterABuildAreFoundByTheNextSearch()
    {
        this.names.put("stone", List.of("stone"));

        SearchTree<String> tree = tree("stone");
        tree.search("stone");
        tree.add("granite");
        this.names.put("granite", List.of("granite"));

        Assertions.assertEquals(List.of("granite"), tree.search("granite"));
    }

    @Test
    public void recalculateIndexesTheTooltipsAsTheyAreNow()
    {
        this.names.put("stone", List.of("stone"));

        // recalculate() starts a background build, and that build clears the flag again as soon as it is done - a
        // one-element tree is indexed in microseconds. Holding the build inside the tooltip pass is what makes the
        // flag readable: without it the assertion below is a race with the build, and it lost on CI.
        AtomicBoolean hold = new AtomicBoolean();
        CountDownLatch released = new CountDownLatch(1);
        SearchTree<String> tree = new SearchTree<>(
            element -> {
                if (hold.get()) {
                    try {
                        released.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return this.names.getOrDefault(element, Collections.singletonList(element));
            },
            element -> Collections.singletonList(new ResourceLocation(element)));
        tree.add("stone");

        Assertions.assertEquals(List.of(), tree.search("cobble"));

        // What a language reload looks like: the same element, a different tooltip.
        this.names.put("stone", List.of("stone", "cobblestone"));
        hold.set(true);
        tree.recalculate();

        Assertions.assertTrue(tree.isStale());

        released.countDown();
        Assertions.assertEquals(List.of("stone"), tree.search("cobble"));
    }

    @Test
    public void searchingByIdStillWorks()
    {
        SearchTree<String> tree = tree("minecraft:stone");

        // A colon makes vanilla search the id array too, and merge.
        Assertions.assertEquals(List.of("minecraft:stone"), tree.search("minecraft:stone"));
    }

    @Test
    public void aBackgroundBuildIsWaitedForByTheFirstSearch()
    {
        this.names.put("stone", List.of("stone", "a block of stone"));

        SearchTree<String> tree = tree("stone");
        tree.prepareAsync();

        Assertions.assertEquals(List.of("stone"), tree.search("stone"));
        Assertions.assertFalse(tree.isStale());
    }

    @Test
    public void aBackgroundBuildIndexesEachElementOnce()
    {
        List<String> namesAsked = new ArrayList<>();
        SearchTree<String> tree = new SearchTree<>(
            element -> {
                namesAsked.add(element);
                return List.of(element);
            },
            element -> Collections.singletonList(new ResourceLocation(element)));

        tree.add("a");
        tree.add("b");
        tree.prepareAsync();
        tree.search("a");
        tree.search("b");

        Assertions.assertEquals(2, namesAsked.size(), "the tree was built once, off the main thread");
    }

    @Test
    public void aRebuildIsNotRepeatedForEverySearch()
    {
        List<String> namesAsked = new ArrayList<>();
        SearchTree<String> tree = new SearchTree<>(
            element -> {
                namesAsked.add(element);
                return List.of(element);
            },
            element -> Collections.singletonList(new ResourceLocation(element)));

        tree.add("a");
        tree.add("b");
        tree.search("a");
        tree.search("b");

        Assertions.assertEquals(2, namesAsked.size(), "one name per element, not one per search");
    }
}
