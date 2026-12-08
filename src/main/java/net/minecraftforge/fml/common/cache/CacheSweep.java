package net.minecraftforge.fml.common.cache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongImmutableList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraftforge.fml.common.FMLLog;

/**
 * Keeps the cache to what the current installation can use.
 *
 * <p>Entries are named after content fingerprints, so the live set is known exactly once the jars
 * have been enumerated: anything else belongs to a mod that was removed, replaced, or rolled back,
 * and is deleted. That is what keeps the size bounded when a pack is edited repeatedly - it follows
 * what is installed, not how often the user changes it.
 *
 * <p>The atlas is the one entry that is a function of several jars, so it cannot be keyed per jar:
 * the current generation and the one before it are kept and everything older is dropped.
 */
public final class CacheSweep {

    public record Result(int modelsRemoved, int atlasRemoved, int evicted, long bytesFreed, long remaining) {
    }

    private CacheSweep() {
    }

    /**
     * @param liveModelKeys fingerprints of the jars that are installed right now; passing an incomplete set would
     *                      delete entries for jars that are still there, so callers must only sweep when they know
     *                      the whole set
     * @param atlasKey      the atlas generation this launch can use, or {@code null} when there is none yet
     */
    public static Result sweep(CacheRoot cache, LongSet liveModelKeys, @Nullable Long atlasKey) {
        cache.create();

        int modelsRemoved = 0;
        long bytesFreed = 0;
        LongSet live = new LongOpenHashSet(liveModelKeys);

        for (Path entry : list(cache.models())) {
            Long key = parseKey(entry.getFileName().toString());
            if (key == null) {
                continue; // not ours; leave it alone rather than delete something a user put there
            }
            if (!live.contains(key)) {
                long size = CacheRoot.sizeOf(entry);
                if (CacheRoot.deleteTree(entry, cache.root())) {
                    modelsRemoved++;
                    bytesFreed += size;
                }
            }
        }

        // The caller almost never knows which generation is current yet - the atlas is loaded much later than this
        // sweep - so what is on disk decides: the newest ones are the ones this launch may read. The manifest is not
        // consulted, because it records what was swept, and a key it remembers but that no longer matches the files
        // would delete the very layout the next run needs.
        LongArrayList keep = new LongArrayList(CacheManifest.ATLAS_GENERATIONS);
        if (atlasKey != null) {
            keep.add(atlasKey);
        }
        LongIterator newest = newestAtlasKeys(cache.atlas(), CacheManifest.ATLAS_GENERATIONS).iterator();
        while (newest.hasNext()) {
            long candidate = newest.nextLong();
            if (!keep.contains(candidate) && keep.size() < CacheManifest.ATLAS_GENERATIONS) {
                keep.add(candidate);
            }
        }

        int atlasRemoved = 0;
        for (Path entry : list(cache.atlas())) {
            Long key = parseKey(entry.getFileName().toString());
            if (key == null) {
                continue;
            }
            if (!keep.contains(key)) {
                long size = CacheRoot.sizeOf(entry);
                try {
                    Files.deleteIfExists(entry);
                    atlasRemoved++;
                    bytesFreed += size;
                } catch (IOException e) {
                    FMLLog.log.debug("Could not delete {}", entry, e);
                }
            }
        }

        CacheManifest updated = new CacheManifest(CacheRoot.FORMAT, cache.limit(), new LongImmutableList(keep));
        updated.write(cache.root());

        int evicted = 0;
        long remaining = cache.size();
        if (remaining > cache.limit()) {
            // Everything left is live, so this is the pack being larger than the budget: drop the
            // models of the jars touched longest ago until it fits. They are rebuilt on demand.
            List<Path> oldest = new ArrayList<>();
            for (Path entry : list(cache.models())) {
                if (parseKey(entry.getFileName().toString()) == null) {
                    continue;
                }
                try {
                    oldest.add(entry);
                } catch (RuntimeException ignored) {
                    // nothing to sort by; leave it in place
                }
            }
            oldest.sort(Comparator.comparingLong(CacheSweep::lastModified));
            for (Path entry : oldest) {
                if (remaining <= cache.limit()) {
                    break;
                }
                long size = CacheRoot.sizeOf(entry);
                if (CacheRoot.deleteTree(entry, cache.root())) {
                    evicted++;
                    bytesFreed += size;
                    remaining -= size;
                }
            }
            if (remaining > cache.limit()) {
                FMLLog.log.warn("Cache at {} is still {} bytes over its {} byte budget",
                        cache.root(), remaining - cache.limit(), cache.limit());
            }
        }

        return new Result(modelsRemoved, atlasRemoved, evicted, bytesFreed, remaining);
    }

    /** The newest {@code limit} generations below {@code dir}, by the newest file each one holds. A generation is
     *  several files, so listing the newest files would count one generation as several. */
    private static LongList newestAtlasKeys(Path dir, int limit) {
        Long2LongOpenHashMap newest = new Long2LongOpenHashMap();
        // A generation without a file below it sorts as the oldest there is, which is what it is.
        newest.defaultReturnValue(Long.MIN_VALUE);
        for (Path entry : list(dir)) {
            Long parsed = parseKey(entry.getFileName().toString());
            if (parsed != null) {
                long key = parsed;
                newest.put(key, Math.max(newest.get(key), lastModified(entry)));
            }
        }
        LongArrayList keys = new LongArrayList(newest.keySet());
        keys.sort((a, b) -> Long.compare(newest.get(b), newest.get(a)));
        if (keys.size() > limit) {
            keys.size(limit);
        }
        return keys;
    }

    private static List<Path> list(Path dir) {
        List<Path> entries = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return entries;
        }
        try (var stream = Files.list(dir)) {
            stream.forEach(entries::add);
        } catch (IOException e) {
            FMLLog.log.debug("Could not list {}", dir, e);
        }
        return entries;
    }

    /** When this entry was last written: the newest file below it, since a directory's own time only moves when
     *  its direct children change. */
    private static long lastModified(Path path) {
        long newest = Long.MIN_VALUE;
        for (Path file : CacheRoot.filesBelow(path)) {
            try {
                FileTime time = Files.getLastModifiedTime(file);
                newest = Math.max(newest, time.toMillis());
            } catch (IOException ignored) {
                // an unreadable file cannot vote
            }
        }
        if (newest != Long.MIN_VALUE) {
            return newest;
        }
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    /** Names are the hex form of {@link Long#toHexString}, with an optional extension. */
    @Nullable
    static Long parseKey(String name) {
        int dot = name.indexOf('.');
        String hex = dot < 0 ? name : name.substring(0, dot);
        if (hex.isEmpty() || hex.length() > 16) {
            return null;
        }
        for (int i = 0; i < hex.length(); i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) {
                return null;
            }
        }
        try {
            return Long.parseUnsignedLong(hex, 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
