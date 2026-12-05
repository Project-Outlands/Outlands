package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.state.backend.Capability;
import net.minecraftforge.client.render.state.backend.FrameStates;
import net.minecraftforge.client.render.texture.TextureBackends;
import net.minecraftforge.client.render.texture.TextureImage;
import net.minecraftforge.client.render.vertex.DrawState;

import org.jspecify.annotations.Nullable;
import net.minecraftforge.client.render.vertex.FrameDraws;
import net.minecraftforge.client.render.vertex.PrimitiveShape;
import net.minecraftforge.client.render.vertex.VertexConverter;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import it.unimi.dsi.fastutil.ints.Int2LongMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS;
import static org.lwjgl.vulkan.VK10.vkCmdBindDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdBindPipeline;
import static org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers;
import static org.lwjgl.vulkan.VK10.vkCmdDraw;
import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexed;
import static org.lwjgl.vulkan.VK13.vkCmdEndRendering;
import static org.lwjgl.vulkan.VK10.vkCmdPushConstants;

/**
 * Replays a frame's collected draws.
 *
 * <p><b>What one draw costs.</b> Convert the vertices into the canonical layout, append them to one buffer for the
 * whole frame, then a {@code vkCmdDraw} that reads an offset into it. The GL path did the same amount of copying -
 * {@code glDrawArrays} from client memory hands the bytes to the driver on every call - so the conversion is not
 * new work, it is the old copy with a layout change attached.</p>
 *
 * <p><b>One buffer per frame, not per draw.</b> Vanilla calls this thousands of times per frame for GUI text;
 * creating and destroying a buffer per draw would dominate. The buffer is destroyed at the start of the next
 * replay, which is after the fence for the frame that used it has been waited on.</p>
 *
 * <p><b>Pipeline cache keyed by state, not by vertex layout.</b> Every draw is converted to the canonical layout
 * first, so the input description is a constant. What varies is topology, depth, blend and the blend factors, which
 * is a handful of combinations rather than one per vertex format.</p>
 *
 * <p><b>Textures travel with the draw, like matrices.</b> The game binds a texture, draws, binds another. Reading the
 * binding at replay time would sample one texture for the whole frame - the same mistake that once drew the entire
 * menu with the panorama's matrix, and it fails just as quietly: the picture comes out in the wrong colours instead of
 * raising an error.</p>
 */
final class VulkanStream implements AutoCloseable {

    private final VkDevice device;
    private final VulkanContext context;
    private final VulkanShader vertex;
    private final VulkanShader fragment;
    private final int colorFormat;
    private final int depthFormat;
    private final Map<VulkanPipeline.PipelineState, VulkanPipeline> pipelines = new HashMap<>();
    /** The render targets a recorded switch can name, or {@code null} before the backend installs them. */
    private VulkanRenderTargets renderTargets;

    private int[] offsets = new int[256];
    private int[] indexOffsets = new int[256];
    private long[] textureSets = new long[256];

    /**
     * Resizable dynamic buffers per frame in flight.
     *
     * <p>Allocated once and persistently mapped, growing dynamically if a frame needs more space.
     * Indexing by slot means a buffer is written only after the frame that previously used that slot
     * has signaled its fence.</p>
     */
    private final VulkanBuffer[] vertexBuffers;
    private final VulkanBuffer[] indexBuffers;
    /**
     * One draw-data block per draw, per frame slot: the 128 bytes that used to be pushed.
     *
     * <p>Written by the CPU into host-visible memory the GPU reads, the same way the vertex and index buffers work, so
     * a draw costs a memcpy instead of a state change. The descriptor points at it once and only has to be rewritten
     * if the buffer is reallocated.</p>
     */
    /** Bytes of draw data per draw: the same block the push-constant path still uses for program draws. */
    static final int DRAW_DATA_BYTES = VulkanPipeline.PUSH_CONSTANT_BYTES;

    private final VulkanBuffer[] drawDataBuffers;
    private final long[] drawDataHandles;
    private final VulkanDescriptors descriptors;
    private final VulkanTextures textures;
    /**
     * Where the captured terrain lives, or {@code null} before the backend has built it.
     *
     * <p>A terrain layer draw arrives as part of the frame's own sequence - vanilla issues each layer between the sky
     * and the entities - so the replay hands those operations to this object rather than drawing them itself. It owns
     * the packed buffers, the pipeline and the atlas binding; what the frame carries is only the camera and the layer.
     * </p>
     */
    private VulkanTerrainLayer terrain;

    /** The game's lightmap texture, or zero while it has not been created. */
    private int lightmapTexture;
    /**
     * The programs the game linked, or {@code null} before the backend has built them.
     *
     * <p>A draw that carries a program is drawn with it rather than with the stream's own shader: the program is the
     * game's, its uniforms are the game's, and the only thing the two paths share is the vertex data.</p>
     */
    private VulkanPrograms programs;
    /**
     * The highest vertex attribute location the normalised stream provides.
     *
     * <p>Position, colour, UV and lightmap, in that order - the four attributes of
     * {@code DefaultVertexFormats.BLOCK}, which {@link VertexConverter} normalises every input format into. A program
     * that declares an input above this has nothing to feed it.</p>
     */
    static final int MAX_ATTRIBUTE_LOCATION = 3;
    /** Which index buffer is bound, kept across draws so it is rebound only when it changes. */
    private long boundIndexBuffer;
    /** Programs reported once, so the log names each one the first time it is drawn. */
    /**
     * Whether a program draw has taken over the descriptor sets since the stream last bound its own.
     *
     * <p>The stream binds set 0 per draw and set 1 (the lightmap) once per frame, which is enough while the frame
     * contains only stream draws. A program draw binds sets of <i>its</i> layout, and those occupy the same set indexes
     * - so the lightmap binding is gone, and every stream draw after it samples whatever the program left there.
     * Measured as particles turning pure black: their colour is the texture times the lightmap, and the lightmap was
     * no longer a lightmap. The validation layers name it
     * {@code VUID-vkCmdDrawIndexed-None-08600}.</p>
     */
    private boolean streamSetsStale;
    /** The render API, or {@code null} before it is installed. */
    private @Nullable VulkanRenderApi api;
    /**
     * Descriptor sets resolved for the frame being recorded, by texture handle.
     *
     * <p>Filled by {@link #prepareTextures} <i>before</i> the rendering instance opens, because resolving a texture
     * for the first time records a copy and a layout transition, and Vulkan forbids both inside a render pass
     * ({@code VUID-vkCmdCopyBufferToImage-renderpass}). The replay then only binds what is already there.</p>
     */
    private final Int2LongMap resolved = new Int2LongOpenHashMap();
    private final List<FrameDraws.Draw> draws = new ArrayList<>();
    private int drawsThisFrame;

    /** The key of the pipeline bound for the last streamed draw, or null before the first. */
    private VulkanPipeline.PipelineState cachedPipelineState;
    private VulkanPipeline cachedPipeline;


    static final int STATIC_QUAD_CAPACITY = 65_536;
    static final int STATIC_QUAD_INDEX_COUNT = STATIC_QUAD_CAPACITY * 6;
    private final VulkanBuffer staticQuadIndexBuffer;

    VulkanStream(VkDevice device, VulkanContext context, int colorFormat, int depthFormat,
                 VulkanDescriptors descriptors, VulkanTextures textures) {
        this.device = device;
        this.context = context;
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        this.staticQuadIndexBuffer = createStaticQuadIndexBuffer(device, context);
        this.vertexBuffers = new VulkanBuffer[VulkanSwapchain.FRAMES_IN_FLIGHT];
        this.indexBuffers = new VulkanBuffer[VulkanSwapchain.FRAMES_IN_FLIGHT];
        this.drawDataBuffers = new VulkanBuffer[VulkanSwapchain.FRAMES_IN_FLIGHT];
        this.drawDataHandles = new long[VulkanSwapchain.FRAMES_IN_FLIGHT];
        for (int i = 0; i < VulkanSwapchain.FRAMES_IN_FLIGHT; i++) {
            this.vertexBuffers[i] = VulkanBuffer.createDynamic(device, context,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, 1024 * 1024);
            this.indexBuffers[i] = VulkanBuffer.createDynamic(device, context,
                    VK_BUFFER_USAGE_INDEX_BUFFER_BIT, 512 * 1024);
            this.drawDataBuffers[i] = VulkanBuffer.createDynamic(device, context,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, 512 * 1024);
            this.drawDataHandles[i] = this.drawDataBuffers[i].handle();
            descriptors.writeDrawData(i, this.drawDataHandles[i]);
        }
        this.vertex = VulkanShader.load(device, "/assets/outlands/shaders/stream.vert.spv");
        this.fragment = VulkanShader.load(device, "/assets/outlands/shaders/stream.frag.spv");
        this.descriptors = descriptors;
        this.textures = textures;
        this.resolved.defaultReturnValue(0L);
    }

    /** How many draws the last replayed frame had. Diagnostics. */
    int drawsThisFrame() {
        return drawsThisFrame;
    }

    /**
     * Resolves every texture this frame will sample, recording any first-use uploads.
     *
     * <p>Must be called after {@code vkBeginCommandBuffer} and before {@code vkCmdBeginRendering}: a texture that is
     * new this frame becomes a staging copy plus two image layout transitions, none of which a render pass allows
     * inside itself. Resolving them up front also means the replay is a pure sequence of binds and draws, which is
     * what makes it cheap.</p>
     *
     * @param extra additional texture handles to resolve, for paths outside the draw list
     */
    void prepareTextures(VkCommandBuffer commandBuffer, List<FrameDraws.Operation> ops, int slot, int... extra) {
        if (api != null) {
            // The API's queued mesh uploads land here: this runs after the swapchain waited for this slot's fence, so
            // no frame that may still be reading a buffer is written over.
            api.beginFrame(commandBuffer, slot);
        }
        resolved.clear();
        textures.ensureWhiteUploaded(commandBuffer, slot);
        if (lightmapTexture != 0) {
            resolve(lightmapTexture, commandBuffer, slot);
        }
        int opsSize = ops.size();
        for (int i = 0; i < opsSize; i++) {
            FrameDraws.Operation op = ops.get(i);
            if (op instanceof FrameDraws.Draw draw && draw.state().program() != null) {
                // A program's samplers are its own bindings, and their textures have to be uploaded before the
                // rendering instance opens for the same reason every other texture does.
                for (int texture : draw.state().programSamplers()) {
                    resolve(texture, commandBuffer, slot);
                }
            } else if (op instanceof FrameDraws.Draw draw && draw.state().samplesTexture()) {
                resolve(draw.state().texture(), commandBuffer, slot);
            } else if (op instanceof FrameDraws.FramebufferCopy copy) {
                // The destination has to exist before the copy can write into it, and it is resolved here for the
                // same reason every other texture is: image creation and its first layout transition belong outside
                // the rendering instance.
                resolve(copy.texture(), commandBuffer, slot);
            }
        }
        for (int texture : extra) {
            resolve(texture, commandBuffer, slot);
        }
        updateLightmapDescriptor(commandBuffer, slot);
    }

