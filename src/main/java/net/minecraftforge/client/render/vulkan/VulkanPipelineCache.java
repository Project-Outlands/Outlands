package net.minecraftforge.client.render.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCreatePipelineCache;
import static org.lwjgl.vulkan.VK10.vkDestroyPipelineCache;
import static org.lwjgl.vulkan.VK10.vkGetPipelineCacheData;

/**
 * The device's pipeline cache, kept across runs.
 *
 * <p><b>What it buys.</b> A graphics pipeline's shader is compiled and its state validated the first time it is created,
 * and that cost is paid during the frame that first asks for it - which is the visible stutter when a new kind of
 * geometry appears. The driver can keep its half of that work in a cache blob; with one, the second run starts where the
 * first one ended. It is the cheapest thing in the backend's plan because nothing else changes: the pipelines are the
 * same pipelines, created the same way, with a handle passed to a parameter that was already there.</p>
 *
 * <p><b>Why the file is keyed on the device.</b> A cache blob is driver-private bytes. Cross-device writes,
 * driver updates and Vulkan version changes all mean "these bytes are for a different compiled program", and no driver
 * reports that as an error - it validates what it can and may hand back a pipeline that behaves wrongly. So the file
 * carries the four properties a blob is only valid for and is discarded on any mismatch; see {@link PipelineCacheFile}.</p>
 *
 * <p><b>Written at shutdown, read at startup.</b> The cache only grows while the game runs, so a single save on the way
 * out captures everything; writing it per creation would cost a driver query and a file write per pipeline for bytes
 * that would have been written anyway. The cost of a lost save - the process killed, a crash - is one run of
 * compilation, which is exactly what happens today with no cache at all.</p>
 */
final class VulkanPipelineCache {

    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger("Outlands|render");

    /**
     * Where the cache lives, relative to the game directory.
     *
     * <p><b>Why a dot-directory and not {@code config/}.</b> Three kinds of file live beside a Minecraft installation and
     * they are told apart by where they go: {@code config/} is what a user edits - the mappings directory next door is
     * documented as "where a user can drop a mapping file" - {@code logs/} is what a run reports, and derived state that
     * a user never opens and may simply delete lives in a dot-directory at the root. That last one is the ecosystem's own
     * convention rather than an invention here: {@code .fml}, {@code .fabric}, {@code .mixin.out} are all the same
     * shape. A driver-private blob under {@code config/} would be backed up and shared with settings it has nothing to do
     * with, and the first thing anybody would try - copying a working config to another machine - is exactly what the
     * header has to reject.</p>
     *
     * <p>So the rule for a user is one sentence: deleting {@code .outlands/} resets everything the renderer derived.</p>
     */
    static final String FILE = ".outlands/pipeline-cache.bin";

    /**
     * Where this run keeps its cache, or {@code null} for memory only.
     *
     * <p>The switch exists because a cache file is per-machine state that survives reinstalls: when the renderer
     * misbehaves and the cache is a suspect, {@code -Doutlands.render.pipelineCache=false} rules it in or out in one run
     * without deleting anything. Off means the same thing as a first run - the cache still works within the session.</p>
     */
    static Path file() {
        return Boolean.getBoolean("outlands.render.pipelineCache")
                || System.getProperty("outlands.render.pipelineCache") == null
                ? Path.of(FILE)
                : null;
    }

    private final VkDevice device;
    private final long handle;
    private final Path file;
    private final PipelineCacheFile.Key key;
    /** How many bytes were loaded, for the report; zero when the run started from nothing. */
    private final int loadedBytes;
    private final String loadedNote;
    private boolean closed;

    private VulkanPipelineCache(VkDevice device, long handle, Path file, PipelineCacheFile.Key key,
                                int loadedBytes, String loadedNote) {
        this.device = device;
        this.handle = handle;
        this.file = file;
        this.key = key;
        this.loadedBytes = loadedBytes;
        this.loadedNote = loadedNote;
    }

