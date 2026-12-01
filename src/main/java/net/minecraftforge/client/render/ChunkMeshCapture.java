package net.minecraftforge.client.render;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.chunk.CompiledChunk;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.world.World;
import net.minecraftforge.client.event.ChunkLifecycle;
import net.minecraftforge.client.event.ChunkLifecycleListener;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Where finished chunk meshes go when the renderer is not OpenGL.
 *
 * <p><b>Incremental capture stream.</b> Chunk meshing workers enqueue updates and removals as chunks are built,
 * repositioned, or unloaded. The render thread drains these events on frame boundaries to incrementally update the
 * GPU arena sub-allocator without full repacking or GPU pipeline stalls.</p>
 */
public final class ChunkMeshCapture {

    private static final Logger LOGGER = LogManager.getLogger("Outlands|render");

    /** A finished chunk layer, as vanilla produced it. */
    public record Captured(int chunkX, int chunkY, int chunkZ, BlockRenderLayer layer, byte[] vertices,
                           int quadCount) {}

    /** Uniquely identifies a chunk layer mesh. */
    public record Key(int chunkX, int chunkY, int chunkZ, BlockRenderLayer layer) {}

    /** An incremental mesh event for the GPU backend. */
    public record CaptureEvent(Type type, Key key, Captured capture) {
        public enum Type { UPDATE, REMOVE, CLEAR }

        public static CaptureEvent update(Key key, Captured capture) {
            return new CaptureEvent(Type.UPDATE, key, capture);
        }

        public static CaptureEvent remove(Key key) {
            return new CaptureEvent(Type.REMOVE, key, null);
        }

        public static CaptureEvent clear() {
            return new CaptureEvent(Type.CLEAR, null, null);
        }
    }

    /** Whether captures are being kept. */
    private static volatile boolean enabled;

    /** Active chunk layer keys on the GPU backend (does NOT retain heavy vertex bytes in heap). */
    private static final java.util.Set<Key> ACTIVE_KEYS = ConcurrentHashMap.newKeySet();

    /** Incremental capture event queue consumed by the render thread. */
    private static final Queue<CaptureEvent> PENDING_EVENTS = new ConcurrentLinkedQueue<>();

    /**
     * How many events are waiting, and how many bytes their meshes hold.
     *
     * <p>Counted rather than measured: {@code ConcurrentLinkedQueue.size()} walks the queue, and this is read from a
     * report. A consumer that falls behind on a world load is the one thing here that can grow without a bound - every
     * queued event owns a vertex array - so the depth is worth reporting next to the cost.</p>
     */
    private static final AtomicLong PENDING_COUNT = new AtomicLong();
    private static final AtomicLong PENDING_BYTES = new AtomicLong();

    /** Temporary: what the capture costs on the thread that runs it, and how much of it there is. */
    private static long captureNanos;
    private static long captureQuads;
    private static int captureCount;

    private static final AtomicLong captured = new AtomicLong();
    private static final AtomicLong dropped = new AtomicLong();

    /**
     * Recycled vertex arrays, bucketed by power-of-two length.
     *
     * <p>A captured mesh is handed to the render thread and dropped as soon as it has been copied into the arena, so
     * the array lives for a few milliseconds. Without pooling, every rebuilt chunk layer allocates one: a render
     * distance of 16 rebuilds thousands of them a second while flying, and each is tens of kilobytes.</p>
     *
     * <p>Bucketed rather than exact-sized because a mesh's size changes as its chunk changes, and an exact-match pool
     * would miss almost every time. The budget bounds the memory the pool may hold; beyond it, arrays are simply
     * dropped, which is what would have happened without the pool.</p>
     */
    private static final int POOL_BUCKETS = 23;
    private static final long POOL_BUDGET_BYTES = 16L * 1024 * 1024;
    @SuppressWarnings("unchecked")
    private static final Queue<byte[]>[] POOL = new Queue[POOL_BUCKETS];
    private static final AtomicLong pooledBytes = new AtomicLong();
    private static final AtomicLong reused = new AtomicLong();

