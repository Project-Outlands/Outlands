package net.minecraftforge.fml.common.cache;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.LongImmutableList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongLists;
import net.minecraftforge.fml.common.FMLLog;

/**
 * Root of the caches that hold work spanning launches (baked models, stitched atlases).
 *
 * <p>The directory is versioned as a whole: a build that changes what the payload means bumps
 * {@link #FORMAT} and the previous contents are dropped instead of being misread. Everything below
 * the root is keyed by content fingerprints, never by file names or timestamps, so a jar that is
 * copied or touched keeps its cache and a jar that changed loses it.
 */
public final class CacheRoot {

    /** Bump when the layout or the meaning of anything stored below the root changes. */
    public static final int FORMAT = 1;

    /** Where the caches live, relative to the game directory. */
    public static final String DIR = "mods/.cache/outlands-cache";

    /** Above this the sweep starts dropping the oldest entries; a pack that big is unusual. */
    public static final long DEFAULT_LIMIT = 200L << 20;

    private final Path root;
    private final long limit;

    private CacheRoot(Path root, long limit) {
        this.root = root;
        this.limit = limit;
    }

    /**
     * @return the cache for {@code gameDir}, or {@code null} when there is no game directory to put it in
     */
    @Nullable
    public static CacheRoot of(@Nullable File gameDir) {
        if (gameDir == null) {
            return null;
        }
        try {
            Path root = gameDir.getAbsoluteFile().toPath().normalize().resolve(DIR);
            CacheManifest manifest = CacheManifest.read(root);
            if (manifest == null) {
                // Content without a manifest is content this build cannot interpret.
                if (!filesBelow(root).isEmpty()) {
                    FMLLog.log.info("Dropping a cache without a readable manifest at {}", root);
                    deleteTree(root, root.getParent());
                }
                return new CacheRoot(root, DEFAULT_LIMIT);
            }
            if (manifest.format() != FORMAT) {
                FMLLog.log.info("Dropping cache format {} at {} (this build writes {})", manifest.format(), root, FORMAT);
                deleteTree(root, root.getParent());
                return new CacheRoot(root, DEFAULT_LIMIT);
            }
            return new CacheRoot(root, manifest.limit());
        } catch (RuntimeException e) {
            FMLLog.log.warn("No cache directory under {}", gameDir, e);
            return null;
        }
    }

    public Path root() {
        return root;
    }

    public long limit() {
        return limit;
    }

    /** One directory per jar, named after the fingerprint of the assets it carries. */
    public Path models() {
        return root.resolve("models");
    }

    /** Stitched atlases, named after the fingerprint of the ordered inputs that produced them. */
    public Path atlas() {
        return root.resolve("atlas");
    }

    /** Creates the directories that do not exist yet; the caller has already vetted the format. */
    public void create() {
        try {
            Files.createDirectories(models());
            Files.createDirectories(atlas());
        } catch (IOException e) {
            FMLLog.log.warn("Could not create the cache at {}", root, e);
        }
    }

    @Nullable
    public CacheManifest manifest() {
        return CacheManifest.read(root);
    }

    /** Records {@code key} as the newest atlas generation, so the manifest says what the files below are. */
    public void rememberAtlas(long key) {
        CacheManifest manifest = manifest();
        CacheManifest updated = manifest == null
            ? new CacheManifest(FORMAT, limit, LongLists.singleton(key))
            : manifest.withAtlas(key);
        updated.write(root);
    }

    public void writeManifest(LongList atlasKeys) {
        new CacheManifest(FORMAT, limit, new LongImmutableList(atlasKeys)).write(root);
    }

    /** Whether anything is cached yet: the per-jar fingerprints are only worth computing when it is. */
    public boolean hasContent() {
        if (!Files.isDirectory(models())) {
            return false;
        }
        try (var stream = Files.list(models())) {
            return stream.findAny().isPresent();
        } catch (IOException e) {
            return false;
        }
    }

    /** Total size of everything below the root, symlinks not followed. */
    public long size() {
        return sizeOf(root);
    }

    static long sizeOf(Path dir) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        long total = 0;
        try (var stream = Files.walk(dir)) {
            total = stream.filter(Files::isRegularFile).mapToLong(path -> {
                try {
                    return Files.size(path);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            FMLLog.log.debug("Could not size {}", dir, e);
        }
        return total;
    }

    static List<Path> filesBelow(Path dir) {
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return files;
        }
        try (var stream = Files.walk(dir)) {
            stream.filter(Files::isRegularFile).forEach(files::add);
        } catch (IOException e) {
            FMLLog.log.debug("Could not list {}", dir, e);
        }
        return files;
    }

    /**
     * Deletes {@code target} when it is strictly below {@code parent}. Never follows symlinks: a link
     * inside the cache must not be able to reach outside of it.
     */
    static boolean deleteTree(@Nullable Path target, @Nullable Path parent) {
        if (target == null || parent == null) {
            return false;
        }
        Path normalizedTarget = target.toAbsolutePath().normalize();
        Path normalizedParent = parent.toAbsolutePath().normalize();
        if (!normalizedTarget.startsWith(normalizedParent) || normalizedTarget.equals(normalizedParent)) {
            return false;
        }
        if (!Files.exists(normalizedTarget, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (var stream = Files.walk(normalizedTarget)) {
            List<Path> paths = stream.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
            return true;
        } catch (IOException e) {
            FMLLog.log.warn("Could not delete {}", target, e);
            return false;
        }
    }

    @Override
    public String toString() {
        return root.toString();
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
