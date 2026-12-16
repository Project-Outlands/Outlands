package net.minecraftforge.fml.common.cache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import it.unimi.dsi.fastutil.longs.LongLists;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSets;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class CacheSweepTest {

    private static Path touch(Path dir, String name, int bytes) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve(name);
        Files.write(file, new byte[bytes]);
        return file;
    }

    private static Path touchAt(Path dir, String name, int bytes, long millis) throws IOException {
        Path file = touch(dir, name, bytes);
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(millis));
        return file;
    }

    @Test
    public void assetsLiveBelowTheInstanceCacheRoot(@TempDir Path gameDir) {
        CacheRoot cache = CacheRoot.of(gameDir.toFile());

        Assertions.assertNotNull(cache);
        Assertions.assertEquals(gameDir.resolve(".outlands/cache/assets").toAbsolutePath().normalize(), cache.root());
    }

    @Test
    public void modelsOfJarsThatAreGoneAreDeleted(@TempDir Path gameDir) throws IOException {
        CacheRoot cache = CacheRoot.of(gameDir.toFile());
        cache.create();

        Path live = touch(cache.models().resolve("1a2b"), "stone.bin", 100);
        Path dead = touch(cache.models().resolve("9f9f"), "old.bin", 200);

        CacheSweep.Result result = CacheSweep.sweep(cache, LongSets.singleton(0x1a2bL), null);

        Assertions.assertTrue(Files.exists(live), "an installed jar keeps its models");
        Assertions.assertFalse(Files.exists(dead.getParent()), "a removed jar loses its models");
        Assertions.assertEquals(1, result.modelsRemoved());
        Assertions.assertEquals(200, result.bytesFreed());
    }

    @Test
    public void atlasKeepsTheNewestGenerations(@TempDir Path gameDir) throws IOException {
        CacheRoot cache = CacheRoot.of(gameDir.toFile());
        cache.create();
        long time = 1_000;
        for (long key : new long[]{0xaaaa, 0xbbbb, 0xcccc}) {
            touchAt(cache.atlas(), Long.toHexString(key) + ".png", 10, time);
            touchAt(cache.atlas(), Long.toHexString(key) + ".bin", 5, time);
            time += 1_000;
        }

        CacheSweep.sweep(cache, LongSets.emptySet(), 0xccccL);

        Assertions.assertTrue(Files.exists(cache.atlas().resolve("cccc.png")));
        Assertions.assertTrue(Files.exists(cache.atlas().resolve("cccc.bin")));
        Assertions.assertTrue(Files.exists(cache.atlas().resolve("bbbb.png")), "the generation behind the current one stays");
        Assertions.assertFalse(Files.exists(cache.atlas().resolve("aaaa.png")), "older than that goes");
    }

    @Test
    public void aStaleManifestKeyDoesNotDeleteTheCurrentLayout(@TempDir Path gameDir) throws IOException {
        CacheRoot cache = CacheRoot.of(gameDir.toFile());
        cache.create();
        // What a launch that stitched a different sprite set recorded; that run wrote 0x320e, and the next one
        // wrote 0x1111 and never got its key into the manifest. Sweeping by the manifest deleted the layout the
        // following launch needed, which is how the cache ended up repacking on every start.
        new CacheManifest(CacheRoot.FORMAT, CacheRoot.DEFAULT_LIMIT, LongLists.singleton(0x320eL)).write(cache.root());
        Path layout = touchAt(cache.atlas(), "1111.layout", 64, 2_000);

        CacheSweep.sweep(cache, LongSets.emptySet(), null);

        Assertions.assertTrue(Files.exists(layout), "the newest layout survives a manifest that names another one");
    }

    @Test
    public void previousGenerationSurvivesTheNextSweep(@TempDir Path gameDir) throws IOException {
        CacheRoot cache = CacheRoot.of(gameDir.toFile());
        cache.create();
        touch(cache.atlas(), "aaaa.png", 10);

        CacheSweep.sweep(cache, LongSets.emptySet(), 0xaaaaL);
        touch(cache.atlas(), "cccc.png", 10);
        CacheSweep.sweep(cache, LongSets.emptySet(), 0xccccL);

        Assertions.assertTrue(Files.exists(cache.atlas().resolve("aaaa.png")),
                "the generation that was current one launch ago is kept");
        Assertions.assertTrue(Files.exists(cache.atlas().resolve("cccc.png")));
    }

    @Test
    public void unknownNamesAreLeftAlone(@TempDir Path gameDir) throws IOException {
        CacheRoot cache = CacheRoot.of(gameDir.toFile());
        cache.create();
        Path foreign = touch(cache.models(), "README", 10);
        Path nested = touch(cache.models().resolve("not-a-key").resolve("x"), "y.bin", 10);

        CacheSweep.sweep(cache, LongSets.emptySet(), null);

        Assertions.assertTrue(Files.exists(foreign));
        Assertions.assertTrue(Files.exists(nested));
    }

    @Test
    public void aFormatThisBuildDoesNotKnowDropsEverything(@TempDir Path gameDir) throws IOException {
        CacheRoot first = CacheRoot.of(gameDir.toFile());
        first.create();
        touch(first.models().resolve("1a2b"), "x.bin", 10);
        new CacheManifest(CacheRoot.FORMAT + 1, CacheRoot.DEFAULT_LIMIT, LongLists.emptyList()).write(first.root());

        CacheRoot second = CacheRoot.of(gameDir.toFile());

        Assertions.assertFalse(Files.exists(second.models().resolve("1a2b")),
                "a newer format must not be read as if it were this one");
    }

    @Test
    public void overBudgetEvictsTheOldestModels(@TempDir Path gameDir) throws IOException {
        CacheRoot cache = CacheRoot.of(gameDir.toFile());
        cache.create();
        Path older = touch(cache.models().resolve("1"), "a.bin", 600);
        Path newer = touch(cache.models().resolve("2"), "b.bin", 600);
        Files.setLastModifiedTime(older, java.nio.file.attribute.FileTime.fromMillis(1_000));
        Files.setLastModifiedTime(newer, java.nio.file.attribute.FileTime.fromMillis(2_000));
        new CacheManifest(CacheRoot.FORMAT, 700, LongLists.emptyList()).write(cache.root());

        CacheRoot limited = CacheRoot.of(gameDir.toFile());
        CacheSweep.Result result = CacheSweep.sweep(limited, new LongOpenHashSet(new long[]{1L, 2L}), null);

        Assertions.assertEquals(1, result.evicted());
        Assertions.assertFalse(Files.exists(older.getParent()), "the oldest entry goes first");
        Assertions.assertTrue(Files.exists(newer.getParent()));
        Assertions.assertTrue(result.remaining() <= 700);
    }

    @Test
    public void deletionRefusesPathsOutsideTheCache(@TempDir Path gameDir) throws IOException {
        Path outside = touch(gameDir.resolve("keep"), "file.bin", 10);
        Path root = gameDir.resolve("cache");
        Files.createDirectories(root);

        Assertions.assertFalse(CacheRoot.deleteTree(outside, root));
        Assertions.assertFalse(CacheRoot.deleteTree(root, root), "the cache root itself is not an entry");
        Assertions.assertTrue(Files.exists(outside));
    }
}