    static {
        for (int i = 0; i < POOL.length; i++) {
            POOL[i] = new ConcurrentLinkedQueue<>();
        }
    }

    private static final ChunkLifecycleListener LIFECYCLE_LISTENER = new ChunkLifecycleListener() {
        @Override
        public void onChunkUnload(World world, int chunkX, int chunkZ) {
            invalidateChunkColumn(chunkX, chunkZ);
        }

        @Override
        public void onWorldUnload(World world) {
            clear();
        }
    };

    private ChunkMeshCapture() {}

    /**
     * Turns capture on. Called by the backend when it starts.
     */
    public static void enable() {
        enabled = true;
        ChunkLifecycle.register(LIFECYCLE_LISTENER);
    }

    public static void disable() {
        enabled = false;
        ChunkLifecycle.unregister(LIFECYCLE_LISTENER);
        ACTIVE_KEYS.clear();
        PENDING_EVENTS.clear();
        PENDING_COUNT.set(0L);
        PENDING_BYTES.set(0L);
        for (Queue<byte[]> bucket : POOL) {
            bucket.clear();
        }
        pooledBytes.set(0L);
    }

    /**
     * An array holding at least {@code bytes}, preferring a recycled one.
     *
     * <p>The returned array is always at least as large as asked for: a caller writes its mesh from offset zero and
     * reads it back by its own computed length, so a longer array is simply unused tail.</p>
     *
     * <p><b>Storing and searching are deliberately different rounding.</b> An array is filed under the floor of its
     * log2, so every array in bucket <i>i</i> has length at least {@code 2^i}. A request searches from the
     * <i>ceiling</i> of its log2, so the first bucket it looks at starts at {@code 2^ceil(log2(bytes)) >= bytes}. Mixing
     * the two - filing and searching both by ceiling - puts an 18688-byte array and a 24768-byte request in the same
     * bucket, and hands out an array that is too small by a third. The exception that follows is thrown on a chunk
     * meshing worker, so the chunk silently never reaches the arena.</p>
     */
    public static byte[] acquireBuffer(int bytes) {
        // Same-bucket first, with the length actually checked: this is the common case (a chunk layer rebuilt at the
        // same size) and it is the only bucket whose contents may be too small.
        int own = floorBucket(bytes);
        byte[] candidate = POOL[own].poll();
        if (candidate != null) {
            if (candidate.length >= bytes) {
                pooledBytes.addAndGet(-candidate.length);
                reused.incrementAndGet();
                return candidate;
            }
            POOL[own].add(candidate);
        }

        // Past that bucket every array is at least 2^ceil(log2(bytes)) >= bytes, so no further check is needed.
        for (int i = ceilBucket(bytes); i < POOL.length; i++) {
            byte[] recycled = POOL[i].poll();
            if (recycled != null) {
                pooledBytes.addAndGet(-recycled.length);
                reused.incrementAndGet();
                return recycled;
            }
        }
        return new byte[bytes];
    }

    /**
     * Returns an array from {@link #acquireBuffer} once its contents have been copied out.
     *
     * <p>Callers must be done with it: the next acquirer may get the same array.</p>
     */
    public static void releaseBuffer(byte[] buffer) {
        if (buffer == null) {
            return;
        }
        int bucket = floorBucket(buffer.length);
        if (bucket >= POOL.length) {
            return;
        }
        long size = buffer.length;
        if (pooledBytes.get() + size > POOL_BUDGET_BYTES) {
            return;
        }
        pooledBytes.addAndGet(size);
        POOL[bucket].add(buffer);
    }

    /** Bucket for storing: every array in bucket i has length at least 2^i. */
    private static int floorBucket(int bytes) {
        return Math.min(POOL_BUCKETS - 1, bytes <= 0 ? 0 : 31 - Integer.numberOfLeadingZeros(bytes));
    }

    /** Bucket to start searching from: bucket i holds arrays of at least 2^i bytes. */
    private static int ceilBucket(int bytes) {
        if (bytes <= 1) {
            return 0;
        }
        return Math.min(POOL_BUCKETS - 1, 32 - Integer.numberOfLeadingZeros(bytes - 1));
    }