    /**
     * Creates the device's cache, seeded from the file if it belongs to this device.
     *
     * @param properties the device properties the cache is keyed on, already queried where the device was made
     * @param file       the file to read and later write, or {@code null} to keep the cache in memory only
     */
    static VulkanPipelineCache create(VkDevice device, VkPhysicalDeviceProperties properties, Path file) {
        PipelineCacheFile.Key key = new PipelineCacheFile.Key(properties.vendorID(), properties.deviceID(),
                properties.driverVersion(), properties.apiVersion());
        byte[] payload = new byte[0];
        String note = "no cache file yet";
        if (file != null) {
            try {
                if (Files.exists(file)) {
                    PipelineCacheFile.Loaded loaded = PipelineCacheFile.decode(Files.readAllBytes(file), key);
                    if (loaded.accepted()) {
                        payload = loaded.payload();
                        note = "loaded";
                    } else {
                        note = "discarded: " + loaded.refused();
                    }
                }
            } catch (IOException e) {
                // A cache that cannot be read is not a reason to fail the backend: the run simply starts as if there
                // was no cache, which is the state every run was in before this existed.
                note = "discarded: " + e;
            }
        }
        long handle = createHandle(device, payload);
        return new VulkanPipelineCache(device, handle, file, key, payload.length, note);
    }

    private static long createHandle(VkDevice device, byte[] initialData) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineCacheCreateInfo info = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
            if (initialData.length > 0) {
                // pInitialData carries initialDataSize with it, which is why there is no setter for the size alone.
                ByteBuffer data = stack.malloc(initialData.length);
                data.put(initialData).flip();
                info.pInitialData(data);
            }
            LongBuffer out = stack.mallocLong(1);
            int status = vkCreatePipelineCache(device, info, null, out);
            if (status != VK_SUCCESS) {
                // Not fatal: a device that refuses its own cache can still be drawn with, one pipeline at a time.
                return VK_NULL_HANDLE;
            }
            return out.get(0);
        }
    }

    /** The handle to pass to {@code vkCreateGraphicsPipelines} / {@code vkCreateComputePipelines}. */
    long handle() {
        return handle;
    }

    /** One line for the startup log: whether a cache was used, and why not when it was not. */
    String report() {
        if (handle == VK_NULL_HANDLE) {
            return "pipeline cache: this device would not create one (" + key + "); every run compiles from scratch";
        }
        if (loadedBytes > 0) {
            return "pipeline cache: " + loadedBytes + " bytes (" + loadedNote + ") for " + key;
        }
        return "pipeline cache: starting empty (" + loadedNote + ") for " + key;
    }

    /**
     * Asks the driver for the cache's bytes and writes them.
     *
     * @return the number of bytes written, or zero when there was nothing to write
     */
    private int save(Path path) {
        byte[] data = data();
        if (data.length == 0) {
            return 0;
        }
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.write(path, PipelineCacheFile.encode(key, data));
        } catch (IOException | RuntimeException e) {
            // A read-only installation, a full disk, a path somebody made a directory: none of these is a reason to
            // fail the shutdown of the game. The cost of not writing is that the next run compiles again, which is
            // exactly what every run did before this existed.
            LOGGER.warn("pipeline cache: could not write {}: {}", path, e.toString());
            return 0;
        }
        return data.length;
    }

    /** The driver's bytes, asked for in two calls because the size is only known from the first. */
    private byte[] data() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // size_t, not int: LWJGL types the size pointer as a PointerBuffer because the C field is a size_t, and
            // passing an IntBuffer writes half of it and reads garbage back.
            PointerBuffer size = stack.mallocPointer(1);
            if (vkGetPipelineCacheData(device, handle, size, null) != VK_SUCCESS) {
                return new byte[0];
            }
            long length = size.get(0);
            if (length <= 0 || length > Integer.MAX_VALUE) {
                return new byte[0];
            }
            ByteBuffer out = stack.malloc((int) length);
            if (vkGetPipelineCacheData(device, handle, size, out) != VK_SUCCESS) {
                return new byte[0];
            }
            byte[] bytes = new byte[out.remaining()];
            out.get(bytes);
            return bytes;
        }
    }

    /**
     * Writes the cache and destroys the device object.
     *
     * <p>The save happens here rather than from a shutdown hook because a hook races {@code vkDestroyDevice}: the
     * handle would be gone or, worse, reused. Called by the context before the device goes.</p>
     *
     * @return the number of bytes written, for the closing report
     */
    int close() {
        if (closed) {
            return 0;
        }
        closed = true;
        int written = 0;
        if (handle != VK_NULL_HANDLE) {
            if (file != null) {
                written = save(file);
            }
            vkDestroyPipelineCache(device, handle, null);
        }
        return written;
    }
}
