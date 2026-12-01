package net.minecraftforge.client.render.vulkan;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.render.ChunkMeshCapture;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdBindDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdBindPipeline;
import static org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers;
import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexed;
import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexedIndirect;
import static org.lwjgl.vulkan.VK10.vkCmdPushConstants;

/**
 * The {@code terrain.layer} phase.
 *
 * <p><b>Arena Sub-allocation:</b> Chunks are sub-allocated from a 128MB vertex arena pool. A single static shared
 * quad index buffer is bound once per layer, and draw calls supply the chunk's base vertex offset directly.</p>
 *
 * <p><b>Incremental updates:</b> New and modified chunk meshes are streamed directly to allocated slots in mapped
 * VRAM without full-terrain rebuilds or GPU device idle stalls.</p>
 */
final class VulkanTerrainLayer implements AutoCloseable {

    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger("Outlands|render");

    private final VkDevice device;
    private final VulkanContext context;
    private final VulkanPipeline pipeline;
    private final VulkanPipeline translucentPipeline;
    private final VulkanDescriptors descriptors;
    private final VulkanTextures textures;
    private final TerrainArenaPool arenaPool;

    /**
     * How many render layers the terrain path can hold, which is not what
     * {@code BlockRenderLayer.values().length} answers at startup.
     *
     * <p>A mod can add a layer - OpenMods' {@code custom_render_layers} does, and OpenBlocks draws its sky block in
     * one - but that happens during mod initialisation, after this renderer has built its buckets. Sizing them from
     * the vanilla count therefore indexed an array of four with four, and a fifth layer was either dropped in silence
     * or threw on the render thread. Eight is twice the vanilla count and the same total: the indirect buffer keeps
     * its {@link #MAX_INDIRECT_CAPACITY} commands, partitioned eight ways instead of four.</p>
     */
    static final int NUM_LAYERS = 8;
    static final int MAX_INDIRECT_CAPACITY = 65_536;
    static final int LAYER_CAPACITY = MAX_INDIRECT_CAPACITY / NUM_LAYERS; // 8,192 per layer

    private final VulkanBuffer[] indirectBuffers;
    private final VulkanBuffer[] chunkOffsetBuffers;
    private IntArrayList[] slabBuckets;

    // Temporal cache management
    private final long[] geometryVersion = new long[NUM_LAYERS];

