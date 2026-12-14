package net.minecraftforge.client.model;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import net.minecraftforge.fml.common.ProgressManager;

/**
 * Runs the model loading on more than one thread.
 *
 * <p>The work is split into pieces that do not depend on each other - one block, one item, one model to bake - and the
 * thread that starts it stays on the main thread to keep the progress bar and the window alive, because both of those
 * belong to it.
 */
final class ParallelModelLoad {

    private static final ForkJoinPool POOL = new ForkJoinPool(
        Math.max(1, Runtime.getRuntime().availableProcessors() - 1),
        ForkJoinPool.defaultForkJoinWorkerThreadFactory,
        null,
        true);

    private ParallelModelLoad() {
    }

    /** Whether there is anything to gain from running the work off this thread. */
    static boolean isEnabled() {
        return POOL.getParallelism() > 1;
    }

    /** How many threads the work is spread over. */
    static int workers(int count) {
        return Math.max(1, Math.min(count, POOL.getParallelism()));
    }

    /**
     * Runs {@code body} on the pool, next to whatever {@link #run} is doing.
     *
     * <p>For work that has to stay on one thread and is long enough to be worth not waiting for: it takes a worker
     * of its own for as long as it runs, and the indexed work goes on around it.
     */
    static java.util.concurrent.CompletableFuture<Void> submit(Runnable body)
    {
        return java.util.concurrent.CompletableFuture.runAsync(body, POOL);
    }

    /**
     * Runs {@code body} for every index below {@code count}.
     *
     * @param bar     the bar to move along, or {@code null} when there is none
     * @param message what the bar should say for an index
     * @param body    the work for one index
     */
    static void run(int count, ProgressManager.ProgressBar bar, IntFunction<String> message, IntConsumer body) {
        if (count <= 0) {
            return;
        }

        if (count == 1 || !isEnabled()) {
            for (int i = 0; i < count; i++) {
                body.accept(i);
            }

            return;
        }

        AtomicInteger next = new AtomicInteger();
        AtomicInteger done = new AtomicInteger();
        List<CompletableFuture<Void>> work = new ArrayList<>(workers(count));

        // One task per worker, each taking the next index that nobody has taken: a single task would do all of it
        // on one thread, which is the opposite of the point.
        for (int i = 0; i < workers(count); i++) {
            work.add(CompletableFuture.runAsync(() -> {
                int index;

                while ((index = next.getAndIncrement()) < count) {
                    body.accept(index);
                    done.incrementAndGet();
                }
            }, POOL));
        }

        if (bar != null) {
            int stepped = 0;

            while (!allDone(work)) {
                int finished = done.get();

                while (stepped < finished && stepped < count) {
                    bar.step(message.apply(stepped));
                    stepped++;
                }

                java.util.concurrent.locks.LockSupport.parkNanos(500_000L);
            }
        }

        try {
            for (CompletableFuture<Void> part : work) {
                part.join();
            }
        } catch (java.util.concurrent.CompletionException e) {
            // The worker threw; the caller should see what it threw, not how it was carried.
            if (e.getCause() instanceof RuntimeException) {
                throw (RuntimeException) e.getCause();
            }

            if (e.getCause() instanceof Error) {
                throw (Error) e.getCause();
            }

            throw e;
        }

        if (bar != null) {
            // The bar still has steps left for the work that finished while nobody was looking.
            int stepped = bar.getStep();

            while (stepped < count) {
                bar.step(message.apply(stepped));
                stepped++;
            }
        }
    }

    private static boolean allDone(List<CompletableFuture<Void>> work) {
        for (CompletableFuture<Void> part : work) {
            if (!part.isDone()) {
                return false;
            }
        }

        return true;
    }
}
