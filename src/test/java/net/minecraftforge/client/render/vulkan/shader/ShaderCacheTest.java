package net.minecraftforge.client.render.vulkan.shader;

import net.minecraftforge.fml.common.cache.CacheFiles;
import net.minecraftforge.fml.common.cache.CacheLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShaderCacheTest {

    @TempDir
    Path dir;

    private String global;
    private String maxBytes;

    @BeforeEach
    void setUp() {
        global = System.getProperty(CacheLayout.GLOBAL_ROOT_PROPERTY);
        maxBytes = System.getProperty("outlands.cache.shaders.maxBytes");
        System.setProperty(CacheLayout.GLOBAL_ROOT_PROPERTY, dir.toString());
        System.setProperty("outlands.cache.shaders.maxBytes", Long.toString(64L << 20));
    }

    @AfterEach
    void tearDown() {
        restore(CacheLayout.GLOBAL_ROOT_PROPERTY, global);
        restore("outlands.cache.shaders.maxBytes", maxBytes);
    }

    @Test
    void rootUsesTheUserShaderNamespace() {
        assertTrue(ShaderCache.root().startsWith(dir.resolve("shaders")), ShaderCache.root().toString());
    }

    @Test
    void keyCoversEveryCompileInput() {
        String source = "#version 450\nvoid main() {}";

        assertEquals(ShaderCache.key(source, GlslCompiler.Stage.VERTEX, true),
                ShaderCache.key(source, GlslCompiler.Stage.VERTEX, true));
        assertNotEquals(ShaderCache.key(source, GlslCompiler.Stage.VERTEX, true),
                ShaderCache.key(source + "\n", GlslCompiler.Stage.VERTEX, true));
        assertNotEquals(ShaderCache.key(source, GlslCompiler.Stage.VERTEX, true),
                ShaderCache.key(source, GlslCompiler.Stage.FRAGMENT, true));
        assertNotEquals(ShaderCache.key(source, GlslCompiler.Stage.VERTEX, true),
                ShaderCache.key(source, GlslCompiler.Stage.VERTEX, false));
    }

    @Test
    void aHitDoesNotCompileAgain() throws Exception {
        String key = ShaderCache.key("source", GlslCompiler.Stage.VERTEX, true);
        AtomicInteger calls = new AtomicInteger();
        Callable<byte[]> compiler = () -> {
            calls.incrementAndGet();
            return new byte[]{1, 2, 3};
        };

        assertArrayEquals(new byte[]{1, 2, 3}, ShaderCache.getOrCompile(key, compiler));
        assertArrayEquals(new byte[]{1, 2, 3}, ShaderCache.getOrCompile(key, compiler));
        assertEquals(1, calls.get());
    }

    @Test
    void corruptContentIsRecompiled() throws Exception {
        String key = ShaderCache.key("source", GlslCompiler.Stage.VERTEX, true);
        AtomicInteger calls = new AtomicInteger();
        Callable<byte[]> compiler = () -> new byte[]{(byte) calls.incrementAndGet()};

        assertArrayEquals(new byte[]{1}, ShaderCache.getOrCompile(key, compiler));
        Files.write(ShaderCache.entry(key), new byte[]{9});
        assertArrayEquals(new byte[]{2}, ShaderCache.getOrCompile(key, compiler));
        assertEquals(2, calls.get());
    }

    @Test
    void aMissingSidecarIsAMiss() throws Exception {
        String key = ShaderCache.key("source", GlslCompiler.Stage.VERTEX, true);
        AtomicInteger calls = new AtomicInteger();
        Callable<byte[]> compiler = () -> new byte[]{(byte) calls.incrementAndGet()};

        ShaderCache.getOrCompile(key, compiler);
        Files.delete(ShaderCache.entry(key).resolveSibling(ShaderCache.entry(key).getFileName() + ".sha1"));

        assertArrayEquals(new byte[]{2}, ShaderCache.getOrCompile(key, compiler));
        assertEquals(2, calls.get());
    }

    @Test
    void concurrentMissesCompileOnce() throws Exception {
        String key = ShaderCache.key("source", GlslCompiler.Stage.VERTEX, true);
        byte[] expected = new byte[]{4, 5, 6};
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Callable<byte[]> compiler = () -> {
            calls.incrementAndGet();
            inside.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IOException("timed out waiting to release the test compiler");
            }
            return expected;
        };

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<byte[]>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> ShaderCache.getOrCompile(key, compiler)));
            }
            assertTrue(inside.await(10, TimeUnit.SECONDS));
            release.countDown();
            for (Future<byte[]> future : futures) {
                assertArrayEquals(expected, future.get(10, TimeUnit.SECONDS));
            }
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aFailedCompileIsNotCached() throws Exception {
        String key = ShaderCache.key("source", GlslCompiler.Stage.VERTEX, true);

        assertThrows(IOException.class, () -> ShaderCache.getOrCompile(key, () -> {
            throw new IOException("no compiler");
        }));
        assertFalse(Files.exists(ShaderCache.entry(key)));

        assertArrayEquals(new byte[]{7}, ShaderCache.getOrCompile(key, () -> new byte[]{7}));
    }

    @Test
    void sweepEvictsTheOldestFilesAcrossCompilerNamespaces() throws IOException {
        Path first = ShaderCache.entry("1".repeat(64));
        Path second = ShaderCache.entry("2".repeat(64));
        Path third = ShaderCache.entry("3".repeat(64));
        CacheFiles.writeAtomic(first, new byte[8]);
        CacheFiles.writeAtomic(second, new byte[8]);
        CacheFiles.writeAtomic(third, new byte[8]);
        Files.setLastModifiedTime(first, FileTime.fromMillis(1_000));
        Files.setLastModifiedTime(second, FileTime.fromMillis(2_000));
        Files.setLastModifiedTime(third, FileTime.fromMillis(3_000));

        ShaderCache.sweep(10, null);

        assertFalse(Files.exists(first));
        assertFalse(Files.exists(second));
        assertTrue(Files.exists(third));
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
