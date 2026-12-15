package net.minecraftforge.client.render.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanMemoryProbeTest {

    @Test
    void countsLiveAllocationsAndTheirPeak() {
        VulkanMemoryProbe.Counter counter = new VulkanMemoryProbe.Counter();
        counter.start(4096);

        counter.allocated();
        counter.allocated();
        counter.allocated();
        counter.freed();

        assertEquals(2, counter.live());
        assertEquals(3, counter.peak());
        assertEquals(4096, counter.limit());
        assertTrue(counter.report().contains("allocations 2/4096 (peak 3)"), counter.report());
    }

    @Test
    void freeingWithoutAnAllocationIsAProbeFailure() {
        VulkanMemoryProbe.Counter counter = new VulkanMemoryProbe.Counter();
        counter.start(10);

        assertThrows(IllegalStateException.class, counter::freed);
        assertEquals(0, counter.live(), "a bad free must not leave the counter negative");
    }

    @Test
    void anUnknownLimitIsReportedRatherThanGuessed() {
        VulkanMemoryProbe.Counter counter = new VulkanMemoryProbe.Counter();
        counter.allocated();

        assertTrue(counter.report().contains("limit unknown"), counter.report());
    }
}
