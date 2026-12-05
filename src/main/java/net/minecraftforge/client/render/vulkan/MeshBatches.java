package net.minecraftforge.client.render.vulkan;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS;
import static org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers;
import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexedIndirect;

/**
 * Visible meshes turned into indexed-indirect draws, with the two-level cache that keeps an unchanged layer free.
 *
 * <p><b>Why this is its own class.</b> The terrain path worked this out first and it is the shape every batched
 * renderer needs: per layer, per frame slot, a run of {@code VkDrawIndexedIndirectCommand} records grouped by the
 * vertex buffer they read, plus the chunk origin each command's shader receives. Two producers now want it - the
 * terrain layer and, through {@link #writer}, the API's meshes - and a third copy of the cache arithmetic would be the
 * third place for it to disagree with itself.</p>
 *
 * <p><b>The cache is two levels, and both exist because a miss costs host work.</b> Tier 1 is the per-slot GPU buffer:
 * if this slot's buffer already holds this layer's commands for this geometry and this visibility, the frame binds
 * slabs and draws without touching memory. Tier 2 is the shared host staging image: another slot may already hold the
 * same commands, and copying from staging to that slot's GPU buffer is two {@code memcpy}s instead of a rebuild. The
 * key is the geometry version (bumped when a chunk mesh changes) plus a hash of what is visible - which is why the
 * translucent layer never caches: its command order is a function of the camera.</p>
 *
 * <p><b>Written by the producer, not by the caller.</b> A producer that has work to do asks for a {@link Writer} and
 * calls {@link Writer#add}: that writes the command and the chunk origin into host staging and records which slab the
 * command belongs to. {@link #finish} then copies the staging run for one layer into the slot's GPU buffers in one go
 * per slab, and {@link #emit} issues the draws. Nothing here knows what a mesh is.</p>
 *
 * <p><b>Where the vertex buffers come from.</b> A {@link Slabs} answer: this class never touches the arena, so the
 * same commands can read an arena slab, an API mesh buffer, or anything else that can be bound at an offset.</p>
 */
public final class MeshBatches implements AutoCloseable {

    /**
     * How many layers the command ring holds.
     *
     * <p>Not {@code BlockRenderLayer.values().length}: a mod can add a layer during mod initialisation, after this
     * renderer built its buckets. Eight is twice the vanilla count and keeps the total: the ring holds the same number
     * of commands, partitioned eight ways instead of four.</p>
     */
    public static final int NUM_LAYERS = 8;

    /** Commands in the ring. One per visible chunk mesh across all layers. */
    public static final int MAX_COMMANDS = 65_536;

    /** Commands one layer may use. */
    public static final int LAYER_CAPACITY = MAX_COMMANDS / NUM_LAYERS;

    /** Size of one {@code VkDrawIndexedIndirectCommand}. */
    public static final int COMMAND_BYTES = 20;

    /** Size of the per-command chunk origin the terrain shader reads. */
    public static final int ORIGIN_BYTES = 16;

    /** Which cache answered, and therefore what the caller has to do. */
    public enum Cache {
        /** This slot's GPU buffer already holds the layer: emit and done. */
        SLOT,
        /** The shared staging image holds the layer: copy it into this slot, then emit. */
        STAGING,
        /** Nothing matched: write the commands, then {@link #finish}. */
        REBUILD
    }

    /**
     * The vertex buffers a batch binds, by slab index.
     *
     * <p>An interface rather than a reference to the terrain arena: the API's meshes bind their own buffers, and this
     * class only needs a handle per slab.</p>
     */
    public interface Slabs {
        /** The {@code VkBuffer} a command group with this slab index reads. */
        long handle(int slab);
    }

    /** One layer's draw batches: each entry is one {@code vkCmdDrawIndexedIndirect} over one slab. */
    private static final class Batches {
        private final IntArrayList slab = new IntArrayList();
        private final IntArrayList firstCommand = new IntArrayList();
        private final IntArrayList commandCount = new IntArrayList();

        void clear() {
            slab.clear();
            firstCommand.clear();
            commandCount.clear();
        }

