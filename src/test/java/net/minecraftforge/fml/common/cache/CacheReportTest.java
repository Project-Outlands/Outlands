package net.minecraftforge.fml.common.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheReportTest {

    @Test
    void reportsEachNamespaceInOrder(@TempDir Path dir) throws IOException {
        CacheLayout root = CacheLayout.at(dir.resolve("cache"));
        CacheFiles.writeAtomic(root.namespace("scan").resolve("a"), new byte[2048]);
        CacheFiles.writeAtomic(root.namespace("assets").resolve("b"), new byte[3]);

        String line = CacheReport.line("instance", root, "scan", "assets", "missing");

        assertTrue(line.startsWith("cache: instance scan 2KB, assets 3B, missing 0B"), line);
    }

    @Test
    void formatsBinaryUnits() {
        assertEquals("0B", CacheReport.format(0));
        assertEquals("1023B", CacheReport.format(1023));
        assertEquals("1KB", CacheReport.format(1024));
        assertEquals("1MB", CacheReport.format(1024 * 1024));
        assertEquals("1.0GB", CacheReport.format(1024 * 1024 * 1024));
    }
}
