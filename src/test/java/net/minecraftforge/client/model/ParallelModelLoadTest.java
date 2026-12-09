package net.minecraftforge.client.model;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The model loading runs on more than one thread now, and the parts that are shared have to hold up under that.
 */
@Timeout(60)
public class ParallelModelLoadTest {

    @Test
    public void everyIndexIsVisitedExactlyOnce() {
        int count = 500;
        AtomicInteger[] seen = new AtomicInteger[count];

        for (int i = 0; i < count; i++) {
            seen[i] = new AtomicInteger();
        }

        ParallelModelLoad.run(count, null, index -> "", index -> seen[index].incrementAndGet());

        for (int i = 0; i < count; i++) {
            Assertions.assertEquals(1, seen[i].get(), "index " + i);
        }
    }

    @Test
    public void aSubmittedTaskRunsNextToTheIndexedWork() throws Exception {
        if (!ParallelModelLoad.isEnabled()) {
            return; // a single core machine has nothing to show
        }

        CountDownLatch submittedStarted = new CountDownLatch(1);
        CountDownLatch releaseSubmitted = new CountDownLatch(1);
        java.util.concurrent.CompletableFuture<Void> submitted = ParallelModelLoad.submit(() -> {
            submittedStarted.countDown();

            try {
                releaseSubmitted.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        // The indexed work cannot get past its body until the submitted task is running, and the submitted task is
        // not released until the indexed work is done: only running them side by side gets through this.
        ParallelModelLoad.run(1, null, index -> "", index -> {
            try {
                if (!submittedStarted.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the submitted task did not start");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        releaseSubmitted.countDown();
        submitted.join();
    }

    @Test
    public void theWorkReallyRunsOnMoreThanOneThread() {
        if (!ParallelModelLoad.isEnabled()) {
            return; // a single core machine has nothing to show
        }

        int workers = Math.min(4, ParallelModelLoad.workers(64));
        CountDownLatch latch = new CountDownLatch(workers);
        Set<String> names = ConcurrentHashMap.newKeySet();

        ParallelModelLoad.run(workers, null, index -> "",
            index ->
            {
                names.add(Thread.currentThread().getName());
                latch.countDown();

                try {
                    // Every worker waits for the others, so this can only finish if they run at the same time.
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });

        Assertions.assertEquals(workers, names.size());
        Assertions.assertTrue(names.size() > 1, "the work ran on " + names);
    }

    @Test
    public void nothingRunsForNoWork() {
        AtomicInteger ran = new AtomicInteger();

        ParallelModelLoad.run(0, null, index -> "", index -> ran.incrementAndGet());
        ParallelModelLoad.run(-1, null, index -> "", index -> ran.incrementAndGet());

        Assertions.assertEquals(0, ran.get());
    }

    @Test
    public void aFailureIsNotSwallowed() {
        Assertions.assertThrows(IllegalStateException.class,
            () -> ParallelModelLoad.run(64, null, index -> "", index -> {
                if (index == 7) {
                    throw new IllegalStateException("boom");
                }
            }));
    }

    @Test
    public void theWorkersAreBoundedByTheWorkAndTheMachine() {
        Assertions.assertEquals(1, ParallelModelLoad.workers(0), "no work still needs a worker to ask for it");
        Assertions.assertEquals(1, ParallelModelLoad.workers(1));
        Assertions.assertTrue(ParallelModelLoad.workers(1000) >= 1);
        Assertions.assertTrue(ParallelModelLoad.workers(1000) <= 1000);
    }
}
