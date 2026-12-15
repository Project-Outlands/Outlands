package net.minecraftforge.client.render.vulkan;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.atomic.AtomicInteger;

/** Live {@code vkAllocateMemory} count against the device's {@code maxMemoryAllocationCount}. */
final class VulkanMemoryProbe {

    private static final Logger LOGGER = LogManager.getLogger("Outlands|render");
    private static final Counter COUNTER = new Counter();
    private static final long WARN_INTERVAL_NANOS = 30_000_000_000L;
    private static long nextWarnAt;

    private VulkanMemoryProbe() {}

    /** Called once when the device is created; a nonzero live count would be a leak from an earlier device. */
    static void start(int maxMemoryAllocationCount) {
        COUNTER.start(maxMemoryAllocationCount);
        nextWarnAt = 0L;
    }

    static void allocated() {
        COUNTER.allocated();
    }

    static void freed() {
        COUNTER.freed();
    }

    static String report() {
        return COUNTER.report();
    }

    /** Warns above half the device limit, at most once every thirty seconds. */
    static void frameCompleted() {
        int limit = COUNTER.limit();
        int live = COUNTER.live();
        if (limit <= 0 || live * 2L <= limit) {
            return;
        }
        long now = System.nanoTime();
        if (now < nextWarnAt) {
            return;
        }
        nextWarnAt = now + WARN_INTERVAL_NANOS;
        LOGGER.warn("Vulkan memory allocations are at {} of {} ({}%); a mod creating many small resources may hit"
                + " the device limit", live, limit, live * 100L / limit);
    }

    /** Pure counter, so the accounting can be tested without a Vulkan device. */
    static final class Counter {
        private final AtomicInteger live = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();
        private volatile int limit = -1;

        void start(int maxMemoryAllocationCount) {
            limit = maxMemoryAllocationCount;
            peak.set(live.get());
        }

        void allocated() {
            int current = live.incrementAndGet();
            peak.accumulateAndGet(current, Math::max);
        }

        void freed() {
            if (live.decrementAndGet() < 0) {
                live.incrementAndGet();
                throw new IllegalStateException("Vulkan memory allocation counter went negative");
            }
        }

        int live() {
            return live.get();
        }

        int peak() {
            return peak.get();
        }

        int limit() {
            return limit;
        }

        String report() {
            return limit > 0
                    ? "allocations " + live.get() + "/" + limit + " (peak " + peak.get() + ")"
                    : "allocations " + live.get() + " (limit unknown, peak " + peak.get() + ")";
        }
    }
}