        void add(int slabIndex, int first, int count) {
            slab.add(slabIndex);
            firstCommand.add(first);
            commandCount.add(count);
        }

        int size() {
            return slab.size();
        }

        int slab(int i) {
            return slab.getInt(i);
        }

        int firstCommand(int i) {
            return firstCommand.getInt(i);
        }

        int commandCount(int i) {
            return commandCount.getInt(i);
        }

        void removeLast() {
            if (!slab.isEmpty()) {
                slab.removeInt(slab.size() - 1);
                firstCommand.removeInt(firstCommand.size() - 1);
                commandCount.removeInt(commandCount.size() - 1);
            }
        }

        void copyFrom(Batches other) {
            clear();
            slab.addAll(other.slab);
            firstCommand.addAll(other.firstCommand);
            commandCount.addAll(other.commandCount);
        }
    }

    private final VulkanBuffer[] indirect;
    private final VulkanBuffer[] origins;
    private final java.nio.ByteBuffer hostCommands;
    private final java.nio.ByteBuffer hostOrigins;
    private final long hostCommandsAddress;
    private final long hostOriginsAddress;

    // Tier 1: this slot's GPU buffer already has the layer.
    private final boolean[][] slotValid = new boolean[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final long[][] slotGeometry = new long[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final long[][] slotVisibility = new long[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final int[][] slotDrawn = new int[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final Batches[][] slotBatches = new Batches[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];

    // Tier 2: the shared host staging image holds the layer.
    private final boolean[] stagingValid = new boolean[NUM_LAYERS];
    private final long[] stagingGeometry = new long[NUM_LAYERS];
    private final long[] stagingVisibility = new long[NUM_LAYERS];
    private final int[] stagingDrawn = new int[NUM_LAYERS];
    private final Batches[] stagingBatches = new Batches[NUM_LAYERS];

    private MeshBatches(VulkanBuffer[] indirect, VulkanBuffer[] origins) {
        this.indirect = indirect;
        this.origins = origins;
        for (int layer = 0; layer < NUM_LAYERS; layer++) {
            stagingBatches[layer] = new Batches();
            for (int slot = 0; slot < VulkanSwapchain.FRAMES_IN_FLIGHT; slot++) {
                slotBatches[slot][layer] = new Batches();
            }
        }
        this.hostCommands = java.nio.ByteBuffer.allocateDirect(MAX_COMMANDS * COMMAND_BYTES)
                .order(java.nio.ByteOrder.nativeOrder());
        this.hostOrigins = java.nio.ByteBuffer.allocateDirect(MAX_COMMANDS * ORIGIN_BYTES)
                .order(java.nio.ByteOrder.nativeOrder());
        this.hostCommandsAddress = MemoryUtil.memAddress(hostCommands);
        this.hostOriginsAddress = MemoryUtil.memAddress(hostOrigins);
    }

    /**
     * Allocates the rings and the staging image.
     *
     * <p>The GPU side is two mapped buffers per frame slot: the indirect commands and the chunk origins. Both are
     * host-visible and written by {@code memcpy} while the frame is being recorded, which is why nothing here needs a
     * staging buffer or a copy command.</p>
     */
    public static MeshBatches create(VulkanContext context, int framesInFlight) {
        VulkanBuffer[] indirect = new VulkanBuffer[framesInFlight];
        VulkanBuffer[] origins = new VulkanBuffer[framesInFlight];
        try {
            for (int slot = 0; slot < framesInFlight; slot++) {
                indirect[slot] = VulkanBuffer.createIndirect(context.device(), context,
                        (long) MAX_COMMANDS * COMMAND_BYTES);
                origins[slot] = VulkanBuffer.createChunkData(context.device(), context,
                        (long) MAX_COMMANDS * ORIGIN_BYTES);
            }
        } catch (RuntimeException e) {
            for (int slot = 0; slot < framesInFlight; slot++) {
                if (indirect[slot] != null) {
                    indirect[slot].close();
                }
                if (origins[slot] != null) {
                    origins[slot].close();
                }
            }
            throw e;
        }
        return new MeshBatches(indirect, origins);
    }

    /**
     * The device address the terrain shader reads its chunk origins through, for one slot.
     *
     * <p>Part of this class because the origins are written here: the address and the writes have to stay in step, or a
     * shader reads origins the producer thinks it has not written yet.</p>
     */
    public long originAddress(int slot) {
        return origins[slot].deviceAddress();
    }

    /** The indirect buffer one slot's draws read, for a caller that wants to inspect or barrier it. */
    public long indirectBuffer(int slot) {
        return indirect[slot].handle();
    }

    /**
     * Which cache answers for this layer, and whether the producer has to rebuild.
     *
     * <p>Split out from {@link #begin} so the decision itself can be tested without a device: it is the part with the
     * conditions, and a wrong answer either redraws stale geometry or rebuilds a layer that did not change.</p>
     */
    public static Cache decide(boolean cacheable, boolean slotValid, boolean slotGeometryMatches,
                               boolean slotVisibilityMatches, boolean stagingValid, boolean stagingGeometryMatches,
                               boolean stagingVisibilityMatches) {
        if (cacheable && slotValid && slotGeometryMatches && slotVisibilityMatches) {
            return Cache.SLOT;
        }
        if (cacheable && stagingValid && stagingGeometryMatches && stagingVisibilityMatches) {
            return Cache.STAGING;
        }
        return Cache.REBUILD;
    }

    /** The cache that answers for this layer right now, without changing anything. */
    public Cache begin(int slot, int layer, long geometryVersion, long visibilityHash, boolean cacheable) {
        return decide(cacheable,
                slotValid[slot][layer], slotGeometry[slot][layer] == geometryVersion,
                slotVisibility[slot][layer] == visibilityHash,
                stagingValid[layer], stagingGeometry[layer] == geometryVersion,
                stagingVisibility[layer] == visibilityHash);
    }

    /**
     * Copies this layer's staged commands into the slot's GPU buffers.
     *
     * <p>Tier 2's whole point: a layer another slot already built costs one {@code memcpy} per contiguous run instead
     * of a rebuild loop.</p>
     */
    /**
     * Copies a run of commands and their origins from the host staging image into a slot's GPU buffers.
     *
     * <p><b>One function on purpose.</b> The two paths that fill a slot - a rebuild ({@link #finish}) and the second
     * cache tier ({@link #copyStaged}) - used to compute their source offsets separately, and they disagreed: the
     * writer stores a layer's commands at their absolute ring position ({@code layer * LAYER_CAPACITY + n}), the tier-2
     * copy read them from there, and the rebuild path read them from the layer's own base - so a rebuild of any layer
     * above zero copied the commands of layer zero into it. Two callers, one layout, and the layout written down
     * once.</p>
     *
     * @param firstCommand the absolute ring position of the first command, which is also how the writer stored it
     * @param count        how many consecutive commands to copy
     */
    /**
     * Where command {@code index} of {@code layer} sits in the ring.
     *
     * <p>The single statement of the layout the writer and both copies follow, so a test can ask without a device.</p>
     */
    static int ringPosition(int layer, int index) {
        return layer * LAYER_CAPACITY + index;
    }

    private void copyRun(int slot, int firstCommand, int count) {
        MemoryUtil.memCopy(hostOriginsAddress + (long) firstCommand * ORIGIN_BYTES,
                origins[slot].mappedAddress() + (long) firstCommand * ORIGIN_BYTES,
                (long) count * ORIGIN_BYTES);
        MemoryUtil.memCopy(hostCommandsAddress + (long) firstCommand * COMMAND_BYTES,
                indirect[slot].mappedAddress() + (long) firstCommand * COMMAND_BYTES,
                (long) count * COMMAND_BYTES);
    }

    public void copyStaged(int slot, int layer, long geometryVersion, long visibilityHash, boolean cacheable) {
        int total = stagingDrawn[layer];
        if (total > 0) {
            copyRun(slot, layer * LAYER_CAPACITY, total);
        }
        slotBatches[slot][layer].copyFrom(stagingBatches[layer]);
        markSlot(slot, layer, total, geometryVersion, visibilityHash, cacheable);
    }

    /** How many commands this slot's buffer holds for the layer, from the cache that answered {@link #begin}. */
    public int drawnOnSlot(int slot, int layer) {
        return slotDrawn[slot][layer];
    }

    /** Hands out the writer a producer fills when the answer was {@link Cache#REBUILD}. */
    public Writer writer(int layer) {
        return new Writer(layer);
    }

    /**
     * Copies what a writer produced into the slot's GPU buffers and records both cache tiers.
     *
     * <p>The copies are per slab, because a slab is what one indirect draw reads: the commands of one slab must end up
     * contiguous in the ring, and the writer guarantees that by ordering what it writes.</p>
     */
    public void finish(int slot, int layer, Writer writer, long geometryVersion, long visibilityHash,
                       boolean cacheable) {
        stagingBatches[layer].copyFrom(writer.batches);
        stagingDrawn[layer] = writer.drawn;
        stagingGeometry[layer] = geometryVersion;
        stagingVisibility[layer] = visibilityHash;
        stagingValid[layer] = cacheable;

        for (int batch = 0; batch < writer.batches.size(); batch++) {
            int firstCommand = writer.batches.firstCommand(batch);
            int count = writer.batches.commandCount(batch);
            if (count > 0) {
                copyRun(slot, firstCommand, count);
            }
        }
        slotBatches[slot][layer].copyFrom(writer.batches);
        markSlot(slot, layer, writer.drawn, geometryVersion, visibilityHash, cacheable);
    }

    private void markSlot(int slot, int layer, int drawn, long geometryVersion, long visibilityHash,
                          boolean cacheable) {
        slotDrawn[slot][layer] = drawn;
        slotGeometry[slot][layer] = geometryVersion;
        slotVisibility[slot][layer] = visibilityHash;
        slotValid[slot][layer] = cacheable;
    }

    /**
     * Issues this layer's draws: one bind of a slab's vertex buffer and one indirect draw over its command run.
     *
     * <p>Reads the slot's batch list, so it is the same call after a cache hit and after a rebuild - which is the point
     * of keeping the list per slot rather than per cache tier.</p>
     */
    public int emit(VkCommandBuffer commandBuffer, int slot, int layer, Slabs slabs) {
        Batches batches = slotBatches[slot][layer];
        int batchCount = batches.size();
        int drawn = 0;
        if (batchCount == 0) {
            return 0;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.LongBuffer offsets = stack.mallocLong(1).put(0, 0L);
            for (int batch = 0; batch < batchCount; batch++) {
                int count = batches.commandCount(batch);
                if (count <= 0) {
                    continue;
                }
                vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(slabs.handle(batches.slab(batch))), offsets);
                vkCmdDrawIndexedIndirect(commandBuffer, indirect[slot].handle(),
                        (long) batches.firstCommand(batch) * COMMAND_BYTES, count, COMMAND_BYTES);
                drawn += count;
            }
        }
        return drawn;
    }

    /**
     * Forgets every cached layer.
     *
     * <p>Called when the geometry underneath is replaced wholesale - the arena reallocated, the world unloaded - where
     * comparing versions would only tell the cache that the geometry is stale in a way it cannot see.</p>
     */
    public void invalidateAll() {
        for (int layer = 0; layer < NUM_LAYERS; layer++) {
            stagingValid[layer] = false;
            for (int slot = 0; slot < VulkanSwapchain.FRAMES_IN_FLIGHT; slot++) {
                slotValid[slot][layer] = false;
            }
        }
    }

    /** Forgets one layer, for the same reason. */
    public void invalidate(int layer) {
        if (layer < 0 || layer >= NUM_LAYERS) {
            return;
        }
        stagingValid[layer] = false;
        for (int slot = 0; slot < VulkanSwapchain.FRAMES_IN_FLIGHT; slot++) {
            slotValid[slot][layer] = false;
        }
    }

    @Override
    public void close() {
        for (VulkanBuffer buffer : indirect) {
            if (buffer != null) {
                buffer.close();
            }
        }
        for (VulkanBuffer buffer : origins) {
            if (buffer != null) {
                buffer.close();
            }
        }
    }

    /**
     * The producer's end: writes indirect commands and chunk origins into host staging, grouped by slab.
     *
     * <p>One writer per layer per frame, and it asserts its own bounds rather than trusting the caller: overflowing the
     * layer's share of the ring would overwrite the next layer's commands, which reads as geometry flickering between
     * layers rather than as an error.</p>
     */
    public final class Writer {
        private final int layer;
        private final int firstCommand;
        private final int firstOrigin;
        private final Batches batches = new Batches();
        private int drawn;
        private boolean overflowed;
        /** The slab the open batch reads, which every command added to it has to agree with. */
        private int currentSlab = Integer.MIN_VALUE;

        private Writer(int layer) {
            this.layer = layer;
            this.firstCommand = layer * LAYER_CAPACITY;
            this.firstOrigin = layer * LAYER_CAPACITY;
        }

        /** Starts one run of commands, all reading the same slab. */
        public void beginBatch(int slab) {
            if (overflowed) {
                return;
            }
            currentSlab = slab;
            batches.add(slab, firstCommand + drawn, 0);
        }

        /**
         * Adds one indexed draw, which reads the slab its batch declared.
         *
         * <p>The slab is passed in rather than inferred so that a command added to a batch reading a different buffer is
         * refused here instead of being drawn from the wrong memory. That is not a hypothetical: the translucent
         * layer's fault was exactly a command sequence whose grouping did not match the slabs the slices live in, and
         * it looked like a picture with the wrong surfaces in front. A batch is a claim about one vertex buffer, and
         * this is the check that the claim holds.</p>
         *
         * @return {@code false} when the layer's capacity is reached, in which case the caller should stop adding and
         *         the frame draws what it has
         */
        public boolean add(int slab, int indexCount, int vertexOffset, int originX, int originY, int originZ) {
            if (currentSlab != slab) {
                throw new IllegalStateException("a command reading slab " + slab + " was added to a batch reading slab "
                        + currentSlab + ": one batch is one vertex buffer, and a batch that mixes them draws from the"
                        + " wrong memory. The runs come from drawRuns(), which cannot produce this.");
            }
            if (overflowed || drawn >= LAYER_CAPACITY) {
                overflowed = true;
                return false;
            }
            int firstOriginOfCommand = firstOrigin + drawn;
            long originAddress = hostOriginsAddress + (long) firstOriginOfCommand * ORIGIN_BYTES;
            MemoryUtil.memPutFloat(originAddress, originX);
            MemoryUtil.memPutFloat(originAddress + 4, originY);
            MemoryUtil.memPutFloat(originAddress + 8, originZ);
            MemoryUtil.memPutFloat(originAddress + 12, 0.0F);

            long commandAddress = hostCommandsAddress + (long) ringPosition(layer, drawn) * COMMAND_BYTES;
            MemoryUtil.memPutInt(commandAddress, indexCount);
            MemoryUtil.memPutInt(commandAddress + 4, 1);
            MemoryUtil.memPutInt(commandAddress + 8, 0);
            MemoryUtil.memPutInt(commandAddress + 12, vertexOffset);
            // The shader indexes the origin ring by this, which is why it is the command's position and not its slab.
            MemoryUtil.memPutInt(commandAddress + 16, firstOriginOfCommand);

            int last = batches.size() - 1;
            if (last >= 0) {
                batches.commandCount.set(last, batches.commandCount.getInt(last) + 1);
            }
            drawn++;
            return true;
        }

        /** Whether anything was added. */
        public boolean isEmpty() {
            return drawn == 0;
        }

        /** How many commands the writer holds. */
        public int drawn() {
            return drawn;
        }

        /**
         * Drops the batch last opened by {@link #beginBatch}.
         *
         * <p>A slab can end up contributing nothing - everything in it culled, or the ring full on its first
         * command - and an indirect draw of zero commands is a wasted command in the stream with a bind in front
         * of it.</p>
         */
        /** Whether the layer's capacity was reached, so the caller can say so once. */
        public boolean overflowed() {
            return overflowed;
        }
    }
}
