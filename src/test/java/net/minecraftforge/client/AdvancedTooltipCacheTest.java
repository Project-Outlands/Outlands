package net.minecraftforge.client;

import java.util.concurrent.atomic.AtomicInteger;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The advanced tooltip asks for burn times and ore dictionary names while the tooltip is on screen, which is every
 * frame. These tests are about the caching rule: remembered per key, never for a stack that carries NBT.
 */
public class AdvancedTooltipCacheTest {

    @Test
    public void theSameKeyIsComputedOnce() {
        Long2ObjectOpenHashMap<Integer> cache = new Long2ObjectOpenHashMap<>();
        AtomicInteger computations = new AtomicInteger();

        for (int i = 0; i < 5; i++) {
            Assertions.assertEquals(42, AdvancedTooltipCache.memo(cache, 1L, true, () -> {
                computations.incrementAndGet();
                return 42;
            }));
        }

        Assertions.assertEquals(1, computations.get());
    }

    @Test
    public void anotherKeyIsAnotherAnswer() {
        Long2ObjectOpenHashMap<Integer> cache = new Long2ObjectOpenHashMap<>();

        Assertions.assertEquals(1, AdvancedTooltipCache.memo(cache, 1L, true, () -> 1));
        Assertions.assertEquals(2, AdvancedTooltipCache.memo(cache, 2L, true, () -> 2));
        Assertions.assertEquals(1, AdvancedTooltipCache.memo(cache, 1L, true, () -> 99));
    }

    @Test
    public void anAnswerThatMustNotBeRememberedIsComputedEveryTime() {
        Long2ObjectOpenHashMap<Integer> cache = new Long2ObjectOpenHashMap<>();
        AtomicInteger computations = new AtomicInteger();

        for (int i = 0; i < 3; i++) {
            AdvancedTooltipCache.memo(cache, 1L, false, computations::incrementAndGet);
        }

        Assertions.assertEquals(3, computations.get());
        Assertions.assertTrue(cache.isEmpty(), "nothing was remembered");
    }

    @Test
    public void whatWasCachedIsWhatComesBack() {
        Long2ObjectOpenHashMap<int[]> cache = new Long2ObjectOpenHashMap<>();
        int[] ids = {1, 2, 3};

        Assertions.assertSame(ids, AdvancedTooltipCache.memo(cache, 7L, true, () -> ids));
        Assertions.assertSame(ids, AdvancedTooltipCache.memo(cache, 7L, true, () -> new int[]{9}));
    }
}
