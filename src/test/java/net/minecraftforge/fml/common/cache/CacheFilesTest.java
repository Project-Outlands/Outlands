package net.minecraftforge.fml.common.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheFilesTest {

    @Test
    void atomicWritePublishesCompleteFilesAndLeavesNoTemporary(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("nested/value.bin");

        CacheFiles.writeAtomic(target, new byte[]{1, 2, 3});
        CacheFiles.writeAtomic(target, new byte[]{4, 5});

        assertArrayEquals(new byte[]{4, 5}, Files.readAllBytes(target));
        try (Stream<Path> files = Files.list(target.getParent())) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void sha256MatchesTheKnownVector() {
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                CacheFiles.sha256("hello".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void readVerifiedAcceptsTheHashAndNamesAMismatch(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("value.bin");
        byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
        CacheFiles.writeAtomic(file, bytes);

        assertArrayEquals(bytes, CacheFiles.readVerified(file, CacheFiles.sha256(bytes).toUpperCase()));
        CacheException failure = assertThrows(CacheException.class,
                () -> CacheFiles.readVerified(file, "0".repeat(64)));
        assertEquals(CacheException.Kind.HASH_MISMATCH, failure.kind());
    }

    @Test
    void readThroughDoesNotCallTheLoaderForAnExistingEntry(@TempDir Path dir) throws Exception {
        Path entry = dir.resolve("value.bin");
        CacheFiles.writeAtomic(entry, new byte[]{7});

        byte[] result = CacheFiles.readThrough(entry, () -> {
            throw new AssertionError("the loader must not run for a cache hit");
        });

        assertArrayEquals(new byte[]{7}, result);
    }

    @Test
    void concurrentMissesShareOneLoad(@TempDir Path dir) throws Exception {
        Path entry = dir.resolve("nested/value.bin");
        byte[] expected = new byte[]{1, 3, 5, 7};
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Callable<byte[]> loader = () -> {
            calls.incrementAndGet();
            inside.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IOException("timed out waiting to release the test loader");
            }
            return expected;
        };

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<byte[]>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> CacheFiles.readThrough(entry, loader)));
            }
            assertTrue(inside.await(10, TimeUnit.SECONDS), "the missing entry should be loaded");
            release.countDown();
            for (Future<byte[]> future : futures) {
                assertArrayEquals(expected, future.get(10, TimeUnit.SECONDS));
            }
            assertEquals(1, calls.get(), "one missing entry is produced once");
            assertArrayEquals(expected, Files.readAllBytes(entry));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aFailedLoadLeavesNoEntryAndCanBeRetried(@TempDir Path dir) throws Exception {
        Path entry = dir.resolve("value.bin");
        AtomicInteger calls = new AtomicInteger();

        assertThrows(IOException.class, () -> CacheFiles.readThrough(entry, () -> {
            calls.incrementAndGet();
            throw new IOException("no source");
        }));
        assertFalse(Files.exists(entry));

        byte[] result = CacheFiles.readThrough(entry, () -> {
            calls.incrementAndGet();
            return new byte[]{9};
        });
        assertArrayEquals(new byte[]{9}, result);
        assertEquals(2, calls.get());
    }

    @Test
    void safeDeleteStaysBelowItsParentAndSizeCountsRegularFiles(@TempDir Path dir) throws IOException {
        Path root = dir.resolve("cache");
        Path inside = root.resolve("a/value.bin");
        Path outside = dir.resolve("keep.bin");
        CacheFiles.writeAtomic(inside, new byte[3]);
        CacheFiles.writeAtomic(outside, new byte[5]);

        assertEquals(3L, CacheFiles.sizeOf(root));
        assertEquals(5L, CacheFiles.sizeOf(outside));
        assertFalse(CacheFiles.safeDelete(outside, root));
        assertFalse(CacheFiles.safeDelete(root, root));
        assertTrue(Files.exists(outside));
        assertTrue(CacheFiles.safeDelete(inside, root));
        assertFalse(Files.exists(inside));
        assertTrue(Files.exists(outside));
    }
}