    // Tier 1: Per-slot GPU buffer cache (direct dispatch without memory touching)
    private final boolean[][] slotCacheValid = new boolean[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final long[][] slotGeometryVersion = new long[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final long[][] slotVisibilityHash = new long[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final int[][] slotDrawnTotal = new int[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];
    private final Batches[][] slotBatches = new Batches[VulkanSwapchain.FRAMES_IN_FLIGHT][NUM_LAYERS];

    // Tier 2: Shared host staging buffer cache (fast memcpy across slots without map lookups or formatting)
    private final boolean[] stagingCacheValid = new boolean[NUM_LAYERS];
    private final long[] stagingGeometryVersion = new long[NUM_LAYERS];
    private final long[] stagingVisibilityHash = new long[NUM_LAYERS];
    private final int[] stagingDrawnTotal = new int[NUM_LAYERS];
    private final Batches[] stagingBatches = new Batches[NUM_LAYERS];

    /**
     * One layer's GPU draw batches: each entry is one {@code vkCmdDrawIndexedIndirect} over one arena slab.
     *
     * <p>Grown on demand rather than sized to a constant. The previous fixed ceiling was 32, and a layer that needed
     * more silently kept the first 32 batches - the draws for the remaining slabs were issued while the frame was
     * built and then forgotten, so they disappeared on the next cache hit. A fragmented arena is exactly when this
     * happens, which made it look like whole chunks flickering away.</p>
     */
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

        void copyFrom(Batches other) {
            clear();
            slab.addAll(other.slab);
            firstCommand.addAll(other.firstCommand);
            commandCount.addAll(other.commandCount);
        }
    }

    private final Map<ChunkMeshCapture.Key, TerrainSlice> activeSlices = new HashMap<>();
    @SuppressWarnings("unchecked")
    private final List<TerrainSlice>[] layerSlices = new List[NUM_LAYERS];
    @SuppressWarnings("unchecked")
    private final Long2ObjectOpenHashMap<TerrainSlice>[] layerSliceMaps = new Long2ObjectOpenHashMap[NUM_LAYERS];
    private final ByteBuffer hostChunkOffsetStaging;
    private final ByteBuffer hostIndirectStaging;
    private final long hostOffsetStagingAddr;
    private final long hostIndirectStagingAddr;

    /** Where the current buffers came from: null while no chunks are loaded. */
    private String source;

    /** Draws the last frame issued. */
    private int drawCount;
    /** Scratch for the per-chunk matrix. */
    private final Matrix4f chunkMatrix = new Matrix4f();
    /** Scratch for the camera the frame hands over. */
    private final java.nio.FloatBuffer cameraScratch = java.nio.ByteBuffer.allocateDirect(64)
            .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
    /** Scratch for the 6 frustum planes (6 planes * 4 components = 24 floats). */
    private final float[] frustumPlanes = new float[24];
    private final List<TerrainSlice> translucentSortedList = new ArrayList<>();
    private double cameraX, cameraY, cameraZ;
    private final java.util.Comparator<TerrainSlice> translucentComparator = (a, b) -> {
        double dxA = a.originX() + 8.0 - cameraX;
        double dyA = a.originY() + 8.0 - cameraY;
        double dzA = a.originZ() + 8.0 - cameraZ;
        double distA = dxA * dxA + dyA * dyA + dzA * dzA;

        double dxB = b.originX() + 8.0 - cameraX;
        double dyB = b.originY() + 8.0 - cameraY;
        double dzB = b.originZ() + 8.0 - cameraZ;
        double distB = dxB * dxB + dyB * dyB + dzB * dzB;

        return Double.compare(distB, distA);
    };

    private VulkanTerrainLayer(VkDevice device, VulkanContext context, VulkanPipeline pipeline,
                               VulkanPipeline translucentPipeline,
                               VulkanDescriptors descriptors, VulkanTextures textures,
                               TerrainArenaPool arenaPool,
                               VulkanBuffer[] indirectBuffers,
                               VulkanBuffer[] chunkOffsetBuffers) {
        this.device = device;
        this.context = context;
        this.pipeline = pipeline;
        this.translucentPipeline = translucentPipeline;
        this.descriptors = descriptors;
        this.textures = textures;
        this.arenaPool = arenaPool;
        this.indirectBuffers = indirectBuffers;
        this.chunkOffsetBuffers = chunkOffsetBuffers;
        for (int i = 0; i < layerSlices.length; i++) {
            layerSlices[i] = new ArrayList<>();
            layerSliceMaps[i] = new Long2ObjectOpenHashMap<>();
            stagingBatches[i] = new Batches();
            for (int s = 0; s < VulkanSwapchain.FRAMES_IN_FLIGHT; s++) {
                slotBatches[s][i] = new Batches();
            }
        }
        this.hostChunkOffsetStaging = ByteBuffer.allocateDirect(MAX_INDIRECT_CAPACITY * 16)
                .order(java.nio.ByteOrder.nativeOrder());
        this.hostIndirectStaging = ByteBuffer.allocateDirect(MAX_INDIRECT_CAPACITY * 20)
                .order(java.nio.ByteOrder.nativeOrder());
        this.hostOffsetStagingAddr = MemoryUtil.memAddress(hostChunkOffsetStaging);
        this.hostIndirectStagingAddr = MemoryUtil.memAddress(hostIndirectStaging);
        this.source = "none";
    }

    /** How many indexed draws the last frame issued. */
    int drawCount() {
        return drawCount;
    }

    /** What the current mesh came from, for diagnostics. */
    String source() {
        return source;
    }

    TerrainArenaPool arenaPool() {
        return arenaPool;
    }

    int activeSliceCount() {
        return activeSlices.size();
    }

    static VulkanTerrainLayer create(VulkanContext context, int colorFormat, int depthFormat,
                                     VulkanDescriptors descriptors, VulkanTextures textures) {
        VkDevice device = context.device();
        VulkanShader vertex = VulkanShader.load(device, "/assets/outlands/shaders/terrain.vert.spv");
        VulkanShader fragment = VulkanShader.load(device, "/assets/outlands/shaders/terrain.frag.spv");
        VulkanPipeline pipeline;
        VulkanPipeline translucentPipeline;
        try {
            pipeline = VulkanPipeline.createTerrain(device, vertex, fragment, colorFormat, depthFormat,
                    descriptors.pipelineLayout(), descriptors.layout(), VulkanPipeline.PipelineState.terrain());
            translucentPipeline = VulkanPipeline.createTerrain(device, vertex, fragment, colorFormat, depthFormat,
                    descriptors.pipelineLayout(), descriptors.layout(), VulkanPipeline.PipelineState.translucentTerrain());
        } finally {
            vertex.close();
            fragment.close();
        }

        TerrainArenaPool arenaPool;
        try {
            arenaPool = new TerrainArenaPool(device, context, VulkanSwapchain.FRAMES_IN_FLIGHT);
        } catch (RuntimeException e) {
            pipeline.close();
            translucentPipeline.close();
            throw e;
        }

        VulkanBuffer[] indirectBuffers = new VulkanBuffer[VulkanSwapchain.FRAMES_IN_FLIGHT];
        VulkanBuffer[] chunkOffsetBuffers = new VulkanBuffer[VulkanSwapchain.FRAMES_IN_FLIGHT];
        try {
            for (int slot = 0; slot < VulkanSwapchain.FRAMES_IN_FLIGHT; slot++) {
                indirectBuffers[slot] = VulkanBuffer.createIndirect(device, context, (long) MAX_INDIRECT_CAPACITY * 20L);
                chunkOffsetBuffers[slot] = VulkanBuffer.createChunkData(device, context, (long) MAX_INDIRECT_CAPACITY * 16L);
            }
        } catch (RuntimeException e) {
            for (int slot = 0; slot < VulkanSwapchain.FRAMES_IN_FLIGHT; slot++) {
                if (indirectBuffers[slot] != null) indirectBuffers[slot].close();
                if (chunkOffsetBuffers[slot] != null) chunkOffsetBuffers[slot].close();
            }
            arenaPool.close();
            pipeline.close();
            translucentPipeline.close();
            throw e;
        }

        return new VulkanTerrainLayer(device, context, pipeline, translucentPipeline, descriptors, textures, arenaPool,
                indirectBuffers, chunkOffsetBuffers);
    }

    /** The descriptor set for the atlas, resolved by the frame before the rendering instance opened. */
    private long resolvedTexture;

    /** The descriptor set for {@link #atlasTexture()}, resolved once per frame before the instance opens. */
    void setDescriptorSet(long descriptorSet) {
        this.resolvedTexture = descriptorSet;
    }

    /** The block atlas this layer samples, as the game's texture handle. */
    static int atlasTexture() {
        net.minecraft.client.renderer.texture.TextureMap map =
                net.minecraft.client.Minecraft.getMinecraft().getTextureMapBlocks();
        return map == null ? 0 : map.getGlTextureId();
    }

    /**
     * Draws one layer's chunks with the program a mod bound around it.
     *
     * <p><b>What differs from the fixed path.</b> The program brings its own pipeline layout, uniform block and
     * samplers, so {@code VulkanPrograms.record} binds all of that; what it cannot do per chunk is push the chunk
     * offset, and an indirect draw has no way to vary a push constant - hence one draw per chunk here. The vertex and
     * index buffers are the same arena and the same shared quad indices the MDI path uses.</p>
     *
     * <p>{@code flippedWinding} is the window's answer: this layer is drawn into the frame's current target, which for
     * every case in the pack is the window. A program layer drawn into a target would need that target's flip, and
     * there is no such case to test against yet.</p>
     */
    private int recordProgramSlices(VkCommandBuffer commandBuffer, int slot, int layer,
                                    net.minecraftforge.client.render.vertex.DrawState programState,
                                    VulkanPrograms programs, ByteBuffer constants,
                                    List<TerrainSlice> renderSlices, int count, int held, int visible,
                                    boolean cullFrustum) {
        if (programs == null) {
            net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce("terrain program",
                    "a layer was drawn under a shader program and no program cache is installed, so the layer cannot be"
                            + " drawn at all");
            return 0;
        }
        // One line per (program, layer) for the whole session: a program-bearing layer is rare, and what this answers -
        // was the geometry submitted, and which texture did the sampler resolve to - is exactly what cannot be told
        // from the picture afterwards.
        if (TRACE_ONCE.add("program " + programState.program().id())) {
            StringBuilder units = new StringBuilder();
            int[] samplers = programState.programSamplers();
            for (int i = 0; i < samplers.length; i++) {
                units.append(' ').append(i).append('=').append(samplers[i]);
            }
            String[] resolved = new String[samplers.length];
            for (int i = 0; i < samplers.length; i++) {
                VulkanTextures.ImageBinding binding = textures == null ? null
                        : textures.binding(samplers[i], commandBuffer, slot);
                resolved[i] = i + "=" + (binding == null ? "none" : binding.view() + "/" + binding.sampler());
            }
            LOGGER.info("terrain program trace: program={} layer={} slices={} visible={} alphaTest={} depth={} "
                            + "blend={} cull={} held={} samplerUnits:{} boundViews:{} capturedLayers:{}",
                    programState.program().id(), layer, count, visible,
                    programState.alphaTest(), programState.depthTest(), programState.blend(), programState.cull(),
                    held, units, String.join(" ", resolved),
                    net.minecraftforge.client.render.ChunkMeshCapture.capturedPerLayer());
        }
        // The layer's matrix, taken before the program's own push overwrites the block: it maps *world* coordinates
        // to clip space, which is what the compact vertices plus the per-chunk offset produce. The program's draw
        // state carries the game's own model-view, which in this phase is camera-relative - vanilla translates each
        // chunk as it draws it - so using that one put the geometry a render distance away from the camera and the
        // layer drew nothing visible at all.
        java.nio.ByteBuffer layerMvp = org.lwjgl.system.MemoryUtil.memAlloc(64);
        try {
            for (int i = 0; i < 64; i++) {
                layerMvp.put(i, constants.get(i));
            }
            VulkanPipeline pipeline = programs.record(commandBuffer, slot, programState,
                    VulkanPipeline.VK10Topology.TRIANGLE_LIST, false, constants, true);
            if (pipeline == null) {
                return 0;
            }
            layerMvp.position(0).limit(64);
            vkCmdPushConstants(commandBuffer, pipeline.layout(),
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, layerMvp);
            return recordProgramSlices(commandBuffer, slot, pipeline, programState, renderSlices, count, cullFrustum);
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(layerMvp);
        }
    }

    /** The per-chunk draws themselves, once the program's pipeline and matrix are bound. */
    private int recordProgramSlices(VkCommandBuffer commandBuffer, int slot, VulkanPipeline pipeline,
                                    net.minecraftforge.client.render.vertex.DrawState programState,
                                    List<TerrainSlice> renderSlices, int count, boolean cullFrustum) {
        vkCmdBindIndexBuffer(commandBuffer, arenaPool.indexBuffer().handle(), 0L,
                org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
        long boundSlab = -1L;
        int drawn = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer chunkOffset = stack.malloc(16);
            for (int i = 0; i < count; i++) {
                TerrainSlice slice = renderSlices.get(i);
                if (cullFrustum && !isBoxInFrustum(slice.originX() - 1.0f, slice.originY() - 1.0f,
                        slice.originZ() - 1.0f, slice.originX() + 17.0f, slice.originY() + 17.0f,
                        slice.originZ() + 17.0f)) {
                    continue;
                }
                if (slice.slabIndex() != boundSlab) {
                    // One buffer per slab in the arena; binding is per slab rather than per chunk.
                    boundSlab = slice.slabIndex();
                    vkCmdBindVertexBuffers(commandBuffer, 0,
                            stack.longs(arenaPool.slab(slice.slabIndex()).buffer().handle()),
                            stack.longs(0L));
                }
                // The shader's own prologue reads the chunk's offset from the push block at byte 64 - the first field
                // after the matrix every terrain draw already sends.
                chunkOffset.clear();
                chunkOffset.putFloat(0, (float) slice.originX());
                chunkOffset.putFloat(4, (float) slice.originY());
                chunkOffset.putFloat(8, (float) slice.originZ());
                chunkOffset.putFloat(12, 0.0f);
                vkCmdPushConstants(commandBuffer, pipeline.layout(),
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 64, chunkOffset);
                vkCmdDrawIndexed(commandBuffer, slice.indexCount(), 1, 0, slice.vertexOffset(), 0);
                drawn++;
            }
        }
        return drawn;
    }

    private static final java.util.Set<String> TRACE_ONCE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static long chunkPosKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (long) (z & 0x3FFFFFF);
    }

    private void invalidateLayerCache(int layer) {
        if (layer >= 0 && layer < NUM_LAYERS) {
            geometryVersion[layer]++;
            invalidateCacheEntries(layer);
        }
    }

    private void invalidateCacheEntries(int layer) {
        stagingCacheValid[layer] = false;
        stagingBatches[layer].clear();
        for (int s = 0; s < VulkanSwapchain.FRAMES_IN_FLIGHT; s++) {
            slotCacheValid[s][layer] = false;
            slotBatches[s][layer].clear();
        }
    }

    private void invalidateAllCaches() {
        for (int l = 0; l < NUM_LAYERS; l++) {
            geometryVersion[l]++;
            invalidateCacheEntries(l);
        }
    }

    static long hashVisibleChunks(LongArrayList list) {
        if (list == null || list.isEmpty()) {
            return 0L;
        }
        int size = list.size();
        long[] elements = list.elements();
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < size; i++) {
            h ^= elements[i];
            h *= 1099511628211L;
        }
        return h;
    }

