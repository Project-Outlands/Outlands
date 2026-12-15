package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.fml.common.cache.CacheLayout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class VulkanPipelineCacheTest {

    private static final PipelineCacheFile.Key DEVICE = new PipelineCacheFile.Key(0x1002, 0x73EF,
            (26 << 22) | (2 << 12) | 8, (1 << 22) | (4 << 12) | 354);

    @Test
    void fileLivesInThePerDeviceUserCache(@TempDir Path dir) {
        String global = System.getProperty(CacheLayout.GLOBAL_ROOT_PROPERTY);
        String enabled = System.getProperty("outlands.render.pipelineCache");
        try {
            System.setProperty(CacheLayout.GLOBAL_ROOT_PROPERTY, dir.toString());
            System.clearProperty("outlands.render.pipelineCache");

            Path file = VulkanPipelineCache.file(DEVICE);

            assertEquals(dir.resolve("vulkan").resolve(DEVICE.directory()).resolve("pipeline-cache.bin"), file);
        } finally {
            restore(CacheLayout.GLOBAL_ROOT_PROPERTY, global);
            restore("outlands.render.pipelineCache", enabled);
        }
    }

    @Test
    void disabledCacheIsMemoryOnly() {
        String enabled = System.getProperty("outlands.render.pipelineCache");
        try {
            System.setProperty("outlands.render.pipelineCache", "false");
            assertNull(VulkanPipelineCache.file(DEVICE));
        } finally {
            restore("outlands.render.pipelineCache", enabled);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
