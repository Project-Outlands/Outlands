package net.minecraftforge.fml.common.cache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongImmutableList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongList;
import net.minecraftforge.fml.common.FMLLog;

/**
 * What the cache root remembers between launches: the format it was written in, the size it may
 * reach, and which atlas generations are still wanted.
 *
 * <p>Plain text on purpose - it is read once per launch, it has to survive being edited or
 * truncated by hand, and a cache is disposable by definition.
 *
 * <pre>
 * outlands-cache 1
 * limit 209715200
 * atlas 8f3a...
 * </pre>
 */
public record CacheManifest(int format, long limit, LongList atlasKeys) {

    public static final String FILE = "manifest";

    /** How many atlas generations to keep: the current one and the one before it. */
    public static final int ATLAS_GENERATIONS = 2;

    /** Remember {@code key} as the newest atlas generation, keeping at most {@link #ATLAS_GENERATIONS}. */
    public CacheManifest withAtlas(long key) {
        LongArrayList keys = new LongArrayList(atlasKeys.size() + 1);
        keys.add(key);
        LongIterator existing = atlasKeys.iterator();
        while (existing.hasNext()) {
            long previous = existing.nextLong();
            if (previous != key && keys.size() < ATLAS_GENERATIONS) {
                keys.add(previous);
            }
        }
        return new CacheManifest(format, limit, new LongImmutableList(keys));
    }

    @Nullable
    public static CacheManifest read(Path root) {
        Path file = root.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            int format = -1;
            long limit = CacheRoot.DEFAULT_LIMIT;
            LongArrayList keys = new LongArrayList();
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int space = trimmed.indexOf(' ');
                String key = space < 0 ? trimmed : trimmed.substring(0, space);
                String value = space < 0 ? "" : trimmed.substring(space + 1).trim();
                switch (key) {
                    case "outlands-cache" -> format = parseInt(value, -1);
                    case "limit" -> {
                        long parsed = parseLong(value, CacheRoot.DEFAULT_LIMIT);
                        limit = parsed > 0 ? parsed : CacheRoot.DEFAULT_LIMIT;
                    }
                    case "atlas" -> {
                        // written as unsigned hex; a hand-edited decimal is accepted too
                        long parsed = parseUnsignedHex(value, Long.MIN_VALUE);
                        if (parsed == Long.MIN_VALUE) {
                            parsed = parseLong(value, Long.MIN_VALUE);
                        }
                        if (parsed != Long.MIN_VALUE) {
                            keys.add(parsed);
                        }
                    }
                    default -> {
                        // a newer build may have written keys this one does not know; ignoring them is
                        // the whole reason the format is line based
                    }
                }
            }
            if (format < 0) {
                return null;
            }
            return new CacheManifest(format, limit, new LongImmutableList(keys));
        } catch (IOException | RuntimeException e) {
            FMLLog.log.debug("Unreadable cache manifest {}", file, e);
            return null;
        }
    }

    public void write(Path root) {
        StringBuilder text = new StringBuilder();
        text.append("outlands-cache ").append(format).append('\n');
        text.append("limit ").append(limit).append('\n');
        LongIterator keys = atlasKeys.iterator();
        while (keys.hasNext()) {
            text.append("atlas ").append(Long.toHexString(keys.nextLong())).append('\n');
        }
        Path file = root.resolve(FILE);
        Path temp = root.resolve(FILE + ".tmp");
        try {
            Files.createDirectories(root);
            Files.writeString(temp, text.toString());
            Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            FMLLog.log.warn("Could not write the cache manifest {}", file, e);
        }
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseUnsignedHex(String value, long fallback) {
        String text = value.startsWith("0x") || value.startsWith("0X") ? value.substring(2) : value;
        try {
            return Long.parseUnsignedLong(text, 16);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