    static long hashFrustum(float[] planes, double vx, double vy, double vz) {
        long h = 0xcbf29ce484222325L;
        for (float f : planes) {
            h ^= Float.floatToIntBits(f);
            h *= 1099511628211L;
        }
        h ^= Double.doubleToLongBits(vx);
        h *= 1099511628211L;
        h ^= Double.doubleToLongBits(vy);
        h *= 1099511628211L;
        h ^= Double.doubleToLongBits(vz);
        h *= 1099511628211L;
        return h;
    }

    private void addSlice(TerrainSlice slice) {
        if (slice.layer() < 0 || slice.layer() >= layerSlices.length) {
            // Geometry for a layer this renderer has no bucket for. Arriving here would have been an
            // ArrayIndexOutOfBoundsException on the render thread, which the frame handler turns into "stopping
            // presentation" - a black screen for a missing layer.
            net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                    "chunk layer " + slice.layer(),
                    "the mesh belongs to a render layer beyond the " + layerSlices.length + " buckets this renderer has,"
                            + " so it is dropped rather than indexed with");
            return;
        }
        List<TerrainSlice> list = layerSlices[slice.layer()];
        slice.setLayerListIndex(list.size());
        list.add(slice);
        activeSlices.put(new ChunkMeshCapture.Key(slice.originX(), slice.originY(), slice.originZ(),
                net.minecraft.util.BlockRenderLayer.values()[slice.layer()]), slice);
        layerSliceMaps[slice.layer()].put(chunkPosKey(slice.originX(), slice.originY(), slice.originZ()), slice);
        invalidateLayerCache(slice.layer());
    }

    private void removeSlice(TerrainSlice slice) {
        List<TerrainSlice> list = layerSlices[slice.layer()];
        int idx = slice.layerListIndex();
        int lastIdx = list.size() - 1;
        if (idx >= 0 && idx <= lastIdx) {
            if (idx != lastIdx) {
                TerrainSlice last = list.get(lastIdx);
                list.set(idx, last);
                last.setLayerListIndex(idx);
            }
            list.remove(lastIdx);
        } else {
            list.remove(slice);
        }
        slice.setLayerListIndex(-1);
        layerSliceMaps[slice.layer()].remove(chunkPosKey(slice.originX(), slice.originY(), slice.originZ()));
        invalidateLayerCache(slice.layer());
    }

    private void ensureSlabBuckets(int count) {
        if (slabBuckets == null || slabBuckets.length < count) {
            IntArrayList[] newBuckets = new IntArrayList[count];
            if (slabBuckets != null) {
                System.arraycopy(slabBuckets, 0, newBuckets, 0, slabBuckets.length);
            }
            for (int i = slabBuckets == null ? 0 : slabBuckets.length; i < count; i++) {
                newBuckets[i] = new IntArrayList();
            }
            slabBuckets = newBuckets;
        }
    }

    /**
     * Prepares terrain for the frame in flight. Called right after the fence for {@code slot} has signaled.
     *
     * <p>Frees allocations that were retired when this slot was last rendered, and processes any incremental
     * chunk mesh updates and removals from worker threads.</p>
     */
    void prepareFrame(int slot) {
        drawCount = 0;
        if (arenaPool == null) {
            return;
        }
        arenaPool.releaseSlot(slot);

        if (!ChunkMeshCapture.hasPendingEvents()) {
            return;
        }

        List<ChunkMeshCapture.CaptureEvent> events = ChunkMeshCapture.drainEvents();
        for (ChunkMeshCapture.CaptureEvent event : events) {
            switch (event.type()) {
                case CLEAR -> {
                    for (TerrainSlice slice : activeSlices.values()) {
                        arenaPool.retire(slice.allocation(), slot);
                    }
                    activeSlices.clear();
                    for (List<TerrainSlice> list : layerSlices) {
                        list.clear();
                    }
                    for (Long2ObjectOpenHashMap<TerrainSlice> map : layerSliceMaps) {
                        map.clear();
                    }
                    invalidateAllCaches();
                }
                case REMOVE -> {
                    TerrainSlice old = activeSlices.remove(event.key());
                    if (old != null) {
                        removeSlice(old);
                        arenaPool.retire(old.allocation(), slot);
                    }
                }
                case UPDATE -> {
                    TerrainSlice old = activeSlices.remove(event.key());
                    if (old != null) {
                        removeSlice(old);
                        arenaPool.retire(old.allocation(), slot);
                    }
                    ChunkMeshCapture.Captured cap = event.capture();
                    if (cap != null && cap.quadCount() > 0) {
                        int byteSize = cap.quadCount() * TerrainVertexFormat.COMPACT_QUAD_SIZE;
                        TerrainArenaPool.Allocation alloc = arenaPool.allocate(byteSize);
                        // The capture produces the compact layout already, so this is a straight copy of its first
                        // byteSize bytes. (The array may be longer than the mesh: it comes from a size-bucketed pool.)
                        arenaPool.upload(alloc, cap.vertices(), byteSize);
                        ChunkMeshCapture.releaseBuffer(cap.vertices());
                        TerrainSlice slice = new TerrainSlice(
                                alloc.slabIndex(),
                                alloc.offset(),
                                alloc.offset() / TerrainVertexFormat.COMPACT_STRIDE,
                                cap.quadCount(),
                                cap.quadCount() * 6,
                                cap.chunkX(), cap.chunkY(), cap.chunkZ(),
                                cap.layer().ordinal(),
                                alloc
                        );
                        addSlice(slice);
                    }
                }
            }
        }
        events.clear();
        source = activeSlices.size() + " active chunk layers across " + arenaPool.slabCount() + " slabs";
    }

    /**
     * Records one render layer's chunks, at the point in the frame where the game asked for that layer.
     */
    void recordLayer(VkCommandBuffer commandBuffer, int slot, float[] cameraMatrix, int layer) {
        recordLayer(commandBuffer, slot, cameraMatrix, layer, 0.0, 0.0, 0.0, 0, 0.0f, 1.0f, 1.0f, null, null,
                false, 0.1f, 516, null, null);
    }

    /**
     * Records one render layer's chunks with camera viewpoint coordinates.
     */
    void recordLayer(VkCommandBuffer commandBuffer, int slot, float[] cameraMatrix, int layer,
                     double viewX, double viewY, double viewZ) {
        recordLayer(commandBuffer, slot, cameraMatrix, layer, viewX, viewY, viewZ, 0, 0.0f, 1.0f, 1.0f, null, null,
                false, 0.1f, 516, null, null);
    }

    /**
     * Records one render layer's chunks with camera viewpoint, fog parameters, and optional visible chunk list.
     *
     * <p>The alpha test is the GL state the frame had recorded at this layer's place in the sequence, passed through
     * untouched: vanilla runs the terrain passes with {@code GL_GREATER 0.5}, not the 0.1 it leaves set afterwards,
     * and that 0.5 is what keeps a mip level's blend with a fully transparent texel (whose colour is the black under
     * its zero alpha) out of the frame.</p>
     */
    void recordLayer(VkCommandBuffer commandBuffer, int slot, float[] cameraMatrix, int layer,
                     double viewX, double viewY, double viewZ,
                     int fogMode, float fogStart, float fogEnd, float fogDensity, float[] fogColor,
                     LongArrayList visibleChunks, boolean alphaTest, float alphaReference, int alphaComparison,
                     net.minecraftforge.client.render.vertex.DrawState programState,
                     VulkanPrograms programs) {
        if (arenaPool == null || layer < 0) {
            return;
        }
        if (layer >= layerSlices.length) {
            // A mod added a BlockRenderLayer (OpenMods' custom_render_layers is the one in this pack, and OpenBlocks'
            // sky block is drawn in it). The arrays here were sized from BlockRenderLayer.values() when the backend
            // started, which is before any mod register one, so this layer has nowhere to go. Said out loud rather
            // than dropped: a missing layer is a missing picture, and it is the difference between "the effect is off"
            // and "the effect is on and the renderer cannot draw it".
            net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                    "terrain layer " + layer,
                    "this renderer has room for " + layerSlices.length + " render layers (the vanilla four plus headroom"
                            + " for mods) and this is one more; the geometry in it is not drawn");
            return;
        }
        List<TerrainSlice> list = layerSlices[layer];
        if (list.isEmpty() && (visibleChunks == null || visibleChunks.isEmpty())) {
            if (programState != null && programState.program() != null) {
                // A program-bearing layer with no geometry is the one case where "the effect is on" and "the effect is
                // drawn" come apart silently: the mod's shader is bound, the draw is requested, and there is nothing to
                // put through it. Said out loud, once per layer.
                net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                        "terrain program layer " + layer + " has no geometry",
                        "a mod bound a shader and drew render layer " + layer + ", and this renderer holds no chunk"
                                + " geometry for that layer, so the shader draws nothing");
            }
            return;
        }
        int drawn = 0;
        int culled = 0;
        int matched = -1;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            boolean isTranslucent = layer == net.minecraft.util.BlockRenderLayer.TRANSLUCENT.ordinal();
            VulkanPipeline activePipeline = isTranslucent ? translucentPipeline : pipeline;
            vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, activePipeline.handle());
            vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, activePipeline.layout(), 0,
                    stack.longs(resolvedTexture, descriptors.lightmapSet(slot)), null);

            // Static shared index buffer: bound ONCE for the entire layer!
            vkCmdBindIndexBuffer(commandBuffer, arenaPool.indexBuffer().handle(), 0L, VK_INDEX_TYPE_UINT32);

            cameraScratch.clear();
            cameraScratch.put(cameraMatrix);
            cameraScratch.position(0);

            ByteBuffer constants = stack.malloc(VulkanPipeline.PUSH_CONSTANT_BYTES);
            constants.order(java.nio.ByteOrder.nativeOrder());

            extractFrustumPlanes(cameraMatrix);

            chunkMatrix.set(cameraScratch);
            writeConstants(constants, chunkMatrix, chunkOffsetBuffers[slot].deviceAddress(), alphaTest,
                    alphaReference, alphaComparison,
                    fogMode, fogStart, fogEnd, fogDensity, fogColor, viewX, viewY, viewZ);
            vkCmdPushConstants(commandBuffer, activePipeline.layout(),
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, constants);

            int layerBaseCmd = layer * LAYER_CAPACITY;
            int layerBaseChunk = layer * LAYER_CAPACITY;

            // The translucent layer is sorted back to front every time the camera moves, and the visible-chunk list
            // it sorts does not change when the camera merely turns. So its command order is a function of the camera
            // as well, and caching it on the chunk list alone would keep replaying the order from wherever the player
            // used to stand - water and glass blending against each other in stale order. Rebuilding this one layer
            // every frame costs the sort the game already does.
            boolean cacheable = !isTranslucent;

            long visHash = (visibleChunks != null)
                    ? hashVisibleChunks(visibleChunks)
                    : hashFrustum(frustumPlanes, viewX, viewY, viewZ);

            // Tier 1 Check: Current slot already has the exact GPU buffer!
            if (cacheable && slotCacheValid[slot][layer]
                    && slotGeometryVersion[slot][layer] == geometryVersion[layer]
                    && slotVisibilityHash[slot][layer] == visHash) {
                Batches batches = slotBatches[slot][layer];
                int batchCount = batches.size();
                for (int b = 0; b < batchCount; b++) {
                    int slab = batches.slab(b);
                    int firstCmd = batches.firstCommand(b);
                    int count = batches.commandCount(b);
                    vkCmdBindVertexBuffers(commandBuffer, 0,
                            stack.longs(arenaPool.slab(slab).buffer().handle()),
                            stack.mallocLong(1).put(0, 0L));
                    vkCmdDrawIndexedIndirect(commandBuffer, indirectBuffers[slot].handle(),
                            (long) firstCmd * 20L, count, 20);
                }
                drawn = slotDrawnTotal[slot][layer];
                drawCount += drawn;
                return;
            }

            long indirectMapped = indirectBuffers[slot].mappedAddress();
            long chunkOffsetMapped = chunkOffsetBuffers[slot].mappedAddress();

            // Tier 2 Check: Shared host staging buffer already has the exact data!
            if (cacheable && stagingCacheValid[layer]
                    && stagingGeometryVersion[layer] == geometryVersion[layer]
                    && stagingVisibilityHash[layer] == visHash) {
                int totalDrawn = stagingDrawnTotal[layer];
                if (totalDrawn > 0) {
                    long hostOffsetBase = hostOffsetStagingAddr + ((long) layerBaseChunk << 4);
                    long hostIndirectBase = hostIndirectStagingAddr + (long) layerBaseCmd * 20L;
                    long gpuOffsetBase = chunkOffsetMapped + ((long) layerBaseChunk << 4);
                    long gpuIndirectBase = indirectMapped + (long) layerBaseCmd * 20L;
                    MemoryUtil.memCopy(hostOffsetBase, gpuOffsetBase, (long) totalDrawn << 4);
                    MemoryUtil.memCopy(hostIndirectBase, gpuIndirectBase, (long) totalDrawn * 20L);
                }
                Batches staged = stagingBatches[layer];
                Batches batches = slotBatches[slot][layer];
                batches.copyFrom(staged);
                int batchCount = batches.size();
                for (int b = 0; b < batchCount; b++) {
                    int slab = batches.slab(b);
                    int firstCmd = batches.firstCommand(b);
                    int count = batches.commandCount(b);
                    vkCmdBindVertexBuffers(commandBuffer, 0,
                            stack.longs(arenaPool.slab(slab).buffer().handle()),
                            stack.mallocLong(1).put(0, 0L));
                    vkCmdDrawIndexedIndirect(commandBuffer, indirectBuffers[slot].handle(),
                            (long) firstCmd * 20L, count, 20);
                }
                slotDrawnTotal[slot][layer] = totalDrawn;
                slotGeometryVersion[slot][layer] = geometryVersion[layer];
                slotVisibilityHash[slot][layer] = visHash;
                slotCacheValid[slot][layer] = cacheable;
                drawn = totalDrawn;
                drawCount += drawn;
                return;
            }

            // Tier 3: Cache Miss (Full Rebuild into Staging + Copy to Slot)
            int slabCount = arenaPool.slabCount();
            List<TerrainSlice> renderSlices;
            int renderSlicesCount;
            boolean bypassFrustum = false;

            if (visibleChunks != null) {
                translucentSortedList.clear();
                int count = visibleChunks.size();
                int found = 0;
                var map = layerSliceMaps[layer];
                for (int i = 0; i < count; i++) {
                    TerrainSlice slice = map.get(visibleChunks.getLong(i));
                    if (slice != null) {
                        found++;
                        translucentSortedList.add(slice);
                    }
                }
                matched = found;
                if (found == 0 && !list.isEmpty()) {
                    // The game's list and our geometry disagree about this layer. That happens for a layer whose mesh
                    // exists but which the classification did not report - a mod's own layer, whose `layersUsed` flag
                    // and the mesh can come apart, or a chunk whose rebuild landed after the walk. Trusting the empty
                    // list draws nothing at all, which looks exactly like a renderer that cannot draw the layer; the
                    // list is an optimisation, our geometry is the fact.
                    net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                            "terrain layer " + layer + " list disagrees",
                            "the game reported no visible chunks for this layer while this renderer holds " + list.size()
                                    + "; falling back to this renderer's own frustum culling for it");
                    renderSlices = list;
                    renderSlicesCount = list.size();
                    bypassFrustum = false;
                    if (isTranslucent) {
                        this.cameraX = viewX;
                        this.cameraY = viewY;
                        this.cameraZ = viewZ;
                        translucentSortedList.clear();
                        translucentSortedList.addAll(list);
                        translucentSortedList.sort(translucentComparator);
                        renderSlices = translucentSortedList;
                        renderSlicesCount = translucentSortedList.size();
                    }
                } else {
                    if (isTranslucent) {
                        this.cameraX = viewX;
                        this.cameraY = viewY;
                        this.cameraZ = viewZ;
                        translucentSortedList.sort(translucentComparator);
                    }
                    renderSlices = translucentSortedList;
                    renderSlicesCount = renderSlices.size();
                    bypassFrustum = true;
                }
            } else if (isTranslucent) {
                this.cameraX = viewX;
                this.cameraY = viewY;
                this.cameraZ = viewZ;
                translucentSortedList.clear();
                int layerSlicesCount = list.size();
                for (int i = 0; i < layerSlicesCount; i++) {
                    TerrainSlice slice = list.get(i);
                    if (!isBoxInFrustum(slice.originX() - 1.0f, slice.originY() - 1.0f, slice.originZ() - 1.0f,
                            slice.originX() + 17.0f, slice.originY() + 17.0f, slice.originZ() + 17.0f)) {
                        culled++;
                        continue;
                    }
                    translucentSortedList.add(slice);
                }
                translucentSortedList.sort(translucentComparator);
                renderSlices = translucentSortedList;
                renderSlicesCount = translucentSortedList.size();
            } else {
                renderSlices = list;
                renderSlicesCount = list.size();
            }

            if (programState != null && programState.program() != null) {
                // Per chunk, not indirect, and before any of the caches below: those cache MDI batches, and a program
                // layer's commands are not one. The shader reads each chunk's offset from a push constant, which an
                // indirect draw cannot vary - that is the whole reason a program-bearing layer leaves the MDI path,
                // and it is the rare case, so the cost lands where it is earned.
                int programDrawn = recordProgramSlices(commandBuffer, slot, layer, programState, programs,
                        constants, renderSlices, renderSlicesCount, list.size(),
                        visibleChunks == null ? -1 : visibleChunks.size(),
                        !bypassFrustum && !isTranslucent);
                drawCount += programDrawn;
                return;
            }

            long hostOffsetBase = hostOffsetStagingAddr + ((long) layerBaseChunk << 4);
            long hostIndirectBase = hostIndirectStagingAddr + (long) layerBaseCmd * 20L;
            stagingBatches[layer].clear();
            int batchCount = 0;

            if (slabCount <= 1) {
                // Fast path: All slices in slab 0 (typical case)
                int layerDrawn = 0;
                for (int i = 0; i < renderSlicesCount; i++) {
                    TerrainSlice slice = renderSlices.get(i);
                    if (!bypassFrustum && !isTranslucent) {
                        // Frustum cull chunks outside the view cone: [origin - 1, origin + 17] covers the 16x16x16 chunk
                        // plus a 1-block margin for protruding geometry (torches, ladders, fences).
                        if (!isBoxInFrustum(slice.originX() - 1.0f, slice.originY() - 1.0f, slice.originZ() - 1.0f,
                                slice.originX() + 17.0f, slice.originY() + 17.0f, slice.originZ() + 17.0f)) {
                            culled++;
                            continue;
                        }
                    }

                    if (layerDrawn >= LAYER_CAPACITY) {
                        LOGGER.warn("Layer indirect buffer capacity ({}) reached in layer {}; skipping remaining slices",
                                LAYER_CAPACITY, layer);
                        break;
                    }

                    int chunkId = layerBaseChunk + layerDrawn;
                    long offsetAddr = hostOffsetBase + ((long) layerDrawn << 4);
                    MemoryUtil.memPutFloat(offsetAddr, (float) slice.originX());
                    MemoryUtil.memPutFloat(offsetAddr + 4, (float) slice.originY());
                    MemoryUtil.memPutFloat(offsetAddr + 8, (float) slice.originZ());
                    MemoryUtil.memPutFloat(offsetAddr + 12, 0.0f);

                    long cmdAddr = hostIndirectBase + (long) layerDrawn * 20L;
                    MemoryUtil.memPutInt(cmdAddr, slice.indexCount());
                    MemoryUtil.memPutInt(cmdAddr + 4, 1);
                    MemoryUtil.memPutInt(cmdAddr + 8, 0);
                    MemoryUtil.memPutInt(cmdAddr + 12, slice.vertexOffset());
                    MemoryUtil.memPutInt(cmdAddr + 16, chunkId);

                    layerDrawn++;
                }

                if (layerDrawn > 0) {
                    stagingBatches[layer].add(0, layerBaseCmd, layerDrawn);
                    batchCount = 1;

                    long gpuOffsetBase = chunkOffsetMapped + ((long) layerBaseChunk << 4);
                    long gpuIndirectBase = indirectMapped + (long) layerBaseCmd * 20L;
                    MemoryUtil.memCopy(hostOffsetBase, gpuOffsetBase, (long) layerDrawn << 4);
                    MemoryUtil.memCopy(hostIndirectBase, gpuIndirectBase, (long) layerDrawn * 20L);

                    vkCmdBindVertexBuffers(commandBuffer, 0,
                            stack.longs(arenaPool.slab(0).buffer().handle()),
                            stack.mallocLong(1).put(0, 0L));
                    vkCmdDrawIndexedIndirect(commandBuffer, indirectBuffers[slot].handle(),
                            (long) layerBaseCmd * 20L, layerDrawn, 20);
                }
                drawn = layerDrawn;
            } else {
                // Multi-slab path: bucket visible slices by slabIndex
                ensureSlabBuckets(slabCount);
                for (int i = 0; i < renderSlicesCount; i++) {
                    TerrainSlice slice = renderSlices.get(i);
                    if (!bypassFrustum && !isTranslucent) {
                        if (!isBoxInFrustum(slice.originX() - 1.0f, slice.originY() - 1.0f, slice.originZ() - 1.0f,
                                slice.originX() + 17.0f, slice.originY() + 17.0f, slice.originZ() + 17.0f)) {
                            culled++;
                            continue;
                        }
                    }
                    slabBuckets[slice.slabIndex()].add(i);
                }

                int layerDrawn = 0;
                for (int s = 0; s < slabCount; s++) {
                    IntArrayList bucket = slabBuckets[s];
                    if (bucket.isEmpty()) {
                        continue;
                    }
                    int startCmdIndex = layerBaseCmd + layerDrawn;
                    int startChunkId = layerBaseChunk + layerDrawn;
                    int bucketSize = bucket.size();
                    int slabDrawn = 0;
                    for (int k = 0; k < bucketSize; k++) {
                        if (layerDrawn >= LAYER_CAPACITY) {
                            LOGGER.warn("Layer indirect buffer capacity ({}) reached in layer {}; skipping remaining slices",
                                    LAYER_CAPACITY, layer);
                            break;
                        }
                        TerrainSlice slice = renderSlices.get(bucket.getInt(k));

                        int chunkId = startChunkId + slabDrawn;
                        long offsetAddr = hostOffsetBase + ((long) layerDrawn << 4);
                        MemoryUtil.memPutFloat(offsetAddr, (float) slice.originX());
                        MemoryUtil.memPutFloat(offsetAddr + 4, (float) slice.originY());
                        MemoryUtil.memPutFloat(offsetAddr + 8, (float) slice.originZ());
                        MemoryUtil.memPutFloat(offsetAddr + 12, 0.0f);

                        long cmdAddr = hostIndirectBase + (long) layerDrawn * 20L;
                        MemoryUtil.memPutInt(cmdAddr, slice.indexCount());
                        MemoryUtil.memPutInt(cmdAddr + 4, 1);
                        MemoryUtil.memPutInt(cmdAddr + 8, 0);
                        MemoryUtil.memPutInt(cmdAddr + 12, slice.vertexOffset());
                        MemoryUtil.memPutInt(cmdAddr + 16, chunkId);
                        slabDrawn++;
                        layerDrawn++;
                    }
                    bucket.clear();

                    if (slabDrawn > 0) {
                        stagingBatches[layer].add(s, startCmdIndex, slabDrawn);
                        batchCount++;
                        long gpuOffsetBase = chunkOffsetMapped + ((long) startChunkId << 4);
                        long gpuIndirectBase = indirectMapped + (long) startCmdIndex * 20L;
                        long srcOffset = (long) (startChunkId - layerBaseChunk) << 4;
                        long srcIndirect = (long) (startCmdIndex - layerBaseCmd) * 20L;
                        MemoryUtil.memCopy(hostOffsetBase + srcOffset, gpuOffsetBase, (long) slabDrawn << 4);
                        MemoryUtil.memCopy(hostIndirectBase + srcIndirect, gpuIndirectBase, (long) slabDrawn * 20L);

                        vkCmdBindVertexBuffers(commandBuffer, 0,
                                stack.longs(arenaPool.slab(s).buffer().handle()),
                                stack.mallocLong(1).put(0, 0L));
                        vkCmdDrawIndexedIndirect(commandBuffer, indirectBuffers[slot].handle(),
                                (long) startCmdIndex * 20L, slabDrawn, 20);
                    }
                    if (layerDrawn >= LAYER_CAPACITY) {
                        for (int remaining = s + 1; remaining < slabCount; remaining++) {
                            slabBuckets[remaining].clear();
                        }
                        break;
                    }
                }
                drawn = layerDrawn;
            }

            // Update both Tier 2 and Tier 1 caches

            stagingDrawnTotal[layer] = drawn;
            stagingGeometryVersion[layer] = geometryVersion[layer];
            stagingVisibilityHash[layer] = visHash;
            stagingCacheValid[layer] = cacheable;

            slotBatches[slot][layer].copyFrom(stagingBatches[layer]);
            slotDrawnTotal[slot][layer] = drawn;
            slotGeometryVersion[slot][layer] = geometryVersion[layer];
            slotVisibilityHash[slot][layer] = visHash;
            slotCacheValid[slot][layer] = cacheable;

            drawCount += drawn;
        }
        // A layer that has geometry and drew none of it is the picture the player notices: the world is gone and only
        // the sky and the particles remain. The three ways it can happen are told apart here, because each one is a
        // different bug: the walk handed over no sections, the walk's sections did not match any slice, or our own
        // frustum rejected them.
        if (drawn == 0 && !list.isEmpty()) {
            alarm(layer, list.size(), visibleChunks, matched, culled);
        }
    }

    private static long lastAlarmNanos;

    private static void alarm(int layer, int slices, java.util.List<?> visibleChunks, int matched, int culled) {
        long now = System.nanoTime();
        if (now - lastAlarmNanos < 5_000_000_000L) {
            return;
        }
        lastAlarmNanos = now;
        String visible = visibleChunks == null ? "no list"
                : visibleChunks.size() + " sections" + (matched < 0 ? "" : ", " + matched + " matched");
        LOGGER.warn("terrain layer {} drew nothing: {} slices held, the game gave {}, {} culled by our frustum",
                layer, slices, visible, culled);
    }

    /**
     * Extracts the 6 frustum planes (A, B, C, D) from the column-major GL camera matrix (projection * modelview).
     * For any point inside the frustum, A*x + B*y + C*z + D >= 0.
     */
    static void extractFrustumPlanes(float[] m, float[] planes) {
        // Left plane: w + x >= 0 (row 3 + row 0)
        planes[0]  = m[3]  + m[0];
        planes[1]  = m[7]  + m[4];
        planes[2]  = m[11] + m[8];
        planes[3]  = m[15] + m[12];

        // Right plane: w - x >= 0 (row 3 - row 0)
        planes[4]  = m[3]  - m[0];
        planes[5]  = m[7]  - m[4];
        planes[6]  = m[11] - m[8];
        planes[7]  = m[15] - m[12];

        // Bottom plane: w + y >= 0 (row 3 + row 1)
        planes[8]  = m[3]  + m[1];
        planes[9]  = m[7]  + m[5];
        planes[10] = m[11] + m[9];
        planes[11] = m[15] + m[13];

        // Top plane: w - y >= 0 (row 3 - row 1)
        planes[12] = m[3]  - m[1];
        planes[13] = m[7]  - m[5];
        planes[14] = m[11] - m[9];
        planes[15] = m[15] - m[13];

        // Near plane: w + z >= 0 (row 3 + row 2)
        planes[16] = m[3]  + m[2];
        planes[17] = m[7]  + m[6];
        planes[18] = m[11] + m[10];
        planes[19] = m[15] + m[14];

        // Far plane: w - z >= 0 (row 3 - row 2)
        planes[20] = m[3]  - m[2];
        planes[21] = m[7]  - m[6];
        planes[22] = m[11] - m[10];
        planes[23] = m[15] - m[14];
    }

    private void extractFrustumPlanes(float[] m) {
        extractFrustumPlanes(m, frustumPlanes);
    }

    static boolean isBoxInFrustum(float[] planes, float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        for (int p = 0; p < 24; p += 4) {
            float a = planes[p];
            float b = planes[p + 1];
            float c = planes[p + 2];
            float d = planes[p + 3];

            float px = a > 0.0f ? maxX : minX;
            float py = b > 0.0f ? maxY : minY;
            float pz = c > 0.0f ? maxZ : minZ;

            if (a * px + b * py + c * pz + d < 0.0f) {
                return false;
            }
        }
        return true;
    }

    private boolean isBoxInFrustum(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        return isBoxInFrustum(frustumPlanes, minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static void writeConstants(ByteBuffer constants, Matrix4f matrix, long chunkDataAddress, boolean alphaTest,
                                       float alphaReference, int alphaComparison,
                                       int fogMode, float fogStart, float fogEnd, float fogDensity, float[] fogColor,
                                       double viewX, double viewY, double viewZ) {
        constants.clear();
        matrix.get(constants);
        FloatBuffer floats = constants.asFloatBuffer();
        for (int col = 0; col < 16; col += 4) {
            floats.put(col + 1, -floats.get(col + 1));
            floats.put(col + 2, 0.5F * (floats.get(col + 2) + floats.get(col + 3)));
        }
        constants.putFloat(64, fogColor != null ? fogColor[0] : 0.0f);
        constants.putFloat(68, fogColor != null ? fogColor[1] : 0.0f);
        constants.putFloat(72, fogColor != null ? fogColor[2] : 0.0f);
        constants.putFloat(76, fogColor != null ? fogColor[3] : 1.0f);
        constants.putLong(80, chunkDataAddress);
        constants.putFloat(88, alphaReference);
        // One int of bits instead of three floats: alpha test (bit 0), flip mode (bits 1-2, always 0 here) and the
        // fog distance mode (bit 3), which arrived by way of GL_NV_fog_distance and had nowhere else to go.
        // The radial bit rides in on fogMode's high bit from FrameDraws.TerrainLayer, which is where the frame state
        // is turned into an operation, so this writer does not need a fifth parameter.
        int radial = (fogMode & 0x10000) != 0 ? 8 : 0;
        constants.putInt(92, (alphaTest ? 1 : 0) | radial);
        constants.putInt(96, fogMode & 0xFFFF);
        constants.putFloat(100, fogStart);
        constants.putFloat(104, fogEnd);
        constants.putFloat(108, fogDensity);
        constants.putFloat(112, (float) viewX);
        constants.putFloat(116, (float) viewY);
        constants.putFloat(120, (float) viewZ);
        // The last four bytes were unused, and the comparison needs them: the reference alone does not say which way
        // it is compared. Same three-bit index the streamed path uses, so one fragment shader expression answers both.
        constants.putInt(124, VulkanStream.alphaComparisonIndex(alphaComparison));
        constants.position(0);
        constants.limit(128);
    }

    /** Legacy adapter for tests or manual captures. */
    void useCaptured(java.util.List<ChunkMeshCapture.Captured> captured) {
        for (ChunkMeshCapture.Captured chunk : captured) {
            ChunkMeshCapture.Key key = new ChunkMeshCapture.Key(chunk.chunkX(), chunk.chunkY(), chunk.chunkZ(), chunk.layer());
            TerrainSlice old = activeSlices.remove(key);
            if (old != null) {
                removeSlice(old);
                arenaPool.retire(old.allocation(), 0);
            }
            if (chunk.quadCount() > 0) {
                int byteSize = chunk.quadCount() * TerrainVertexFormat.COMPACT_QUAD_SIZE;
                TerrainArenaPool.Allocation alloc = arenaPool.allocate(byteSize);
                arenaPool.upload(alloc, chunk.vertices(), byteSize);
                TerrainSlice slice = new TerrainSlice(
                        alloc.slabIndex(),
                        alloc.offset(),
                        alloc.offset() / TerrainVertexFormat.COMPACT_STRIDE,
                        chunk.quadCount(),
                        chunk.quadCount() * 6,
                        chunk.chunkX(), chunk.chunkY(), chunk.chunkZ(),
                        chunk.layer().ordinal(),
                        alloc
                );
                addSlice(slice);
            }
        }
        arenaPool.releaseSlot(0);
        invalidateAllCaches();
        source = activeSlices.size() + " chunk layers";
    }

    @Override
    public void close() {
        for (int slot = 0; slot < VulkanSwapchain.FRAMES_IN_FLIGHT; slot++) {
            if (indirectBuffers[slot] != null) {
                indirectBuffers[slot].close();
            }
            if (chunkOffsetBuffers[slot] != null) {
                chunkOffsetBuffers[slot].close();
            }
        }
        if (arenaPool != null) {
            arenaPool.close();
        }
        pipeline.close();
        translucentPipeline.close();
    }
}