    /** How many arrays have been handed back out by the pool, for the log line. */
    public static long recycledBuffers() {
        return reused.get();
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** Clears all current meshes and notifies the backend to reset its arena allocations. */
    public static void clear() {
        ACTIVE_KEYS.clear();
        // Anything still queued will never reach the arena, so its array goes back to the pool rather than to the
        // collector. This is the only place a captured array is discarded without being consumed.
        CaptureEvent queued;
        while ((queued = PENDING_EVENTS.poll()) != null) {
            if (queued.capture() != null) {
                releaseBuffer(queued.capture().vertices());
            }
        }
        PENDING_EVENTS.clear();
        PENDING_COUNT.set(0L);
        PENDING_BYTES.set(0L);
        if (enabled) {
            queue(CaptureEvent.clear());
        }
    }

    private static void queue(CaptureEvent event) {
        PENDING_EVENTS.add(event);
        PENDING_COUNT.incrementAndGet();
        if (event.capture() != null) {
            PENDING_BYTES.addAndGet(event.capture().vertices().length);
        }
    }

    /** Whether there are pending capture events for the render thread. */
    public static boolean hasPendingEvents() {
        return !PENDING_EVENTS.isEmpty();
    }

    /** Drains all pending capture events. Called on the render thread. */
    public static List<CaptureEvent> drainEvents() {
        List<CaptureEvent> list = new ArrayList<>();
        CaptureEvent event;
        while ((event = PENDING_EVENTS.poll()) != null) {
            PENDING_COUNT.decrementAndGet();
            if (event.capture() != null) {
                PENDING_BYTES.addAndGet(-event.capture().vertices().length);
            }
            list.add(event);
        }
        return list;
    }

    /**
     * Removes and invalidates all layers for the chunk at (x, y, z).
     * Called when a RenderChunk moves coordinates or deletes GL resources.
     */
    public static void invalidateChunk(int x, int y, int z) {
        if (!enabled) {
            return;
        }
        for (BlockRenderLayer layer : BlockRenderLayer.values()) {
            Key key = new Key(x, y, z, layer);
            if (ACTIVE_KEYS.remove(key)) {
                queue(CaptureEvent.remove(key));
            }
        }
    }

    /**
     * Removes and invalidates all 16 render chunk sections in the column (chunkX, chunkZ).
     * Called on chunk unload.
     */
    public static void invalidateChunkColumn(int chunkX, int chunkZ) {
        if (!enabled) {
            return;
        }
        int originX = chunkX * 16;
        int originZ = chunkZ * 16;
        for (int y = 0; y < 256; y += 16) {
            invalidateChunk(originX, y, originZ);
        }
    }

    /**
     * @deprecated Meshes are streamed incrementally to the GPU backend and not retained in heap.
     */
    @Deprecated
    public static java.util.List<Captured> current() {
        return java.util.List.of();
    }

    /** How many captures have ever been taken. */
    public static long version() {
        return captured.get();
    }

    /**
     * Called from the patched {@code uploadChunk} before it picks a GL path.
     *
     * @return whether the capture took over, in which case the caller must not touch GL
     */
    public static boolean capture(BlockRenderLayer layer, BufferBuilder buffer, RenderChunk chunk,
                                  CompiledChunk compiled) {
        if (!enabled) {
            return false;
        }
        // Temporary: this runs on the render thread, from updateChunks, while the tessellation that produced the
        // buffer already ran on a chunk worker. The figure says whether moving the rest is worth anything.
        long startedAt = System.nanoTime();
        boolean result = captureMesh(layer, buffer, chunk, compiled);
        captureNanos += System.nanoTime() - startedAt;
        return result;
    }

    /** The capture's figures since the last report, and a reset. */
    public static String captureReport() {
        if (captureCount == 0) {
            return "no meshes";
        }
        String report = captureCount + " meshes, " + captureQuads + " quads, "
                + String.format(java.util.Locale.ROOT, "%.2f", captureNanos / 1_000_000.0)
                + " ms on the render thread, " + (PENDING_COUNT.get() == 0L ? "queue empty"
                        : PENDING_COUNT.get() + " queued holding " + (PENDING_BYTES.get() >> 20) + " MB");
        captureNanos = 0;
        captureQuads = 0;
        captureCount = 0;
        return report;
    }

    private static boolean captureMesh(BlockRenderLayer layer, BufferBuilder buffer, RenderChunk chunk,
                                       CompiledChunk compiled) {
        try {
            int quadCount = buffer.getVertexCount() / 4;
            CAPTURED_PER_LAYER.incrementAndGet(layer.ordinal());
            captureCount++;
            captureQuads += quadCount;
            int chunkX = chunk.getPosition().getX();
            int chunkY = chunk.getPosition().getY();
            int chunkZ = chunk.getPosition().getZ();
            Key key = new Key(chunkX, chunkY, chunkZ, layer);

            if (quadCount == 0) {
                if (ACTIVE_KEYS.remove(key)) {
                    queue(CaptureEvent.remove(key));
                    captured.incrementAndGet();
                }
                return true;
            }

            java.nio.ByteBuffer source = buffer.getByteBuffer();
            source.position(0);
            // Every mesh passes through here once, when it is built: this is where the sprites it samples are recorded.
            // The per-frame part - which of those chunks is on screen - happens in RenderGlobal.setupTerrain, because a
            // chunk that is not rebuilt for a minute is still drawn every frame.
            net.minecraftforge.client.render.terrain.SpriteAnimationGate.collect(source, quadCount, compiled::outlandsAddSprite);
            int byteLength = quadCount * net.minecraftforge.client.render.vulkan.TerrainVertexFormat.COMPACT_QUAD_SIZE;
            byte[] compactVertices = acquireBuffer(byteLength);
            net.minecraftforge.client.render.vulkan.FluidDump.maybeDump(layer, source, quadCount,
                    chunkX, chunkY, chunkZ);
            net.minecraftforge.client.render.vulkan.TerrainVertexFormat.compact(source, quadCount, compactVertices);

            Captured capture = new Captured(chunkX, chunkY, chunkZ, layer, compactVertices, quadCount);
            ACTIVE_KEYS.add(key);
            queue(CaptureEvent.update(key, capture));
            captured.incrementAndGet();

            // Also check if any other layers became empty in this compiled chunk
            if (compiled != null) {
                for (BlockRenderLayer l : BlockRenderLayer.values()) {
                    if (l != layer && compiled.isLayerEmpty(l)) {
                        Key emptyKey = new Key(chunkX, chunkY, chunkZ, l);
                        if (ACTIVE_KEYS.remove(emptyKey)) {
                            queue(CaptureEvent.remove(emptyKey));
                        }
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            dropped.incrementAndGet();
            LOGGER.error("Failed to capture a chunk mesh for {} at {}; falling back to the GL path", layer, chunk, t);
            return false;
        }
    }

    /** How many meshes have ever been captured per render layer ordinal. */
    private static final java.util.concurrent.atomic.AtomicIntegerArray CAPTURED_PER_LAYER =
            new java.util.concurrent.atomic.AtomicIntegerArray(16);

    /** The same figure, for a report that has to say whether a layer ever reached this class at all. */
    public static String capturedPerLayer() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < CAPTURED_PER_LAYER.length(); i++) {
            int n = CAPTURED_PER_LAYER.get(i);
            if (n > 0) {
                out.append(' ').append(i).append('=').append(n);
            }
        }
        return out.length() == 0 ? " none" : out.toString();
    }

    /** Diagnostics: how many captures were taken, and how many failed. */
    public static String statistics() {
        return "captured=" + captured.get() + " failed=" + dropped.get() + " active=" + ACTIVE_KEYS.size()
                + " pending=" + PENDING_EVENTS.size();
    }

    static void markLayerActiveForTest(int x, int y, int z, BlockRenderLayer layer) {
        ACTIVE_KEYS.add(new Key(x, y, z, layer));
    }

    static boolean isLayerActive(int x, int y, int z, BlockRenderLayer layer) {
        return ACTIVE_KEYS.contains(new Key(x, y, z, layer));
    }
}