    private void resolve(int texture, VkCommandBuffer commandBuffer, int slot) {
        if (renderTargets != null) {
            // A target that will be sampled this frame is moved to the sampled layout here, before the rendering
            // instance opens. Every in-frame transition belongs to a recorded TargetBind, and those cover a target
            // being left - but a draw can sample a target that nothing bound this frame (the outline chain's first
            // pass reads the framebuffer the entities were drawn into, which on the frame it is first used has never
            // been left by a switch). Without this, that draw sampled an image still in UNDEFINED layout, which is
            // what the validation layers reported as VUID-vkCmdDraw-None-09600.
            VulkanRenderTarget sampled = renderTargets.byTextureId(texture);
            if (sampled != null) {
                sampled.prepareForSampling(commandBuffer);
            }
        }
        if (!resolved.containsKey(texture)) {
            long set = textures.descriptorSet(texture, commandBuffer, slot);
            resolved.put(texture, set);
        }
    }

    /**
     * The set resolved for a texture earlier in this frame.
     *
     * @return the resolved set, or the white stand-in when the handle was not part of the pre-flight
     */
    long descriptorSetOf(int texture) {
        long set = resolved.get(texture);
        return set != 0L ? set : textures.whiteDescriptorSet();
    }

    /**
     * Records every draw into {@code commandBuffer}.
     *
     * <p>Called inside the rendering instance the frame already opened, so the colour and depth attachments are
     * whatever that instance targets.</p>
     */
    /** Told who owns the render targets, so a recorded switch can find its attachments. */
    void setRenderTargets(VulkanRenderTargets targets) {
        this.renderTargets = targets;
    }

    /** Told who owns the programs the game links, so a draw with one can be recorded with it. */
    void setPrograms(VulkanPrograms programs) {
        this.programs = programs;
    }

    /** Told the render API, so a draw its mods recorded can be replayed in its place. */
    void setApi(VulkanRenderApi api) {
        this.api = api;
    }

