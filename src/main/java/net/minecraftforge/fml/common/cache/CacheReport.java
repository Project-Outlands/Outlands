package net.minecraftforge.fml.common.cache;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** One-line cache sizing for startup and shutdown reports. */
public final class CacheReport {

    private CacheReport() {}

    /** Formats one cache space, for example {@code cache: instance scan 18MB, assets 124MB}. */
    public static String line(String space, CacheLayout root, String... namespaces) {
        Map<String, Long> sizes = new LinkedHashMap<>();
        for (String namespace : namespaces) {
            Path path = root.namespace(namespace).root();
            sizes.put(namespace, CacheFiles.sizeOf(path));
        }
        StringBuilder line = new StringBuilder("cache: ").append(space);
        boolean first = true;
        for (Map.Entry<String, Long> entry : sizes.entrySet()) {
            line.append(first ? " " : ", ").append(entry.getKey()).append(' ').append(format(entry.getValue()));
            first = false;
        }
        return line.toString();
    }

    /** Short binary units; the report is deliberately approximate. */
    public static String format(long bytes) {
        if (bytes < 1024L) {
            return bytes + "B";
        }
        if (bytes < 1024L * 1024L) {
            return (bytes >> 10) + "KB";
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return (bytes >> 20) + "MB";
        }
        return String.format(java.util.Locale.ROOT, "%.1fGB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}