    void replay(VkCommandBuffer commandBuffer, List<FrameDraws.Operation> ops, int slot, int viewportWidth,
                int viewportHeight, FrameRenderTarget windowTarget) {
        replays++;
        draws.clear();
        for (int i = 0; i < ops.size(); i++) {
            if (ops.get(i) instanceof FrameDraws.Draw d) {
                draws.add(d);
            }
        }
        drawsThisFrame = draws.size();
        if (ops.isEmpty()) {
            return;
        }

        int totalVertices = 0;
        int totalIndices = 0;
        for (int i = 0; i < draws.size(); i++) {
            FrameDraws.Draw draw = draws.get(i);
            totalVertices += draw.vertexCount();
            PrimitiveShape shape = PrimitiveShape.ofGlMode(draw.mode());
            if (shape.needsIndexing() && !isStaticQuad(shape, draw.vertexCount())) {
                totalIndices += shape.indexCount(draw.vertexCount());
            }
        }

        int totalVertexBytes = totalVertices * VertexConverter.STRIDE;
        int totalIndexBytes = totalIndices * Integer.BYTES;

        // The geometry is written straight into the buffers the draws read from. They are host-visible and coherent
        // (VulkanBuffer refuses any memory type that is not), so a write here is visible to the device at submit and
        // there is nothing to flush. Writing through a scratch buffer first would copy every vertex byte twice for
        // nothing - the staging pass this replaced did exactly that, and it was measurable at a few hundred kilobytes
        // per frame. The views are taken after ensureCapacity because that may reallocate and move the mapping.
        ByteBuffer targetVbo = null;
        java.nio.IntBuffer targetIbo = null;
        if (totalVertexBytes > 0) {
            vertexBuffers[slot].ensureCapacity(totalVertexBytes);
            targetVbo = org.lwjgl.system.MemoryUtil.memByteBuffer(
                    vertexBuffers[slot].mappedAddress(), (int) vertexBuffers[slot].size());
        }
        if (totalIndexBytes > 0) {
            indexBuffers[slot].ensureCapacity(totalIndexBytes);
            targetIbo = org.lwjgl.system.MemoryUtil.memIntBuffer(
                    indexBuffers[slot].mappedAddress(), (int) (indexBuffers[slot].size() / Integer.BYTES));
        }

        // Temporary: the replay's per-vertex work, timed apart from the per-draw commands. One of the two is where
        // a frame full of entities goes, and which one decides what to do about it.
        long convertStartedAt = System.nanoTime();
        convertedVertices += totalVertices;

        int currentVertexOffset = 0;
        int currentIndexOffset = 0;
        int nDraws = draws.size();
        if (offsets.length < nDraws) {
            int newCap = Math.max(nDraws, offsets.length * 2);
            offsets = new int[newCap];
            indexOffsets = new int[newCap];
            textureSets = new long[newCap];
        }

        for (int i = 0; i < draws.size(); i++) {
            FrameDraws.Draw draw = draws.get(i);
            offsets[i] = currentVertexOffset;
            if (draw.vertexCount() <= 0) {
                // A draw the game issued with nothing in it: there is no geometry to convert and the buffer views
                // below are only created when some draw has vertices. Issuing it is still correct - a draw of zero
                // vertices is legal and does nothing - so only the conversion is skipped.
                continue;
            }
            DrawState ds = draw.state();
            VertexConverter.convert(draw.vertices(),
                    draw.layout(), draw.vertexCount(), ds.colorArgb(), ds.lightmap(),
                    ds.lightingEnabled(), ds.normalMatrix(), ds.lighting(),
                    ds.textureMatrix(),
                    targetVbo, currentVertexOffset);
            if (FrameDump.active() && ds.textureMatrix() != null && draw.vertexCount() > 0) {
                // What the conversion actually produced, for a draw whose texture matrix is not the identity. The
                // recorded draw carries the coordinates the game handed over, so a mask that samples the wrong texel
                // cannot be told from the operation list - only from the two numbers the matrix turned them into.
                int stride = VertexConverter.STRIDE;
                float[] matrix = ds.textureMatrix();
                FrameDump.note(String.format(java.util.Locale.ROOT,
                        "draw %d tex=%d converted uv: v0=(%.4f,%.4f) v1=(%.4f,%.4f) of %d  matrix row0=(%.4f,%.4f,%.4f)"
                                + " row1=(%.4f,%.4f,%.4f) row3=(%.4f,%.4f,%.4f,%.4f)",
                        i, ds.texture(),
                        targetVbo.getFloat(currentVertexOffset + VertexConverter.UV_OFFSET),
                        targetVbo.getFloat(currentVertexOffset + VertexConverter.UV_OFFSET + 4),
                        targetVbo.getFloat(currentVertexOffset + stride + VertexConverter.UV_OFFSET),
                        targetVbo.getFloat(currentVertexOffset + stride + VertexConverter.UV_OFFSET + 4),
                        draw.vertexCount(),
                        matrix[0], matrix[4], matrix[12], matrix[1], matrix[5], matrix[13],
                        matrix[3], matrix[7], matrix[11], matrix[15]));
            }
            if (ds.shadeModel() == GL_FLAT) {
                // After the loop, because flat shading is a property of the primitive and the colours are finished by
                // then - which is also how GL's own flat shading carries the lighting across a face.
                VertexConverter.applyFlatShading(targetVbo, currentVertexOffset, draw.vertexCount(), draw.mode());
            }
            currentVertexOffset += draw.vertexCount() * VertexConverter.STRIDE;

            PrimitiveShape shape = PrimitiveShape.ofGlMode(draw.mode());
            if (shape.needsIndexing()) {
                if (isStaticQuad(shape, draw.vertexCount())) {
                    indexOffsets[i] = 0;
                } else {
                    indexOffsets[i] = currentIndexOffset;
                    shape.writeIndices(draw.vertexCount(), targetIbo);
                    currentIndexOffset += shape.indexCount(draw.vertexCount());
                }
            }
        }

        convertNanos += System.nanoTime() - convertStartedAt;

        for (int i = 0; i < draws.size(); i++) {
            DrawState state = draws.get(i).state();
            // A draw with texturing disabled samples nothing: GL replaces the sample with white and takes the colour
            // from the vertices alone. Binding the white stand-in is that, expressed as data.
            textureSets[i] = state.samplesTexture() ? descriptorSetOf(state.texture())
                    : textures.whiteDescriptorSet();
            if (state.samplesTexture() && renderTargets != null
                    && renderTargets.byTextureId(state.texture()) != null) {
                // A sampled texture that is also a render target: the two numbers that decide whether this draw reads
                // the target or a copy of it. The dump's own `tex=` is the GL handle the draw asked for; the set is
                // what the descriptor actually binds, and they are not the same thing once a snapshot is involved.
                FrameDump.note("draw " + i + " samples target " + state.texture() + " via set 0x"
                        + Long.toHexString(textureSets[i]));
            }
        }

        long loopStartedAt = SPLIT ? System.nanoTime() : 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (totalVertexBytes > 0) {
                callsVertexBind++;
                vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vertexBuffers[slot].handle()), stack.longs(0L));
            }

            ByteBuffer constants = stack.malloc(VulkanPipeline.PUSH_CONSTANT_BYTES);
            // The program path still pushes: a mod's shader reads the block through the layout its own pipeline was
            // built with, and those draws are a small share of a frame.
            int drawDataBytes = Math.max(VulkanPipeline.PUSH_CONSTANT_BYTES, draws.size() * DRAW_DATA_BYTES);
            drawDataBuffers[slot].ensureCapacity(drawDataBytes);
            if (drawDataBuffers[slot].handle() != drawDataHandles[slot]) {
                drawDataHandles[slot] = drawDataBuffers[slot].handle();
                descriptors.writeDrawData(slot, drawDataHandles[slot]);
            }
            ByteBuffer drawData = MemoryUtil.memByteBuffer(drawDataBuffers[slot].mappedAddress(), drawDataBytes);
            java.nio.FloatBuffer drawDataFloats = drawData.asFloatBuffer();
            long boundSet = 0L;
            long boundPipeline = 0L;
            boundIndexBuffer = 0L;
            // Scissor is dynamic state, so it is set only when a draw asks for a different rectangle. The starting
            // value is the whole viewport, which is what an unclipped frame uses.
            org.lwjgl.vulkan.VkViewport.Buffer viewport = org.lwjgl.vulkan.VkViewport.calloc(1, stack);
            // Sentinel that cannot match a real viewport, so the first draw always sets one.
            int[] appliedViewport = {Integer.MIN_VALUE, 0, 0, 0};
            org.lwjgl.vulkan.VkRect2D.Buffer scissor = org.lwjgl.vulkan.VkRect2D.calloc(1, stack);
            // Sentinel that cannot match a real rectangle, so the first draw always sets one.
            int[] appliedScissor = {Integer.MIN_VALUE, 0, 0, 0};
            // NaN matches nothing, so the first draw always sets a width. A pipeline that declares LINE_WIDTH dynamic
            // is a validation error to draw with before it has been set, and every pipeline here declares it.
            float[] appliedLineWidth = {Float.NaN};
            // The blend constants every pipeline declares dynamic, so an unset one is a validation error. NaN-free
            // sentinel: a colour can legitimately be all zeros, so "not set yet" has to be its own value.
            float[][] appliedBlendConstants = {{Float.NaN, 0.0F, 0.0F, 0.0F}};

            int indexOfOp = -1;
            // Whether anything has been drawn into this frame yet. A copy of the window before this is true is a copy
            // of the previous frame, which the swapchain image no longer holds.
            boolean frameDrew = false;
            // Whether the frame is drawing into a framebuffer that has no render target, in which case the draws are
            // discarded until the next binding.
            boolean voidTarget = false;
            // What the instance is currently open over. A frame starts on the window's image and every switch moves it.
            FrameRenderTarget current = windowTarget;
            // The last use of every buffer the API lane touched this frame, so a barrier can be derived from what
            // actually read and wrote rather than flushing every stage. Cleared per frame on purpose: a use in the
            // previous frame is not something this one can reason about, and treating it as unknown produces the
            // conservative barrier, which is exactly right for the first use of a buffer in a frame.
            java.util.Map<Long, BarrierPlan.Tracker> bufferUses = new java.util.HashMap<>();
            FrameDump.maybeDump(ops);
            for (FrameDraws.Operation op : ops) {
                // A framebuffer with no render target: GL calls it incomplete, and a draw into an incomplete
                // framebuffer is discarded. The name is negative, which is not one GL hands out, so nothing else can
                // resolve to it - and the draws that follow are dropped rather than landing on whatever target
                // happened to be bound, which is what a mod's own framebuffer used to do.
                if (voidTarget && !(op instanceof FrameDraws.TargetBind)) {
                    continue;
                }
                // Anything that paints has touched this frame's image by the time the next operation runs. Binding a
                // target does not paint, and the game binds the window at the top of every world pass - counting that
                // as paint is what kept the sky block's top-of-frame copy reading a cleared image.
                if (!(op instanceof FrameDraws.Blit) && !(op instanceof FrameDraws.TargetBind)) {
                    frameDrew = true;
                }
                if (op instanceof FrameDraws.TargetBind bind) {
                    // A switch to the target already being drawn into is what GL would call a no-op; it is recorded
                    // anyway because the game cannot know what the recorder is doing. Ending the instance and opening
                    // it again with LOAD would cost a full attachment load for nothing.
                    FrameRenderTarget next = bind.target() == 0 ? windowTarget : resolveTarget(bind);
                    if (next == null) {
                        // A framebuffer with no render target: the draws into it are discarded until the next
                        // binding, and the instance stays where it is.
                        voidTarget = true;
                        continue;
                    }
                    voidTarget = false;
                    if (next == current) {
                        continue;
                    }
                    vkCmdEndRendering(commandBuffer);
                    // The target being left has finished its pass: this is the only point where its contents are
                    // complete and it is still in the attachment layout, so it moves to the sampled layout here.
                    current.prepareForSampling(commandBuffer);
                    next.prepareForRendering(commandBuffer);
                    next.beginRendering(commandBuffer);
                    current = next;
                    // A new instance starts with the hardware viewport, scissor, pipeline and descriptor sets
                    // undefined, so every cached value is dropped rather than assumed.
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    boundSet = 0L;
                    boundPipeline = 0L;
                    boundIndexBuffer = 0L;
                    continue;
                }
                if (op instanceof FrameDraws.Blit blit) {
                    // The same split a framebuffer copy needs, for the same reason: a transfer cannot happen inside a
                    // rendering instance. Both ends are resolved by handle, so either can be the window or a target.
                    vkCmdEndRendering(commandBuffer);
                    recordBlit(commandBuffer, blit, windowTarget, stack, frameDrew);
                    current.prepareForRendering(commandBuffer);
                    current.beginRendering(commandBuffer);
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    continue;
                }
                if (op instanceof FrameDraws.ReadPixels read) {
                    // The same split as a framebuffer copy, and for the same reason: the copy reads the image the
                    // instance is painting, so the instance is closed around it and reopened with LOAD afterwards.
                    vkCmdEndRendering(commandBuffer);
                    textures.readPixels(commandBuffer, read, current, slot);
                    current.beginRendering(commandBuffer);
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    continue;
                }
                if (op instanceof FrameDraws.FramebufferCopy copy) {
                    // The copy reads the framebuffer this instance is painting, so the instance is closed around it
                    // and reopened with LOAD afterwards. Splitting is the only way to keep both the source content
                    // and the ordering vanilla asked for; Vulkan forbids the copy itself inside a render pass.
                    vkCmdEndRendering(commandBuffer);
                    textures.copyFromFramebuffer(commandBuffer, copy, current, slot);
                    current.beginRendering(commandBuffer);
                    // beginRenderingInstance resets the hardware viewport and scissor to the full extent of the window.
                    // Invalidate the cache so the next draw restores its own viewport and scissor instead of falsely
                    // assuming the hardware state is still what it was before the copy.
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    continue;
                }
                if (op instanceof FrameDraws.TerrainLayer terrainOp) {
                    if (terrain != null) {
                        // The terrain pipelines declare LINE_WIDTH dynamic like every other pipeline here, so the
                        // value has to be set before the first draw with one - a terrain layer is often the frame's
                        // first draw. Terrain rasterises triangles, so 1.0 is the honest value.
                        applyLineWidth(commandBuffer, appliedLineWidth, null);
                        applyBlendConstants(commandBuffer, appliedBlendConstants, null);
                        terrain.recordLayer(commandBuffer, slot, terrainOp.mvp(), terrainOp.layer(),
                                terrainOp.viewX(), terrainOp.viewY(), terrainOp.viewZ(),
                                terrainOp.fogMode(), terrainOp.fogStart(), terrainOp.fogEnd(),
                                terrainOp.fogDensity(), terrainOp.fogColor(), terrainOp.visibleChunks(),
                                terrainOp.alphaTest(), terrainOp.alphaReference(), terrainOp.alphaComparison(), terrainOp.programState(), programs);
                    }
                    // The terrain draw binds its own vertex buffer and descriptor set, so neither can be assumed by
                    // the next streamed draw: rebind the stream's buffer and forget the bound set.
                    if (totalVertexBytes > 0) {
                        vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vertexBuffers[slot].handle()), stack.longs(0L));
                    }
                    boundSet = 0L;
                    boundPipeline = 0L;
                    boundIndexBuffer = 0L;
                    continue;
                }
                if (op instanceof FrameDraws.Clear clearOp) {
                    int mask = clearOp.mask();
                    boolean clearColor = (mask & 0x4000) != 0;
                    boolean clearDepth = (mask & 0x100) != 0;
                    // GL_STENCIL_BUFFER_BIT (0x400). One attachment covers depth and stencil, so a clear of either
                    // is one clear of the depth/stencil aspect - and clearing one of the two would clear the other
                    // with it, which is why the aspect below is DEPTH|STENCIL whenever either bit is set.
                    boolean clearStencil = (mask & 0x400) != 0;
                    int count = (clearColor ? 1 : 0) + ((clearDepth || clearStencil) ? 1 : 0);
                    if (count > 0) {
                        org.lwjgl.vulkan.VkClearAttachment.Buffer clearAttachments =
                                org.lwjgl.vulkan.VkClearAttachment.calloc(count, stack);
                        int atIdx = 0;
                        if (clearColor) {
                            float[] c = clearOp.color();
                            clearAttachments.get(atIdx)
                                    .aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                                    // Named by the operation: a pass writing several colour attachments clears
                                    // them one at a time, and attachment 0 is only the common case.
                                    .colorAttachment(clearOp.colorAttachment());
                            clearAttachments.get(atIdx).clearValue().color()
                                    // The alpha is the game's, not an opaque default. A target cleared to
                                    // (0,0,0,0) and then sampled is the normal case: the entity outline's chain
                                    // starts from a transparent target and blurs its alpha into a shape. Forcing 1
                                    // made every cleared target opaque, so the chain's output was an opaque black
                                    // frame and the composite painted the world out - measured, in a world with a
                                    // glowing entity on screen.
                                    .float32(0, c[0]).float32(1, c[1]).float32(2, c[2]).float32(3, c[3]);
                            atIdx++;
                        }
                        if (clearDepth || clearStencil) {
                            clearAttachments.get(atIdx).aspectMask(
                                    org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                                            | org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT);
                            // GL's clear value for stencil is glClearStencil's. It defaults to 0, which is what this
                            // used to hard-code - and three mods in the pack do change it (modularui, LibrarianLib,
                            // CoFH Core), so the recorded value is passed through now.
                            clearAttachments.get(atIdx).clearValue().depthStencil()
                                    .depth((float) clearOp.depth()).stencil(clearOp.stencil());
                            atIdx++;
                        }
                        // The rectangle is in the coordinates of whatever target is bound *now*, which after a
                        // switch is that target's extent - not the window's. Using the frame's extent drew clears
                        // outside the instance and the validation layers rejected them.
                        int targetWidth = current.width();
                        int targetHeight = current.height();
                        int x = 0;
                        int y = 0;
                        int width = targetWidth;
                        int height = targetHeight;
                        if (clearOp.scissorEnabled()) {
                            int[] box = clearOp.scissorBox();
                            x = Math.max(0, box[0]);
                            y = Math.max(0, targetHeight - box[1] - box[3]);
                            width = Math.min(box[2], targetWidth - x);
                            height = Math.min(box[3], targetHeight - y);
                        }
                        if (width > 0 && height > 0) {
                            org.lwjgl.vulkan.VkClearRect.Buffer clearRects =
                                    org.lwjgl.vulkan.VkClearRect.calloc(1, stack);
                            clearRects.get(0).rect().offset().set(x, y);
                            clearRects.get(0).rect().extent().set(width, height);
                            clearRects.get(0).baseArrayLayer(0);
                            clearRects.get(0).layerCount(1);
                            org.lwjgl.vulkan.VK10.vkCmdClearAttachments(commandBuffer, clearAttachments, clearRects);
                        }
                    }
                    continue;
                }
                if (op instanceof FrameDraws.ApiDrawIndirect indirectOp) {
                    if (api == null) {
                        continue;
                    }
                    // The command buffer is read by the indirect stage, and a compute pass may have written it earlier
                    // in the same frame. Before this the only barrier was the dispatch's own, which flushed every
                    // stage; declaring the read is what lets that be a move from one stage to another.
                    barrierForBuffer(commandBuffer, stack, bufferUses, BarrierPlan.Use.read(indirectOp.commands(),
                            DRAW_INDIRECT_STAGE, INDIRECT_COMMAND_READ));
                    applyLineWidth(commandBuffer, appliedLineWidth, null);
                    applyBlendConstants(commandBuffer, appliedBlendConstants, null);
                    api.recordIndirect(commandBuffer, slot, indirectOp, current);
                    boundPipeline = 0L;
                    boundSet = 0L;
                    boundIndexBuffer = 0L;
                    streamSetsStale = true;
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    continue;
                }
                if (op instanceof FrameDraws.ApiDispatch dispatchOp) {
                    if (api == null) {
                        continue;
                    }
                    // Vulkan forbids a dispatch inside a rendering instance, so the instance is closed around it and
                    // reopened with LOAD - exactly what a copy needs, for a different reason.
                    vkCmdEndRendering(commandBuffer);
                    // The barrier before the dispatch, derived from what each buffer's declaration says the shader
                    // does to it, and from what the frame last did to that buffer. The hand-written version of this
                    // was ALL_COMMANDS on both sides, which is correct and flushes every stage.
                    for (FrameDraws.BufferUse use : dispatchOp.buffers()) {
                        barrierForBuffer(commandBuffer, stack, bufferUses, computeUse(use));
                    }
                    api.recordDispatch(commandBuffer, slot, dispatchOp);
                    // What the dispatch wrote is recorded above and made visible to whatever reads it next, which is
                    // the only place that dependency exists - the old symmetric ALL_COMMANDS here was covering a
                    // reader it could not name, and the reader is named now.
                    //
                    // One dependency does survive, and it is not about the dispatch: the instance below reopens with
                    // LOAD, so it reads the attachments the draws before the dispatch wrote. Ending an instance is
                    // not a barrier, so that read needs one - and it can name the two stages that touch attachments
                    // instead of every stage there is.
                    attachmentBarrier(commandBuffer, stack);
                    current.beginRendering(commandBuffer);
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    boundPipeline = 0L;
                    boundSet = 0L;
                    boundIndexBuffer = 0L;
                    streamSetsStale = true;
                    continue;
                }
                if (op instanceof FrameDraws.ApiFullscreen fullscreenOp) {
                    if (api == null) {
                        net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce("full-screen pass",
                                "a full-screen pass recorded through the render API reached the replay with no API"
                                        + " installed, so it cannot be recorded");
                        continue;
                    }
                    // The same invalidation as an API draw: the API bound its own pipeline, descriptors and vertex
                    // buffer, so nothing the stream had cached survives it.
                    applyLineWidth(commandBuffer, appliedLineWidth, null);
                    applyBlendConstants(commandBuffer, appliedBlendConstants, null);
                    api.recordFullscreen(commandBuffer, slot, fullscreenOp.call(), current);
                    boundPipeline = 0L;
                    boundSet = 0L;
                    boundIndexBuffer = 0L;
                    streamSetsStale = true;
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    continue;
                }
                if (op instanceof FrameDraws.ApiDraw apiOp) {
                    if (api == null) {
                        net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce("api draw",
                                "a draw recorded through the render API reached the replay with no API installed,"
                                        + " so it cannot be recorded");
                        continue;
                    }
                    // Both are declared dynamic by every pipeline here, so they have to hold a value before the first
                    // draw of an instance - and an API draw is often that draw.
                    applyLineWidth(commandBuffer, appliedLineWidth, null);
                    applyBlendConstants(commandBuffer, appliedBlendConstants, null);
                    api.record(commandBuffer, slot, apiOp.call(), current);
                    // The API bound its own pipeline, descriptor sets, vertex and index buffers, so nothing the
                    // stream had cached survives it. Same invalidation a terrain layer does, and for the same reason.
                    boundPipeline = 0L;
                    boundSet = 0L;
                    boundIndexBuffer = 0L;
                    streamSetsStale = true;
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    continue;
                }
                long headStartedAt = SPLIT ? System.nanoTime() : 0L;
                FrameDraws.Draw draw = (FrameDraws.Draw) op;
                // A draw that samples the colour attachment it is drawing into. GL allows it and returns whatever was
                // last written; Vulkan has no such state, so the image is copied once and the copy is sampled. The
                // instance has to close for the copy and reopen afterwards, exactly as a framebuffer copy does - and
                // for the same reason the caches are invalidated: the new instance starts with no pipeline bound and
                // the full-extent viewport.
                if (current.textureId() != 0 && draw.state().samplesTexture()
                        && draw.state().texture() == current.textureId()) {
                    vkCmdEndRendering(commandBuffer);
                    textureSets[indexOfOp + 1] = textures.snapshotOf(commandBuffer, current, current.textureId(),
                            slot);
                    current.beginRendering(commandBuffer);
                    appliedViewport[0] = Integer.MIN_VALUE;
                    appliedScissor[0] = Integer.MIN_VALUE;
                    boundPipeline = 0L;
                    boundSet = 0L;
                    boundIndexBuffer = 0L;
                    streamSetsStale = true;
                }
                indexOfOp++;
                // The main menu's seven blur passes used to be skipped here: twelve-vertex quads that sample the copy
                // and draw it back into the corner of the framebuffer they came from, which was measured to turn the
                // background into one flat colour. That measurement was made before this path was right. The copy is
                // a snapshot - it goes framebuffer -> staging -> texture, with a barrier between the draws that read
                // the texture and the next copy that overwrites it - so each pass blurs the picture a step further,
                // as GL's does. Skipping them left the raw 256x256 panorama magnified to the window, which is the
                // visible block grid that gave the main menu its moire.
                PrimitiveShape shape = PrimitiveShape.ofGlMode(draw.mode());
                VulkanPipeline.VK10Topology topo = VulkanPipeline.VK10Topology.of(shape.topology());
                DrawState ds = draw.state();
                boolean[] mask = ds.colorMask();
                int channels = (mask[0] ? org.lwjgl.vulkan.VK10.VK_COLOR_COMPONENT_R_BIT : 0)
                        | (mask[1] ? org.lwjgl.vulkan.VK10.VK_COLOR_COMPONENT_G_BIT : 0)
                        | (mask[2] ? org.lwjgl.vulkan.VK10.VK_COLOR_COMPONENT_B_BIT : 0)
                        | (mask[3] ? org.lwjgl.vulkan.VK10.VK_COLOR_COMPONENT_A_BIT : 0);

                // Read once per draw: an offscreen target inverts the viewport, hence the winding, hence the front face.
                boolean targetFlipsWinding = current.flipsVertically();
                // Both rectangles are in the *bound target's* coordinates: GL's viewport and scissor count their y
                // from the bottom of whichever framebuffer is current, so the flip has to use that target's height.
                // Using the window's was a real bug: a 256-high viewport inside a 480-high frame was placed at
                // y = 480 - 256 = 224 in a 256-tall target, leaving one eighth of it visible - a 96x96 quad came out
                // 96x32, which is exactly what the composite self-test showed.
                int targetWidth = current.width();
                int targetHeight = current.height();
                applyScissor(commandBuffer, scissor, appliedScissor, draw.state(), targetWidth, targetHeight);

                // The two paths want opposite viewport flips, and this is the subtlest thing in the whole renderer.
                //
                // A recorded draw arrives with GL-oriented clip space and the stream path pre-inverts it (the mvp's
                // second row is negated), so what it needs is one more inversion to land display-correct in the
                // window - and both inside a target, where the flip is what makes the target's storage GL's.
                //
                // A *program* draw with a matrix of its own has no such pre-inversion - that matrix produced GL clip
                // space - so it needs exactly the opposite. Into the window that is the flip (clip +1 is the top of
                // the picture, and only a negative viewport puts it in row 0); into a target the viewport must stay
                // unflipped, because the target is already stored bottom-up and clip +1 has to reach its last row.
                //
                // A program that reads the *push-constant* matrix is the other case, and it is the common one now that
                // the fixed-function translation maps gl_ModelViewProjectionMatrix to it: that matrix is the stream's
                // own, already negated by writeMvp, so the shader has done the stream path's inversion. Giving it the
                // program path's opposite flip inverted it a second time, and the two mirrors cancelled: every part of
                // a model drawn with one of Immersive Intelligence's shaders came out reflected across the middle of
                // the screen - a magazine under the gun became a belt of cartridges against the top-right edge.
                boolean ownMatrix = ds.program() != null && !ds.program().usesFixedFunctionMatrix();
                boolean programFlips = ownMatrix ? !current.flipsVertically() : current.flipsVertically();
                // The winding is a *second* question, and it is the one that decides whether the quad survives culling.
                // The stream path mirrors clip y with its matrix and the target's viewport mirrors it again, so its
                // pipeline says "clockwise" exactly when the target's viewport is flipped. A program's own matrix
                // does no mirroring, which leaves the viewport as the only one - so the count that front face cares
                // about is the *target's* flip, not the flip applied here. Passing this draw's own flip instead culled
                // the blit experiment's quad away entirely: an odd number of mirrors is counter-clockwise, and the
                // pipeline was told to expect clockwise.
                //
                // Both cases end up with one mirror - the viewport for a program's own matrix, the matrix for the
                // fixed-function one - which is why this value is the same for both and did not have to change with
                // the flip above.
                boolean programWinding = current.flipsVertically();

                if (ds.program() != null) {
                    // A program of the game's own: its pipeline, its block, its samplers. Nothing the stream has
                    // cached applies to it, and everything it binds has to be rebound for the next streamed draw.
                    if (programs == null) {
                        throw new IllegalStateException("a draw carries program " + ds.program().id()
                                + " but no program cache is installed");
                    }
                    applyViewport(commandBuffer, viewport, appliedViewport, draw.state(), targetWidth, targetHeight,
                            programFlips);
                    applyLineWidth(commandBuffer, appliedLineWidth, ds);
                    applyBlendConstants(commandBuffer, appliedBlendConstants, ds);
                    // The program reads the same push block the stream shader does - gl_ModelViewProjectionMatrix is
                    // translated to outlandsMvp - so it has to be pushed before the draw. It was not: the program
                    // path bound its pipeline, its descriptors and its buffers and then drew with whatever matrix
                    // the last streamed draw had left behind, which placed every shader-drawn part of a model at the
                    // previous part's transform.
                    programs.record(commandBuffer, slot, ds, topo, programWinding, constants);
                    // A program draw keeps the push path, so it has no draw-data entry: instance 0 it is.
                    issueDraw(commandBuffer, draw, shape, offsets[indexOfOp], indexOffsets[indexOfOp], slot, 0);
                    boundPipeline = 0L;
                    boundSet = 0L;
                    continue;
                }

                // This draw's own block, written before anything reads it. No comparison with the previous draw's
                // state: every draw gets its own entry whether it changed or not, which is what makes the pipeline
                // state stay put across draws.
                long packStartedAt = SPLIT ? System.nanoTime() : 0L;
                packDrawData(drawData, drawDataFloats, indexOfOp, draw.state());
                long postStartedAt = SPLIT ? System.nanoTime() : 0L;
                if (SPLIT) {
                    packNanos += postStartedAt - packStartedAt;
                    headNanos += packStartedAt - headStartedAt;
                }
                applyViewport(commandBuffer, viewport, appliedViewport, draw.state(), targetWidth, targetHeight,
                        targetFlipsWinding);
                applyLineWidth(commandBuffer, appliedLineWidth, ds);
                applyBlendConstants(commandBuffer, appliedBlendConstants, ds);
                if (SPLIT) {
                    postNanos += System.nanoTime() - postStartedAt;
                }
                // Compared as one value rather than as a dozen fields: the key is a record, so a field added to it
                // is compared without anyone remembering to extend a condition here. The version of this that listed
                // the fields by hand would have gone on reusing a pipeline across a stencil change, silently.
                long stateStartedAt = SPLIT ? System.nanoTime() : 0L;
                VulkanPipeline.PipelineState wanted = VulkanPipeline.PipelineState.of(topo, ds, targetFlipsWinding);
                if (FrameDump.active() && renderTargets != null
                        && renderTargets.byTextureId(ds.texture()) != null) {
                    // What the pipeline for a draw that samples a render target was built with. The dump's own line
                    // carries the GL state; the winding is the renderer's own decision, and a sphere drawn inside-out
                    // with the wrong front face is culled away entirely - which looks exactly like a texture that
                    // sampled nothing.
                    FrameDump.note(String.format(java.util.Locale.ROOT,
                            "draw %d samples target %d: topology=%s flippedWinding=%b cull=%b cullFaces=%d"
                                    + " blend=(%d,%d,%d,%d) projective=%b alphaTest=%b/%d/%.3f",
                            indexOfOp, ds.texture(), topo, wanted.flippedWinding(), wanted.cull(), wanted.cullFaces(),
                            wanted.srcColor(), wanted.dstColor(), wanted.srcAlpha(), wanted.dstAlpha(),
                            ds.projectiveTextureCoordinates(),
                            ds.alphaTest(), ds.alphaComparison(), ds.alphaReference()));
                }
                VulkanPipeline pipeline;
                if (cachedPipeline != null && wanted.equals(cachedPipelineState)) {
                    pipeline = cachedPipeline;
                } else {
                    pipeline = pipelineFor(wanted);
                    cachedPipelineState = wanted;
                    cachedPipeline = pipeline;
                }
                if (pipeline.handle() != boundPipeline) {
                    vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.handle());
                    boundPipeline = pipeline.handle();
                }
                if (textureSets[indexOfOp] != boundSet || streamSetsStale) {
                    // Both of the stream's sets, together: set 1 is the lightmap and a program draw may have replaced
                    // it since this was last bound.
                    callsDescriptor++;
                    vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.layout(), 0,
                            stack.longs(textureSets[indexOfOp], descriptors.lightmapSet(slot)), null);
                    boundSet = textureSets[indexOfOp];
                    streamSetsStale = false;
                }
                long issueStartedAt = SPLIT ? System.nanoTime() : 0L;
                if (SPLIT) {
                    stateNanos += issueStartedAt - stateStartedAt;
                }
                issueDraw(commandBuffer, draw, shape, offsets[indexOfOp], indexOffsets[indexOfOp], slot, indexOfOp);
                if (SPLIT) {
                    issueNanos += System.nanoTime() - issueStartedAt;
                }
            }
        }
        if (SPLIT) {
            loopNanos += System.nanoTime() - loopStartedAt;
        }
    }

    /**
     * Makes the attachment writes before a dispatch visible to the rendering instance that reopens after it.
     *
     * <p>This is the one dependency the dispatch itself does not own. The instance is closed around the dispatch and
     * reopened with {@code LOAD}, which reads the colour and depth attachments the earlier draws wrote - and ending an
     * instance is not a barrier. The stages named are the two that touch attachments, rather than every stage there
     * is: nothing else can be the source of an attachment write.</p>
     */
    private static void attachmentBarrier(VkCommandBuffer commandBuffer,
                                          org.lwjgl.system.MemoryStack stack) {
        long attachmentStages = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
        org.lwjgl.vulkan.VkMemoryBarrier2.Buffer barrier =
                org.lwjgl.vulkan.VkMemoryBarrier2.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcStageMask(attachmentStages)
                .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                .dstStageMask(attachmentStages)
                .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
        org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(commandBuffer,
                org.lwjgl.vulkan.VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barrier));
    }

    /** The indirect stage that reads a draw's parameters out of a buffer. */    private static final long DRAW_INDIRECT_STAGE = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT;
    private static final long INDIRECT_COMMAND_READ = org.lwjgl.vulkan.VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT;

    /** The stage a dispatch reads and writes its storage buffers at. */
    private static final long COMPUTE_STAGE = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;

    /**
     * The access bits a declared {@link net.minecraftforge.client.render.api.Access} implies for a compute shader.
     *
     * <p>Read and write are returned as one mask because the shader decides both: {@code READ} is a read at
     * {@code SHADER_READ}, {@code WRITE} a write at {@code SHADER_WRITE}. Which of the two a barrier has to name is the
     * derivation's question, not this mapping's - an {@code Access} describes the shader, not the barrier.</p>
     */
    private static long computeAccess(net.minecraftforge.client.render.api.Access access) {
        return switch (access) {
            case READ -> org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_READ_BIT;
            case WRITE -> org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT;
            case READ_WRITE -> org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_READ_BIT
                    | org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT;
        };
    }

    /**
     * The use a dispatch makes of one buffer, as the derivation wants it.
     *
     * <p>Read and write are split apart from the declared {@code Access} because a barrier needs them separately: what
     * has to be made available, and what is performed. A {@code READ_WRITE} buffer is both in the same command, which
     * is the shape a compute pass that updates its input in place has.</p>
     */
    private static BarrierPlan.Use computeUse(FrameDraws.BufferUse use) {
        long all = computeAccess(use.access());
        long write = use.access() == net.minecraftforge.client.render.api.Access.READ
                ? 0L
                : org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT;
        return new BarrierPlan.Use(use.buffer(), COMPUTE_STAGE, all & ~write, write);
    }

    /**
     * Emits the barrier the derivation says this use needs, and records the use.
     *
     * <p>Nothing is emitted when the derivation says there is no hazard - two reads of the same buffer, or a second use
     * at a stage the earlier barrier already covered. That is the whole point: the hand-written version emitted one
     * {@code ALL_COMMANDS} barrier per dispatch regardless.</p>
     *
     * <p>One barrier per buffer rather than one batched call: a buffer's barrier names its own source stage, and the
     * buffers a dispatch touches generally come from different places. Batching them would need a common source mask,
     * which is the conservative answer this exists to avoid.</p>
     */
    private static void barrierForBuffer(VkCommandBuffer commandBuffer,
                                          org.lwjgl.system.MemoryStack stack,
                                          java.util.Map<Long, BarrierPlan.Tracker> trackers,
                                          BarrierPlan.Use use) {
        BarrierPlan.Barrier barrier = trackers
                .computeIfAbsent(use.resource(), BarrierPlan.Tracker::new)
                .before(use);
        if (barrier == null) {
            return;
        }
        org.lwjgl.vulkan.VkBufferMemoryBarrier2.Buffer imageBarrier =
                org.lwjgl.vulkan.VkBufferMemoryBarrier2.calloc(1, stack);
        imageBarrier.get(0)
                .sType$Default()
                .srcStageMask(barrier.srcStage())
                .srcAccessMask(barrier.srcAccess())
                .dstStageMask(barrier.dstStage())
                .dstAccessMask(barrier.dstAccess())
                .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                .buffer(barrier.resource())
                .offset(0L)
                .size(org.lwjgl.vulkan.VK10.VK_WHOLE_SIZE);
        org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(commandBuffer, org.lwjgl.vulkan.VkDependencyInfo
                .calloc(stack).sType$Default().pBufferMemoryBarriers(imageBarrier));
    }

    /**
     * Binds the index buffer if the draw needs one and issues it, at the offset its vertices were packed to.
     *
     * <p>Shared by the two paths on purpose: a program draw differs in its pipeline and descriptors, not in how a
     * triangle fan becomes indices or where its vertices live. Duplicating this would let the two drift apart in the
     * one place where a mistake is a misaligned mesh rather than an error.</p>
     */
    private void issueDraw(VkCommandBuffer commandBuffer, FrameDraws.Draw draw, PrimitiveShape shape,
                           int vertexOffset, int indexOffset, int slot, int firstInstance) {
        if (shape.needsIndexing()) {
            boolean staticQuad = isStaticQuad(shape, draw.vertexCount());
            long neededIndexBuffer = staticQuad ? staticQuadIndexBuffer.handle() : indexBuffers[slot].handle();
            if (boundIndexBuffer != neededIndexBuffer) {
                callsIndexBind++;
                vkCmdBindIndexBuffer(commandBuffer, neededIndexBuffer, 0L,
                        org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
                boundIndexBuffer = neededIndexBuffer;
            }
            callsDraw++;
            vkCmdDrawIndexed(commandBuffer, shape.indexCount(draw.vertexCount()), 1, indexOffset,
                    vertexOffset / VertexConverter.STRIDE, firstInstance);
        } else {
            callsDraw++;
            vkCmdDraw(commandBuffer, draw.vertexCount(), 1, vertexOffset / VertexConverter.STRIDE, firstInstance);
        }
    }

    /**
     * Sets the viewport for a draw, if it differs from the last one applied.
     *
     * <p>The Y is converted: {@code glViewport} counts from the bottom, Vulkan from the top. That conversion is what
     * makes the main menu's {@code viewport(0, 0, 256, 256)} land in the bottom-left corner where the blur expects to
     * find it, rather than in the top-left where a straight copy of the numbers would put it.</p>
     */
    /**
     * Sets the line width if it changed since the last draw in this command buffer.
     *
     * <p>Clamped through the device, not passed through: a width outside {@code lineWidthRange} is a validation
     * error, and without {@code wideLines} the only legal value is 1.0. GL clamps for the same reason, so a mod that
     * asks for 8.0 on a device that tops out at 4.0 gets 4.0 in both APIs.</p>
     */
    /**
     * Sets the blend constants, which every pipeline declares dynamic.
     *
     * <p>Same shape as the line width, and for the same reason: the value is per draw, so baking it into the pipeline
     * would mean one pipeline per blend colour. A draw with no state gets GL's default of all zeros - and that has
     * to be sent explicitly, because a dynamic state that was never set is a validation error.</p>
     */
    private void applyBlendConstants(VkCommandBuffer commandBuffer, float[][] applied, DrawState state) {
        float[] want = state != null ? state.blendColor() : ZERO_BLEND_CONSTANTS;
        if (applied[0][0] == want[0] && applied[0][1] == want[1] && applied[0][2] == want[2]
                && applied[0][3] == want[3]) {
            return;
        }
        movedBlend++;
        System.arraycopy(want, 0, applied[0], 0, 4);
        org.lwjgl.vulkan.VK10.vkCmdSetBlendConstants(commandBuffer, applied[0]);
    }

    private static final float[] ZERO_BLEND_CONSTANTS = {0.0F, 0.0F, 0.0F, 0.0F};

    private void applyLineWidth(VkCommandBuffer commandBuffer, float[] applied, DrawState state) {
        float width = context.clampLineWidth(state != null ? state.lineWidth() : 1.0F);
        if (applied[0] == width) {
            return;
        }
        applied[0] = width;
        movedLineWidth++;
        org.lwjgl.vulkan.VK10.vkCmdSetLineWidth(commandBuffer, width);
    }

    private static void applyViewport(VkCommandBuffer commandBuffer, org.lwjgl.vulkan.VkViewport.Buffer viewport,
                                      int[] applied, DrawState state, int frameWidth, int frameHeight,
                                      boolean flipVertically) {
        int x = 0;
        int y = 0;
        int width = frameWidth;
        int height = frameHeight;
        if (state != null && state.hasViewport()) {
            int[] box = state.viewport();
            x = box[0];
            y = frameHeight - box[1] - box[3];
            width = box[2];
            height = box[3];
        }
        if (flipVertically) {
            // A negative height is Vulkan's own way to invert y (core since 1.1), and it is the closest thing to GL's
            // bottom-up target: the same draw lands in the rows a GL driver would put it in.
            y = y + height;
            height = -height;
        }
        if (applied[0] == x && applied[1] == y && applied[2] == width && applied[3] == height) {
            return;
        }
        applied[0] = x;
        applied[1] = y;
        applied[2] = width;
        applied[3] = height;
        movedViewport++;

        viewport.get(0).x((float) x).y((float) y).width((float) width).height((float) height)
                .minDepth(0.0f).maxDepth(1.0f);
        org.lwjgl.vulkan.VK10.vkCmdSetViewport(commandBuffer, 0, viewport);
    }

    /**
     * Sets the scissor rectangle for a draw, if it differs from the last one applied.
     *
     * <p><b>The Y is converted, not passed through.</b> {@code glScissor} takes its origin at the bottom-left and the
     * game computes the rectangle that way; Vulkan's scissor origin is the top-left. Handing GL's rectangle straight
     * over clips the mirror image of the intended area, which on the mod list means the wrong part of a scrolling
     * name is hidden - a mild-looking symptom for a fully wrong rectangle.</p>
     */
    private static void applyScissor(VkCommandBuffer commandBuffer, org.lwjgl.vulkan.VkRect2D.Buffer scissor,
                                     int[] applied, DrawState state, int viewportWidth, int viewportHeight) {
        int x = 0;
        int y = 0;
        int width = viewportWidth;
        int height = viewportHeight;
        if (state != null && state.scissorEnabled()) {
            int[] box = state.scissor();
            x = box[0];
            // GL measures from the bottom, Vulkan from the top.
            y = viewportHeight - box[1] - box[3];
            width = box[2];
            height = box[3];
        }
        if (applied[0] == x && applied[1] == y && applied[2] == width && applied[3] == height) {
            return;
        }
        applied[0] = x;
        applied[1] = y;
        applied[2] = width;
        applied[3] = height;

        movedScissor++;
        scissor.get(0).offset().x(x).y(y);
        scissor.get(0).extent().width(width).height(height);
        org.lwjgl.vulkan.VK10.vkCmdSetScissor(commandBuffer, 0, scissor);
    }

    /**
     * Writes a draw's matrix with Vulkan's clip-space Y direction applied.
     *
     * <p>The game's matrices are built for GL, where NDC Y points up; Vulkan's points down. Feeding them through
     * unchanged mirrors the whole frame vertically, which is invisible on a symmetric test pattern and obvious on a
     * panorama: the ground ends up at the top and the sky face shows up overhead.</p>
     *
     * <p>The fix is the same matrix for every draw - premultiplying by {@code diag(1, -1, 1, 1)} - rather than a
     * per-path special case, because the flip belongs to the clip space, not to any one phase: the GUI's ortho and
     * the world's perspective are both GL-style and both need it. Negating row 1 in place is that premultiply, and
     * it costs four multiplies instead of a matrix multiply per draw.</p>
     */
    /** A colour as RGBA8, which is how the push constant carries it: four floats were 12 bytes it did not have. */
    private static int packColor(float[] colour) {
        int r = Math.round(Math.max(0.0F, Math.min(1.0F, colour[0])) * 255.0F);
        int g = Math.round(Math.max(0.0F, Math.min(1.0F, colour[1])) * 255.0F);
        int b = Math.round(Math.max(0.0F, Math.min(1.0F, colour[2])) * 255.0F);
        int a = Math.round(Math.max(0.0F, Math.min(1.0F, colour[3])) * 255.0F);
        return r | (g << 8) | (b << 16) | (a << 24);
    }

    /** {@code GL_FLAT}: the shade model whose primitives take one colour. */
    private static final int GL_FLAT = 7424;

    /**
     * {@code glAlphaFunc}'s comparison as the three-bit index the fragment shaders read: {@code glComparison - 512},
     * so {@code GL_NEVER} is 0 and {@code GL_ALWAYS} is 7. A value outside the eight is clamped rather than thrown -
     * it cannot arrive from a GL enum, and refusing a draw over it would fail the frame.
     */
    static int alphaComparisonIndex(int glComparison) {
        return Math.max(0, Math.min(7, glComparison - 512));
    }

    /**
     * Fills the 128-byte push block for one draw and pushes it.
     *
     * <p>One packing path for both kinds of draw, because they read the same block: the stream shader takes the
     * matrix and the fixed-function state from it, and a mod's program reads the matrix out of it because
     * {@link net.minecraftforge.client.render.vulkan.shader.GlslPreprocessor} translates
     * {@code gl_ModelViewProjectionMatrix} to {@code outlandsMvp}.</p>
     */
    static void pushConstants(VkCommandBuffer commandBuffer, long layout, ByteBuffer constants,
                                      DrawState state) {
        java.nio.FloatBuffer push = constants.asFloatBuffer();
        packConstants(constants, 0, push, state);
        pushConstantsBytes(commandBuffer, layout, constants);
    }

    /**
     * Pushes a block that is already packed.
     *
     * <p>Split from {@link #pushConstants} for the caller that has no draw state to pack from: the API packs its own
     * uniform block, and the push it needs is byte-for-byte the same call.</p>
     */
    static void pushConstantsBytes(VkCommandBuffer commandBuffer, long layout, ByteBuffer constants) {
        constants.position(0);
        constants.limit(VulkanPipeline.PUSH_CONSTANT_BYTES);
        callsPush++;
        vkCmdPushConstants(commandBuffer, layout,
                org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT
                        | org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT,
                0, constants);
    }

    /** The block itself: the matrix, then the fixed-function state the stream shader reads. */
    /**
     * Packs one draw's block at its own stride in the draw-data buffer.
     *
     * <p>Package-private so a test can pack several draws into one buffer and check they do not overlap: the offsets
     * here are in two units at once - bytes for the scalars, floats for the matrix - and getting one of them wrong is
     * an exception at best and a wrong picture at worst.</p>
     */
    static void packDrawData(ByteBuffer target, java.nio.FloatBuffer floats, int drawIndex, DrawState state) {
        packConstants(target, drawIndex * DRAW_DATA_BYTES, floats, state);
    }

    private static void packConstants(ByteBuffer constants, int base, java.nio.FloatBuffer push, DrawState state) {
        // The scalars are written through the byte view, the matrix through a float view: two different index units
        // for one block. Writing the matrix at the byte offset put the second draw's block at byte 512 of a 128-byte
        // view, which is how this was found.
        writeMvp(push, base / Float.BYTES, state.mvp());
        float[] fogColor = state.fogColor();
        float[] overlayColor = state.overlayColor();
        constants.putFloat(base + 64, fogColor[0]);
        constants.putFloat(base + 68, fogColor[1]);
        constants.putFloat(base + 72, fogColor[2]);
        constants.putFloat(base + 76, fogColor[3]);
        // Packed RGBA8: the block was full, and a colour is the cheapest thing in it to compress.
        constants.putInt(base + 80, packColor(overlayColor));
        constants.putFloat(base + 84, state.alphaReference());
        // Bit 0 alpha test, bits 1-2 flip mode, bits 3-4 overlay mode (1 a light was replaced, 2 the texture, 0 the
        // hurt-flash mix), bit 5 radial fog. The stream path has no flip mode of its own, so that field stays 0 here;
        // the radial case needs no bit because a zero tangent already means GL's planar distance.
        // Bits 6-8 carry the alpha test's comparison function, so a mod that sets GL_ALWAYS or GL_LEQUAL gets the
        // test it asked for instead of a failed frame.
        // Bit 9: the uv is a projective texture coordinate that the fragment stage still has to divide by its own
        // clip w. Bit 8 is the top of the alpha comparison, so this starts at 9.
        int comparison = alphaComparisonIndex(state.alphaComparison());
        constants.putInt(base + 88, (state.alphaTest() ? 1 : 0) | ((state.overlayMode() & 3) << 3)
                | (comparison << 6) | (state.projectiveTextureCoordinates() ? 1 << 9 : 0));
        constants.putInt(base + 92, state.fogMode());
        constants.putFloat(base + 96, state.fogStart());
        constants.putFloat(base + 100, state.fogEnd());
        constants.putFloat(base + 104, state.fogDensity());
        constants.putFloat(base + 108, state.fogTanX());
        constants.putFloat(base + 112, state.fogTanY());
        constants.putFloat(base + 116, state.pointSize());
    }

    /** @param base index in floats, not bytes */
    private static void writeMvp(java.nio.FloatBuffer target, int base, float[] mvp) {
        for (int i = 0; i < 16; i++) {
            target.put(base + i, mvp[i]);
        }
        // Column-major: row 1 is Y (negated for Vulkan NDC) and row 2 is Z (remapped to [0, w]).
        for (int col = 0; col < 16; col += 4) {
            target.put(base + col + 1, -target.get(base + col + 1));
            target.put(base + col + 2, 0.5F * (target.get(base + col + 2) + target.get(base + col + 3)));
        }
    }



    /**
     * The target a recorded switch names.
     *
     * <p>A missing target is a released one - a framebuffer deleted while a draw list still referred to it - and
     * continuing would draw into freed memory, so it is an exception that names the handle.</p>
     */
    /**
     * Records one {@code glBlitFramebuffer} as a {@code vkCmdBlitImage}.
     *
     * <p><b>Both ends by handle.</b> {@code 0} is the window's image, anything else is looked up among the targets the
     * game created - a mod naming a GL framebuffer is naming one of those, because that is the id the game's
     * {@code Framebuffer} carries on this path.</p>
     *
     * <p><b>The rectangles are GL's, and the images are not.</b> GL counts from the bottom of the framebuffer, Vulkan
     * from the top, so each end's rows are flipped against its own height - a blit between two differently sized
     * framebuffers flips them by different amounts, which is why this is not one shared offset.</p>
     *
     * <p><b>Colour only.</b> A depth or stencil mask is reported by the facade before it gets here; the colour part runs
     * because a caller asking for both usually wants the picture.</p>
     */
    private void recordBlit(VkCommandBuffer commandBuffer, FrameDraws.Blit blit, FrameRenderTarget windowTarget,
                            MemoryStack stack, boolean frameDrew) {
        FrameRenderTarget source = blit.source() == 0 ? windowTarget : targetByHandle(blit.source());
        FrameRenderTarget destination = blit.destination() == 0 ? windowTarget : targetByHandle(blit.destination());
        // A copy of the window made before this frame drew anything is a copy of the *previous* frame - that is what
        // GL's framebuffer holds at the top of a frame, because the back buffer still contains the last finished
        // picture. A Vulkan swapchain image holds nothing of the sort: this backend moves it out of UNDEFINED and
        // clears it, so the sky block's copy took a black image and drew a black face. The previous frame is
        // therefore kept in an image of its own, and a copy from the top of a frame reads that.
        long retainedSource = 0L;
        if (source == windowTarget && !frameDrew) {
            retainedSource = source.retainedPreviousImage();
            if (retainedSource == 0L) {
                // Nothing retained yet: turn retention on so the next frame's copy has an answer. Reported once,
                // because the first such copy genuinely cannot be answered and the mod deserves to know why.
                source.requestFrameRetention();
                FrameStates.reportSkippedOnce("framebuffer copy before the frame drew anything",
                        "this renderer discards the previous frame's image, so a copy made at the top of a frame gets"
                                + " an empty picture once; the frame's last image is retained from the next one on");
            }
        }
        if (source == null || destination == null) {
            return;
        }
        if (source == destination) {
            // GL forbids a blit from a framebuffer to itself; nothing to do, and drawing it would be a validation
            // error about overlapping regions.
            return;
        }
        // Out of the attachment layout, at both ends, by whatever route each end needs (a target tracks its own).
        long sourceImage = source.colorImage();
        if (retainedSource != 0L) {
            // The retained frame is left in the transfer-source layout, and it is not an attachment: nothing to move.
            sourceImage = retainedSource;
        } else if (source instanceof VulkanRenderTarget target) {
            target.prepareForBlit(commandBuffer, false);
        } else {
            VulkanImage.transitionForTransfer(commandBuffer, stack, sourceImage,
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        }
        if (destination instanceof VulkanRenderTarget target) {
            target.prepareForBlit(commandBuffer, true);
        } else {
            VulkanImage.transitionForTransfer(commandBuffer, stack, destination.colorImage(),
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        }

        try (MemoryStack region = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageBlit.Buffer blitRegion = org.lwjgl.vulkan.VkImageBlit.calloc(1, region);
            blitRegion.get(0).srcSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            blitRegion.get(0).dstSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            // GL's y is bottom-up; the images' is top-down.
            blitRegion.get(0).srcOffsets(0).set(blit.sourceX0(), source.height() - blit.sourceY1(), 0);
            blitRegion.get(0).srcOffsets(1).set(blit.sourceX1(), source.height() - blit.sourceY0(), 1);
            blitRegion.get(0).dstOffsets(0).set(blit.destinationX0(), destination.height() - blit.destinationY1(), 0);
            blitRegion.get(0).dstOffsets(1).set(blit.destinationX1(), destination.height() - blit.destinationY0(), 1);
            org.lwjgl.vulkan.VK10.vkCmdBlitImage(commandBuffer, sourceImage,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    destination.colorImage(), org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    blitRegion, blit.filter() == 9729
                            ? org.lwjgl.vulkan.VK10.VK_FILTER_LINEAR
                            : org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST);
        }

        if (destination instanceof VulkanRenderTarget target) {
            target.prepareForRendering(commandBuffer);
        } else {
            VulkanImage.transitionForTransfer(commandBuffer, stack, destination.colorImage(),
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL);
        }
        if (retainedSource != 0L) {
            // Left in TRANSFER_SRC on purpose: the next frame's top-of-frame copy reads it again.
        } else if (source instanceof VulkanRenderTarget target) {
            target.prepareForRendering(commandBuffer);
        } else {
            VulkanImage.transitionForTransfer(commandBuffer, stack, sourceImage,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL);
        }
    }

    /** A render target by the texture handle the game samples it under, or {@code null} when there is none. */
    private FrameRenderTarget targetByHandle(int handle) {
        return renderTargets == null ? null : renderTargets.byTextureId(handle);
    }

    private FrameRenderTarget resolveTarget(FrameDraws.TargetBind bind) {
        if (bind.target() < 0) {
            // A framebuffer with no render target: the shim's name for one a mod created itself. GL's answer to a
            // framebuffer with no attachment is that it is incomplete, and the draws into it are discarded.
            return null;
        }
        FrameRenderTarget target = renderTargets == null ? null : renderTargets.byTextureId(bind.target());
        if (target == null) {
            throw new IllegalStateException("the frame asked to draw into render target " + bind.target() + " ("
                    + bind.width() + "x" + bind.height() + "), which does not exist any more. A framebuffer was"
                    + " deleted while a draw list still referred to it.");
        }
        return target;
    }

    private VulkanPipeline pipelineFor(VulkanPipeline.PipelineState state) {
        // Temporary: a new state means a new shader compile and a new pipeline object, and both are the kind of cost
        // that shows up as "the first seconds of a world are slow". Counted so it can be ruled in or out.
        VulkanPipeline existing = pipelines.get(state);
        if (existing != null) {
            return existing;
        }
        long startedAt = System.nanoTime();
        VulkanPipeline created = VulkanPipeline.create(device, vertex, fragment, colorFormat, depthFormat,
                descriptors.pipelineLayout(), descriptors.layout(), state);
        pipelineNanos += System.nanoTime() - startedAt;
        pipelineCreations++;
        pipelines.put(state, created);
        return created;
    }

    private static long pipelineNanos;
    private static int pipelineCreations;

    /**
     * Temporary: the native calls one replay makes, per kind.
     *
     * <p>The replay costs 3-4 us a draw and only a couple of those calls are per draw, so the question is which ones
     * and how many. Push constants is the suspect: every entity part has its own model-view matrix, so the elision
     * that skips an unchanged push never fires for them.</p>
     */
    private static int replays;
    private static int callsPush;
    private static int callsDescriptor;
    private static int callsIndexBind;
    private static int callsVertexBind;
    private static int callsDraw;
    private static long convertNanos;
    /**
     * Whether the draw loop's time is split by part, off unless asked for.
     *
     * <p>Six {@code nanoTime} calls a draw is 0.14 ms of a frame of a thousand draws - a tenth of the recording it is
     * measuring - so it is a property like the other probes, not something every run pays.</p>
     */
    private static final boolean SPLIT = Boolean.getBoolean("outlands.probe.record");

    /** The draw loop's own split, so a per-draw microsecond has a name before it has a fix. */
    private static long loopNanos;
    private static long headNanos;
    private static long packNanos;
    private static long postNanos;
    private static long stateNanos;
    private static long issueNanos;
    /** How often a draw actually moved a dynamic setting, which is the untimed work left in the loop. */
    private static int movedViewport;
    private static int movedScissor;
    private static int movedLineWidth;
    private static int movedBlend;
    private static long convertedVertices;

    /** The native calls the replay makes per frame, by kind. */
    public static String callReport() {
        int n = Math.max(1, replays);
        String report = String.format(java.util.Locale.ROOT,
                "%d push, %d descriptor, %d vertex bind, %d index bind, %d draw a frame",
                callsPush / n, callsDescriptor / n, callsVertexBind / n, callsIndexBind / n, callsDraw / n);
        replays = 0;
        callsPush = 0;
        callsDescriptor = 0;
        callsVertexBind = 0;
        callsIndexBind = 0;
        callsDraw = 0;
        return report;
    }

    /** How long the replay spent converting vertices, and how many it converted. */
    public static String convertReport() {
        String report = String.format(java.util.Locale.ROOT, "%.2f", convertNanos / 1_000_000.0)
                + " ms for " + convertedVertices + " vertices";
        if (convertedVertices > 0) {
            report += String.format(java.util.Locale.ROOT, " (%.0f ns each)", convertNanos / (double) convertedVertices);
        }
        convertNanos = 0;
        convertedVertices = 0;
        return report;
    }

    /**
     * Temporary: where the draw loop's time goes, per frame, in milliseconds.
     *
     * <p>Four numbers because they have four different fixes: the pack is a 128-byte write, the pipeline is a record
     * the size of the fixed-function state and an equality test against the last one, the issue is the native call,
     * and "other" is everything else in the loop - the state comparisons, the shape and topology lookups, and
     * whatever was not thought of.</p>
     */
    public static String splitReport() {
        if (!SPLIT) {
            return null;
        }
        int n = Math.max(1, replays);
        String report = String.format(java.util.Locale.ROOT,
                "draw loop %.2f ms a frame: head %.2f / pack %.2f / viewport %.2f / pipeline %.2f"
                        + " / issue %.2f / other %.2f, state moved vp %d sc %d lw %d bc %d a frame",
                loopNanos / 1e6 / n, headNanos / 1e6 / n, packNanos / 1e6 / n, postNanos / 1e6 / n,
                stateNanos / 1e6 / n, issueNanos / 1e6 / n,
                (loopNanos - headNanos - packNanos - postNanos - stateNanos - issueNanos) / 1e6 / n,
                movedViewport / n, movedScissor / n, movedLineWidth / n, movedBlend / n);
        loopNanos = 0;
        headNanos = 0;
        packNanos = 0;
        postNanos = 0;
        stateNanos = 0;
        issueNanos = 0;
        movedViewport = 0;
        movedScissor = 0;
        movedLineWidth = 0;
        movedBlend = 0;
        return report;
    }

    /** How many pipelines the frame path has built, and how long that took. */
    public static String pipelineReport() {
        String report = pipelineCreations + " created in "
                + String.format(java.util.Locale.ROOT, "%.1f", pipelineNanos / 1_000_000.0) + " ms";
        pipelineCreations = 0;
        pipelineNanos = 0;
        return report;
    }

    /** The lightmap image the shared set 1 currently points at per slot. */
    private final long[] lightmapImage = new long[VulkanSwapchain.FRAMES_IN_FLIGHT];
    private final long[] lightmapSampler = new long[VulkanSwapchain.FRAMES_IN_FLIGHT];

    /**
     * Updates descriptor set 1 to point at the game's lightmap for this slot.
     *
     * <p>Called before the rendering instance opens so any staging upload and layout transition happens outside
     * the render pass.</p>
     */
    private void updateLightmapDescriptor(VkCommandBuffer commandBuffer, int slot) {
        long[] lightmap = resolveLightmap(commandBuffer, slot);
        long view = lightmap != null ? lightmap[0] : textures.whiteImageView();
        long sampler = lightmap != null ? lightmap[1] : textures.whiteSampler();
        if (view != lightmapImage[slot] || sampler != lightmapSampler[slot]) {
            descriptors.writeLightmap(slot, view, sampler);
            lightmapImage[slot] = view;
            lightmapSampler[slot] = sampler;
        }
    }

    /**
     * Points descriptor set 1 at the game's lightmap and binds it.
     */
    void bindLightmap(VkCommandBuffer commandBuffer, int slot) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, descriptors.pipelineLayout(), 1,
                    stack.longs(descriptors.lightmapSet(slot)), null);
        }
    }

    /** Called by the backend when the game reports which texture its lightmap lives in. */
    void setLightmapTextureId(int texture) {
        setLightmapTexture(texture);
    }

    /** Told by the backend each frame which texture the game's lightmap lives in. */
    void setLightmapTexture(int texture) {
        this.lightmapTexture = texture;
    }

    /** The image view and sampler behind the lightmap, or {@code null} when it is not resolvable yet. */
    long[] resolveLightmap(VkCommandBuffer commandBuffer, int slot) {
        if (lightmapTexture == 0) {
            return null;
        }
        return textures.resolveForSharedSet(lightmapTexture, commandBuffer, slot);
    }

    /** Wired by the backend once the terrain layer exists. */
    void setTerrain(VulkanTerrainLayer terrain) {
        this.terrain = terrain;
    }

    /**
     * Resolves the terrain layer's atlas for this frame, and hands the layer its descriptor set.
     *
     * <p>A layer arrives as one of the frame's own operations ({@code FrameDraws.TerrainLayer}), so its geometry is
     * replayed in order - but it samples the block atlas through its own pipeline rather than through the draw state,
     * so that texture is not in any operation's state and has to be named here. Before the instance opens, for the same
     * reason every other first-use texture is: an upload is a copy plus a layout transition, and no render pass allows
     * those inside itself.</p>
     */
    void prepareTerrainTexture(VkCommandBuffer commandBuffer, int slot) {
        if (terrain == null) {
            return;
        }
        int atlas = VulkanTerrainLayer.atlasTexture();
        if (atlas == 0) {
            return;
        }
        resolve(atlas, commandBuffer, slot);
        terrain.setDescriptorSet(descriptorSetOf(atlas));
    }

    void prepareFrame(int slot) {
        if (terrain != null) {
            terrain.prepareFrame(slot);
        }
        if (programs != null) {
            programs.prepareFrame(slot);
        }
    }

    private static VulkanBuffer createStaticQuadIndexBuffer(VkDevice device, VulkanContext context) {
        VulkanBuffer buf = VulkanBuffer.createDynamic(device, context,
                org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT,
                (long) STATIC_QUAD_INDEX_COUNT * Integer.BYTES);
        java.nio.IntBuffer ibo = org.lwjgl.system.MemoryUtil.memIntBuffer(
                buf.mappedAddress(), STATIC_QUAD_INDEX_COUNT);
        for (int q = 0; q < STATIC_QUAD_CAPACITY; q++) {
            int base = q * 4;
            ibo.put(base);
            ibo.put(base + 1);
            ibo.put(base + 2);
            ibo.put(base);
            ibo.put(base + 2);
            ibo.put(base + 3);
        }
        return buf;
    }

    static boolean isStaticQuad(PrimitiveShape shape, int vertexCount) {
        return shape.glMode() == 7 && (vertexCount / 4) <= STATIC_QUAD_CAPACITY;
    }

    @Override
    public void close() {
        if (staticQuadIndexBuffer != null) {
            staticQuadIndexBuffer.close();
        }
        for (int slot = 0; slot < VulkanSwapchain.FRAMES_IN_FLIGHT; slot++) {
            if (vertexBuffers[slot] != null) {
                vertexBuffers[slot].close();
            }
            if (indexBuffers[slot] != null) {
                indexBuffers[slot].close();
            }
            // The draw data buffer was never closed. It is host-visible and it grows, so a renderer reload leaked
            // whatever it had grown to - half a megabyte once a world has been rendered for a while.
            if (drawDataBuffers[slot] != null) {
                drawDataBuffers[slot].close();
            }
        }
        for (VulkanPipeline pipeline : pipelines.values()) {
            pipeline.close();
        }
        pipelines.clear();
        vertex.close();
        fragment.close();
    }
}
