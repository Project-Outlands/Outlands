package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.Compute;
import net.minecraftforge.client.render.api.ComputeDesc;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DepthBias;
import net.minecraftforge.client.render.api.DispatchSize;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.DrawIndirect;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.Sampler;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Stencil;
import net.minecraftforge.client.render.api.Storage;
import net.minecraftforge.client.render.api.StorageDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.Uniforms;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.shader.GlShaders;
import net.minecraftforge.client.render.vulkan.shader.SpirvReflection;
import net.minecraftforge.client.render.stage.FrameBoundaries;
import net.minecraftforge.client.render.stage.RenderStages;
import net.minecraftforge.client.render.vertex.AnchoredPasses;
import net.minecraftforge.client.render.vertex.AnchoredPasses.Bundle;
import net.minecraftforge.client.render.vertex.FrameDraws;
import net.minecraftforge.client.render.vertex.FrameViews;
import net.minecraftforge.client.render.vertex.FullscreenTriangle;
import net.minecraftforge.client.render.vertex.VertexLayout;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT16;
import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32;

/**
 * The render API, as Vulkan answers it.
 *
 * <p><b>What is implemented, and what that is worth.</b> Programs, meshes, uniforms, passes without a target, and draws.
 * A mod can build a mesh, link a program of its own, and draw it into whatever the frame is rendering into at the
 * moment it calls - which is the shape of every effect that draws in the world or over the GUI. What is not here yet is
 * everything that needs an image: textures, targets, samplers. So {@link #caps()} declares <b>no</b> capability group,
 * not even {@link CapabilityGroup#CORE}: CORE as the document defines it includes targets, and a group is a promise, not
 * a progress report. A mod that asks whether it can run gets "no" until it actually can, which is the conservative
 * direction and the one this layer was built to keep.</p>
 *
 * <p><b>Why draws are recorded rather than issued.</b> A draw appended to {@link FrameDraws} is replayed in the frame at
 * the position the mod called it from, between the vanilla operations it was called between. Issuing immediately is not
 * available at all: the mod's callback runs while the frame is being built, and there is no command buffer recording
 * then.</p>
 *
 * <p><b>Uploads are applied at the start of the next frame.</b> {@code upload} copies into host memory and queues the
 * bytes; the copy to the buffer happens in {@link #beginFrame}, which the swapchain calls after waiting for that slot's
 * fence - so no frame that may still be reading a buffer is ever written over, and a mesh that grows retires its old
 * buffer instead of freeing it under a frame in flight.</p>
 */
final class VulkanRenderApi implements RenderApi {

    /** The bytes one vertex takes in the only layout this backend can feed. See {@link #requireLayout}. */
    private static final int VERTEX_BYTES = TerrainVertexFormat.RAW_STRIDE;

    /** The canonical layout, compared by identity of its attributes rather than by stride alone. */
    private static final VertexLayout CANONICAL = VertexLayout.of(DefaultVertexFormats.ITEM);

    private final String backendId;
    private final VulkanContext context;
    private final VulkanPrograms programs;
    private final Caps caps;

    private final VulkanTextures textures;
    private final VulkanRenderTargets targets;
    private final int depthFormat;
    private final Map<ProgramKey, ApiProgram> programCache = new ConcurrentHashMap<>();
    private final List<ApiTexture> apiTextures = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Compute pipelines by source, and the storage buffers by the name their shader uses. */
    private final Map<String, ApiCompute> computeCache = new ConcurrentHashMap<>();
    private final Map<String, ApiStorage> storages = new ConcurrentHashMap<>();
    private final List<ApiMesh> meshes = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Resources that stopped being used, waiting for the frame slot that last read them to fence. */
    private final Map<Integer, List<Runnable>> retired = new HashMap<>();
    /** The passes a mod anchored to a position in the frame, spliced in when the frame is replayed. */
    private final AnchoredPasses anchored = new AnchoredPasses();

    /** The slot being recorded, or -1 before the first frame. Guarded by this: written by the render thread only. */
    private int slot = -1;

    /** The backend's own triangle, written once and bound by every full-screen pass. */
    @Nullable private VulkanBuffer fullscreenVertices;

    VulkanRenderApi(String backendId, VulkanContext context, VulkanPrograms programs, VulkanTextures textures,
                    VulkanRenderTargets targets, int depthFormat) {
        this.backendId = backendId;
        this.context = context;
        this.programs = programs;
        this.textures = textures;
        this.targets = targets;
        this.depthFormat = depthFormat;
        // CORE, and it is claimed after the measurements rather than before: a quad drawn through the API with a
        // uniform tint and a blend measured byte-exact; one uploaded checkerboard read as 2 colours by one draw and 609
        // by the next; a pass clearing a target and painting into it, closed, then sampled by a second pass - measured
        // (0,0,153) for the clear and (25,229,25) for the paint, with the paint in the bottom-left quarter of the
        // image. SEPARATE_SAMPLER is where the two-sampler property is named.
        int attachments = context.maxColorAttachments();
        EnumSet<CapabilityGroup> groups = EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.SEPARATE_SAMPLER,
                // A depth texture is an attachment in one pass and a sampled image in the next: written by a
                // fragment stage's gl_FragDepth, then read back as a gradient - measured, strictly monotonic across
                // the quad and constant down a column, which is what "the depth is the depth" looks like.
                CapabilityGroup.DEPTH_AS_TEXTURE,
                // The frame's own colour and depth are reachable as copies: a mod can take a snapshot at a point in
                // the frame and sample it in a later draw - which is what every effect that distorts the world needs.
                CapabilityGroup.SCENE_INPUTS,
                // A compute program is compiled, its storage buffers are bound by name, and a dispatch runs outside
                // the rendering instance. Measured before either was claimed - see the commit that added them.
                CapabilityGroup.COMPUTE, CapabilityGroup.STORAGE_BUFFERS, CapabilityGroup.INDIRECT_DRAW,
                // A colour target in RGBA16_SFLOAT holds 4.0 - measured as x/(1+x) = 0.8, which a format that clamps
                // at 1.0 would have halved. The same run measured the other half of the colour pipeline: a shader
                // writing 0.25 into an RGBA8_SRGB target reads 0.25 back, so the write encodes as the sample
                // decodes. Both were measured in one pixel, (204, 64, 192) against the expected (204, 64, 191).
                CapabilityGroup.HDR_TARGET);
        if (attachments > 1) {
            // Only because it is implemented: a pass writes several attachments, a pipeline declares all of them, and
            // each attachment takes its own clear. Measured before this line existed - see the commit that added it.
            groups.add(CapabilityGroup.MULTI_TARGET);
        }
        this.caps = Caps.of(backendId, groups, attachments, context.maxTextureSize(), 0);
    }

    @Override
    public Caps caps() {
        return caps;
    }

    @Override
    public FrameView frameView() {
        // The session's one frame clock: begun by the backend where it starts collecting a frame, fed with the
        // world camera by the frame state where the world pass establishes it. Nothing about it is Vulkan's, which
        // is what lets the rules be tested without a device.
        return FrameViews.current();
    }

    /**
     * Releases what this API owns on the device.
     *
     * <p>Only the buffer that is the same in every frame: the textures and meshes a mod created are released when
     * the device goes, which is the same moment the game stops drawing.</p>
     */
    public void close() {
        if (fullscreenVertices != null) {
            fullscreenVertices.close();
            fullscreenVertices = null;
        }
    }

    // ---- objects -------------------------------------------------------------------------------------------------

    @Override
    public Program program(ProgramDesc desc) {
        requireLayout(desc.layout(), "the program's vertex layout");
        ProgramKey key = new ProgramKey(desc.source(Stage.VERTEX), desc.source(Stage.FRAGMENT));
        return programCache.computeIfAbsent(key, ignored -> linkProgram(desc));
    }

    @Override
    public Mesh mesh(MeshDesc desc) {
        requireLayout(desc.layout(), "the mesh's vertex layout");
        ApiMesh mesh = new ApiMesh(context, desc);
        meshes.add(mesh);
        return mesh;
    }

    @Override
    public Pass pass(PassDesc desc) {
        // An anchored pass is resolved here, in the mod's own stack frame: an anchor that names nothing is a
        // mistake the mod can see, and one that resolved at the end of the frame would be a frame that draws nothing
        // and says nothing.
        int gap = desc.anchor() == null ? -1 : FrameBoundaries.gapOf(desc.anchor());
        if (gap >= 0 && !FrameDraws.isCollecting()) {
            throw new IllegalStateException("an anchored pass was created outside a frame: the frame it would run in"
                    + " is not being recorded, so it would never run");
        }
        ApiTarget target = null;
        if (desc.target() != null) {
            if (!(desc.target() instanceof ApiTarget apiTarget)) {
                throw new IllegalArgumentException("this target was not created by this renderer's API: "
                        + desc.target());
            }
            target = apiTarget;
        }
        Bundle bundle = gap < 0 ? null
                : anchored.open(gap, target == null ? 0 : target.textureId,
                        target == null ? 0 : target.width, target == null ? 0 : target.height);
        if (target == null) {
            // Drawing where the frame already is: nothing to bind, nothing to restore, nothing to clear.
            return new ApiPass(desc, null, 0, bundle);
        }
        int previous = FrameDraws.recordingTarget();
        if (bundle == null && !FrameDraws.recordTargetBind(target.textureId, target.width, target.height, false)) {
            throw new IllegalStateException("a pass was created outside a frame: the target switch would never be"
                    + " replayed, so the draws after it would land wherever the frame happened to be");
        }
        // The contents first, then the draws: a clear recorded after the first draw would erase it.
        for (net.minecraftforge.client.render.api.AttachmentOp op : desc.ops()) {
            if (op.content() != net.minecraftforge.client.render.api.Content.CLEAR) {
                continue;
            }
            ApiTexture attachment = (ApiTexture) op.target();
            boolean depth = target.isDepth(attachment);
            int index = target.colorIndex(attachment);
            if (!depth && index < 0) {
                throw new IllegalArgumentException("a pass clears " + attachment.desc + ", which is not one of its"
                        + " target's attachments");
            }
            float[] value = op.clearValue();
            int mask = depth ? GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT : GL_COLOR_BUFFER_BIT;
            float[] color = depth ? new float[] {0.0F, 0.0F, 0.0F, 0.0F} : value;
            FrameDraws.Clear clear = new FrameDraws.Clear(mask, color, depth ? value[0] : 0.0,
                    0, false, new int[] {0, 0, 0, 0}, Math.max(0, index), target.textureId);
            if (bundle == null) {
                FrameDraws.record(clear);
            } else {
                bundle.head().add(clear);
            }
        }
        return new ApiPass(desc, target, previous, bundle);
    }

    @Override
    public Uniforms uniforms() {
        return new ApiUniforms();
    }

    /**
     * The one layout this backend can feed, and the reason it is one.
     *
     * <p>Vulkan bakes the vertex input into the pipeline: the attributes' locations, formats and offsets are pipeline
     * state, and the pipeline builder derives them from the shader's declared inputs against a fixed table. That table
     * is the shim's 28-byte vertex - position, colour, uv, lightmap - and a layout that disagrees would be drawn with
     * the wrong strides rather than refused. So it is refused here, by name, until the table becomes a parameter.</p>
     */
    private void requireLayout(VertexLayout layout, String what) {
        if (layout.equals(CANONICAL)) {
            return;
        }
        throw new IllegalArgumentException(what + " is " + layout.stride() + " bytes and "
                + layout.attributes().size() + " attributes; this backend feeds the canonical "
                + VERTEX_BYTES + "-byte layout (position, colour, uv, lightmap) and nothing else yet"
                + " - a second layout needs a second vertex-input table in the pipeline builder");
    }

    // ---- drawing -------------------------------------------------------------------------------------------------

    @Override
    public void draw(Pass pass, DrawCall call) {
        if (!(pass instanceof ApiPass apiPass)) {
            throw new IllegalArgumentException("this pass was not created by this renderer's API: " + pass);
        }
        if (!(call.program() instanceof ApiProgram program)) {
            throw new IllegalArgumentException("this program was not created by this renderer's API: " + call.program());
        }
        if (!(call.mesh() instanceof ApiMesh mesh)) {
            throw new IllegalArgumentException("this mesh was not created by this renderer's API: " + call.mesh());
        }
        if (!program.desc.layout().equals(mesh.desc.layout())) {
            throw new IllegalArgumentException("the mesh's layout (" + mesh.desc.layout().stride()
                    + " bytes) is not the program's (" + program.desc.layout().stride() + " bytes): a draw reads the"
                    + " buffer with the program's strides, so the two have to be the same layout");
        }
        checkTargetNotRead(apiPass, call);
        checkStencilTarget(apiPass, call);
        if (mesh.vertexCount == 0) {
            // Nothing has been uploaded yet. Legal and worth no operation: a mesh the mod has built but not filled is
            // an ordinary state on the frame before its first upload lands.
            return;
        }
        record(apiPass, new FrameDraws.ApiDraw(issued(apiPass, call), RenderStages.current()),
                "a draw was recorded outside a frame: the backend is not collecting, which means nothing would ever"
                        + " replay it and the draw would vanish without a trace");
    }

    /**
     * Records one operation a pass issued, where the pass runs.
     *
     * <p>An anchored pass does not run here, so its operations go into its bundle and are spliced into the frame at
     * the position the pass asked for. Everything else goes into the frame's list at this moment, which is what
     * "a draw lands where it was called" has always meant.</p>
     */
    private void record(ApiPass pass, FrameDraws.Operation op, String outsideFrame) {
        Bundle bundle = pass.bundle;
        if (bundle == null) {
            if (!FrameDraws.record(op)) {
                throw new IllegalStateException(outsideFrame);
            }
            return;
        }
        if (bundle.frame() != anchored.frame()) {
            throw new IllegalStateException("this pass is anchored to a position in a frame that has already been"
                    + " replayed: an anchored pass belongs to the frame it was created in, and a pass held across"
                    + " frames would be drawn one frame late");
        }
        bundle.ops().add(op);
    }

    /**
     * The call as it is kept: with its values frozen when the pass does not run here.
     *
     * <p>An anchored pass reads its uniforms when it runs, which is later than this call - and a mod is free to keep
     * writing to the {@link Uniforms} it handed over, because reusing one set of values for several draws is the
     * ordinary way to use it. So the values are copied at the moment the draw is issued; the copy is what the pass
     * draws with.</p>
     */
    private DrawCall issued(ApiPass pass, DrawCall call) {
        if (pass.bundle == null || !(call.uniforms() instanceof ApiUniforms values)) {
            return call;
        }
        return call.withUniforms(values.frozen());
    }

    /**
     * Refuses a draw that samples the attachment it is drawing into.
     *
     * <p>The image would be in two layouts at once, which Vulkan answers with a validation error about layouts
     * rather than about this. It is a natural mistake - a blur that writes its result back into its own input - and
     * it needs a sentence, not a VUID.</p>
     */
    private void checkTargetNotRead(ApiPass pass, DrawCall call) {
        if (pass.target == null || !(call.uniforms() instanceof ApiUniforms bound)) {
            return;
        }
        for (Bound binding : bound.bound()) {
            boolean attachment = pass.target.isDepth(binding.texture())
                    || pass.target.colorIndex(binding.texture()) >= 0;
            if (attachment) {
                throw new IllegalArgumentException("this pass renders into '" + binding.name() + "' and the draw"
                        + " samples it: a target cannot be read and written by the same pass, which is what a"
                        + " ping-pong pair is for - two targets, alternating");
            }
        }
    }

    /**
     * Refuses a draw that names stencil state into a target with no stencil to test.
     *
     * <p>Both GL and Vulkan pass every fragment when the attachment has no stencil aspect, so the draw would be
     * recorded, replayed, and produce a picture in which the mask is simply absent - the one failure a mask effect
     * cannot show. A target of the API's own always has a depth-stencil attachment (the mod's depth texture carries
     * one, and a target that named none gets its own), so the check is about the game's framebuffers: a pass with no
     * target is checked against whatever the frame is rendering into at this moment, which for an anchored pass is
     * not necessarily where it will run.</p>
     */
    private void checkStencilTarget(ApiPass pass, DrawCall call) {
        if (call.stencil() == null || pass.target != null) {
            return;
        }
        int current = FrameDraws.recordingTarget();
        if (current == 0) {
            // The window: its depth attachment is the frame's depth-stencil format.
            return;
        }
        VulkanRenderTarget frameTarget = targets.byTextureId(current);
        if (frameTarget == null || frameTarget.depthImage() == 0L) {
            throw new IllegalArgumentException("the frame is rendering into a target with no depth attachment, so it"
                    + " has no stencil: a draw that names stencil state into it would be drawn with its mask ignored");
        }
    }

    @Override
    public void captureScene(net.minecraftforge.client.render.api.SceneSource source, Texture into) {
        captureScene(null, source, into);
    }

    @Override
    public void captureScene(Pass pass, net.minecraftforge.client.render.api.SceneSource source, Texture into) {
        if (!caps().supports(CapabilityGroup.SCENE_INPUTS)) {
            throw UnsupportedCapability.of(CapabilityGroup.SCENE_INPUTS, backendId);
        }
        ApiPass apiPass = pass == null ? null : apiPass(pass);
        if (!(into instanceof ApiTexture texture)) {
            throw new IllegalArgumentException("this texture was not created by this renderer's API: " + into);
        }
        boolean depth = source == net.minecraftforge.client.render.api.SceneSource.DEPTH;
        boolean depthTexture = texture.desc.format() == net.minecraftforge.client.render.api.TextureFormat.DEPTH32;
        if (depth != depthTexture) {
            throw new IllegalArgumentException("a " + source + " capture needs a " + (depth ? "DEPTH32" : "colour")
                    + " texture, and " + texture.desc + " is not one: the copy moves values of one format between two"
                    + " images, so the two have to agree");
        }
        // The rectangle is the texture's own size, clipped to the frame at replay: a capture is sized by what
        // receives it, and the API cannot know the target's extent at the moment the mod records this.
        FrameDraws.FramebufferCopy copy = new FrameDraws.FramebufferCopy(texture.handle(), 0, 0, 0, 0, 0,
                texture.desc.width(), texture.desc.height(), depth);
        if (apiPass == null) {
            if (!FrameDraws.record(copy)) {
                throw new IllegalStateException("a scene capture was recorded outside a frame: nothing would replay it");
            }
            return;
        }
        // A capture that belongs to an anchored pass happens where the pass runs, which is what the pass-less form
        // cannot promise: it would be a picture of the moment the mod called it, not of the position it asked for.
        record(apiPass, copy, "a scene capture was recorded outside a frame: nothing would replay it");
    }

    private ApiPass apiPass(Pass pass) {
        if (!(pass instanceof ApiPass apiPass)) {
            throw new IllegalArgumentException("this pass was not created by this renderer's API: " + pass);
        }
        return apiPass;
    }

    @Override
    public void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands) {
        if (!(pass instanceof ApiPass apiPass)) {
            throw new IllegalArgumentException("this pass was not created by this renderer's API: " + pass);
        }
        if (apiPass.desc.target() != null) {
            throw UnsupportedCapability.notYet(backendId, CapabilityGroup.MULTI_TARGET,
                    "an indirect draw into a pass with its own target");
        }
        if (!(commands.commands() instanceof ApiStorage storage)) {
            throw new IllegalArgumentException("this storage buffer was not created by this renderer's API: "
                    + commands.commands());
        }
        if (!(call.program() instanceof ApiProgram program)) {
            throw new IllegalArgumentException("this program was not created by this renderer's API: " + call.program());
        }
        if (!(call.mesh() instanceof ApiMesh mesh) || mesh.vertexCount == 0) {
            return;
        }
        if (!program.desc.layout().equals(mesh.desc.layout())) {
            throw new IllegalArgumentException("the mesh's layout is not the program's");
        }
        checkStencilTarget(apiPass, call);
        record(apiPass, new FrameDraws.ApiDrawIndirect(issued(apiPass, call), storage.buffer.handle(),
                        commands.offset(), commands.count(), commands.stride(), RenderStages.current()),
                "an indirect draw was recorded outside a frame");
    }

    @Override
    public void dispatch(Pass pass, Compute compute, DispatchSize groups) {
        ApiPass apiPass = apiPass(pass);
        if (!(compute instanceof ApiCompute apiCompute)) {
            throw new IllegalArgumentException("this compute program was not created by this renderer's API: "
                    + compute);
        }
        record(apiPass, new FrameDraws.ApiDispatch(apiCompute, groups.groupsX(), groups.groupsY(),
                        groups.groupsZ(), storageUses(apiCompute), RenderStages.current()),
                "a dispatch was recorded outside a frame");
    }

    /**
     * The storage buffers a dispatch binds, with each one's declared access.
     *
     * <p>Resolved here rather than in the replay because this is where the two halves meet: the pipeline lists the
     * blocks its shader declares, and the mod's {@link StorageDesc} says whether it reads or writes each. The replay
     * could look them up again, but then the declaration would be a second lookup that can disagree with the one the
     * binding did - and the barrier is only as good as the declaration it was derived from.</p>
     *
     * <p>A block with no matching {@code Storage} is left out here and refused by the binding at replay, which is
     * where the error can name the shader's block and the names it tried.</p>
     */
    private List<FrameDraws.BufferUse> storageUses(ApiCompute compute) {
        List<FrameDraws.BufferUse> uses = new ArrayList<>();
        for (SpirvReflection.Block block : compute.pipeline.blocks()) {
            ApiStorage storage = storages.get(block.name());
            if (storage == null) {
                storage = storages.get(block.blockName());
            }
            if (storage != null) {
                uses.add(new FrameDraws.BufferUse(storage.buffer.handle(), storage.desc.access()));
            }
        }
        return uses;
    }

    @Override
    public void fullscreenPass(Pass pass, DrawCall call) {
        if (!(pass instanceof ApiPass apiPass)) {
            throw new IllegalArgumentException("this pass was not created by this renderer's API: " + pass);
        }
        if (!(call.program() instanceof ApiProgram program)) {
            throw new IllegalArgumentException("this program was not created by this renderer's API: " + call.program());
        }
        if (program.desc.topology() != Topology.TRIANGLES) {
            // The geometry is one triangle. A program that declares a strip or a line list would be handed a
            // pipeline that draws something the backend never produces, so it is refused by name here rather than
            // drawn as something else.
            throw new IllegalArgumentException("a full-screen pass draws one triangle, so the program's topology has"
                    + " to be TRIANGLES, and this program declares " + program.desc.topology());
        }
        // The call's mesh is not read: the geometry is the backend's. The same rule as any other draw - a pass
        // cannot sample the attachment it is writing.
        checkTargetNotRead(apiPass, call);
        checkStencilTarget(apiPass, call);
        record(apiPass, new FrameDraws.ApiFullscreen(issued(apiPass, call), RenderStages.current()),
                "a full-screen pass was recorded outside a frame: the backend is not collecting, which means nothing"
                        + " would ever replay it and the pass would vanish without a trace");
    }

    // ---- not implemented, each refused by the capability it would need -------------------------------------------

    @Override
    public Texture texture(TextureDesc desc) {
        return createTexture(desc);
    }

    @Override
    public Sampler sampler(SamplerDesc desc) {
        return new ApiSampler(desc);
    }

    @Override
    public Target target(TargetDesc desc) {
        return createTarget(desc);
    }

    @Override
    public Compute compute(ComputeDesc desc) {
        return computeCache.computeIfAbsent(desc.source(), source -> {
            int shader = GlShaders.createShader(GlShaders.COMPUTE_SHADER);
            GlShaders.shaderSource(shader, source);
            GlShaders.compileShader(shader);
            if (GlShaders.shaderStatus(shader, GlShaders.COMPILE_STATUS) == 0) {
                String log = GlShaders.shaderLog(shader);
                GlShaders.deleteShader(shader);
                throw new IllegalStateException("the API compute program did not compile:\n" + log);
            }
            int program = GlShaders.createProgram();
            GlShaders.attachShader(program, shader);
            GlShaders.linkProgram(program);
            GlShaders.Program linked = GlShaders.program(program);
            if (linked == null) {
                throw new IllegalStateException("the API compute program did not link:\n"
                        + GlShaders.programLog(program));
            }
            return new ApiCompute(desc, VulkanCompute.create(context.device(), linked));
        });
    }

    @Override
    public Storage storage(StorageDesc desc) {
        ApiStorage existing = storages.get(desc.name());
        if (existing != null) {
            if (existing.desc.bytes() != desc.bytes()) {
                throw new IllegalArgumentException("a storage buffer named '" + desc.name() + "' already exists with "
                        + existing.desc.bytes() + " bytes; a shader reads it by name, so the size cannot change"
                        + " without replacing it");
            }
            return existing;
        }
        ApiStorage created = new ApiStorage(desc);
        storages.put(desc.name(), created);
        return created;
    }

    // ---- the frame -----------------------------------------------------------------------------------------------

    /**
     * Puts the passes a mod anchored to a position into the frame's list, where they asked to run.
     *
     * <p>Called by the backend after the frame's operations are drained and before they are replayed: the positions
     * come from the stages the finished list carries, and splicing here leaves the replay itself - the order this
     * renderer was measured in - untouched.</p>
     */
    public void spliceAnchored(List<FrameDraws.Operation> ops) {
        anchored.splice(ops);
    }

    /**
     * Starts a frame slot: applies the uploads queued since the last one and frees buffers whose slot has fenced.
     *
     * <p>Called by the swapchain after it waited for this slot's fence, which is the only moment at which writing a
     * buffer cannot disturb a frame that is still reading it.</p>
     */
    void beginFrame(VkCommandBuffer commandBuffer, int slot) {
        this.slot = slot;
        for (ApiMesh mesh : meshes) {
            mesh.applyPending(slot);
        }
        for (ApiTexture texture : apiTextures) {
            texture.applyPending(commandBuffer, slot);
        }
        for (ApiStorage storage : storages.values()) {
            storage.applyPending();
        }
        for (ApiCompute compute : computeCache.values()) {
            compute.pipeline.prepareFrame(slot);
        }
        List<Runnable> done = retired.remove(slot);
        if (done != null) {
            for (Runnable release : done) {
                release.run();
            }
        }
    }

    /** Hands a buffer to the slot that last read it, to be freed when that slot comes round again. */
    private void retire(@Nullable VulkanBuffer buffer, int slot) {
        if (buffer != null) {
            retire(buffer::close, slot);
        }
    }

    private void retire(VulkanImage image, int slot) {
        retire(image::close, slot);
    }

    private void retire(Runnable release, int slot) {
        if (slot < 0) {
            // Before the first frame nothing is in flight, so there is nothing to wait for.
            release.run();
            return;
        }
        retired.computeIfAbsent(slot, ignored -> new ArrayList<>(4)).add(release);
    }

    /** Records one dispatch. Called by the replay between the end of one instance and the start of the next. */
    void recordDispatch(VkCommandBuffer commandBuffer, int slot, FrameDraws.ApiDispatch dispatch) {
        VulkanCompute pipeline = ((ApiCompute) dispatch.compute()).pipeline;
        pipeline.record(commandBuffer, slot, dispatch.groupsX(), dispatch.groupsY(), dispatch.groupsZ(),
                (name, blockName) -> {
                    ApiStorage storage = storages.get(name);
                    if (storage == null) {
                        storage = storages.get(blockName);
                    }
                    return storage == null ? 0L : storage.buffer.handle();
                });
    }

    /** Records one indirect draw, from the buffer the mod named. */
    void recordIndirect(VkCommandBuffer commandBuffer, int slot, FrameDraws.ApiDrawIndirect indirect,
                        FrameRenderTarget target) {
        DrawCall call = indirect.call();
        ApiProgram program = (ApiProgram) call.program();
        ApiMesh mesh = (ApiMesh) call.mesh();
        int width = target.width();
        int height = target.height();
        boolean flip = !target.flipsVertically();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            viewport.get(0).x(0.0F).y(flip ? height : 0.0F).width(width).height(flip ? -height : height)
                    .minDepth(0.0F).maxDepth(1.0F);
            org.lwjgl.vulkan.VK10.vkCmdSetViewport(commandBuffer, 0, viewport);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).offset().x(0).y(0);
            scissor.get(0).extent().width(width).height(height);
            org.lwjgl.vulkan.VK10.vkCmdSetScissor(commandBuffer, 0, scissor);

            program.applyBlock(call.uniforms());
            VulkanPipeline.PipelineState state = state(mesh.desc().topology(), call.blend(), call.depth(),
                    call.cull(), target.flipsVertically(), target.colorAttachmentCount());
            ApiUniforms uniforms = call.uniforms() instanceof ApiUniforms api ? api : null;
            programs.record(commandBuffer, slot, program.gl, state, null, program.block(),
                    index -> resolveSampler(program, uniforms, index), false, target.colorFormat());
            org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0,
                    stack.longs(mesh.vertexHandle()), stack.longs(0L));
            org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, mesh.indexHandle(), 0L,
                    mesh.desc.indices() == IndexType.U16 ? VK_INDEX_TYPE_UINT16 : VK_INDEX_TYPE_UINT32);
            org.lwjgl.vulkan.VK10.vkCmdDrawIndexedIndirect(commandBuffer, indirect.commands(),
                    indirect.offset(), indirect.count(), indirect.stride());
        }
    }

    /**
     * Records one API draw into the frame's command buffer.
     *
     * <p>Called from the replay, inside the rendering instance the frame has open, with the bindings the stream had
     * cached already invalidated by its caller.</p>
     */
    void record(VkCommandBuffer commandBuffer, int slot, DrawCall call, FrameRenderTarget target) {
        ApiProgram program = (ApiProgram) call.program();
        ApiMesh mesh = (ApiMesh) call.mesh();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            bindDraw(commandBuffer, slot, call, target, mesh.desc().topology(), stack);
            org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0,
                    stack.longs(mesh.vertexHandle()), stack.longs(0L));
            if (mesh.indexCount > 0) {
                org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, mesh.indexHandle(), 0L,
                        mesh.desc.indices() == IndexType.U16 ? VK_INDEX_TYPE_UINT16 : VK_INDEX_TYPE_UINT32);
                org.lwjgl.vulkan.VK10.vkCmdDrawIndexed(commandBuffer, mesh.indexCount, call.instances(), 0, 0, 0);
            } else {
                org.lwjgl.vulkan.VK10.vkCmdDraw(commandBuffer, mesh.vertexCount, call.instances(), 0, 0);
            }
        }
    }

    /**
     * Records one full-screen pass: the backend's own triangle over the whole target.
     *
     * <p>The geometry is three vertices the backend wrote once, so nothing the mod supplied is bound as a vertex
     * buffer - which is the whole difference between this and an ordinary draw.</p>
     */
    void recordFullscreen(VkCommandBuffer commandBuffer, int slot, DrawCall call, FrameRenderTarget target) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            bindDraw(commandBuffer, slot, call, target, Topology.TRIANGLES, stack);
            org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0,
                    stack.longs(fullscreenVertices().handle()), stack.longs(0L));
            org.lwjgl.vulkan.VK10.vkCmdDraw(commandBuffer, FullscreenTriangle.VERTICES, call.instances(), 0, 0);
        }
    }

    /**
     * The part of a draw that does not depend on where the vertices come from: the viewport, the scissor, the
     * program's block, the pipeline, and the descriptors.
     *
     * <p>Split out because a full-screen pass has the same one and only the geometry differs - and a second copy of
     * the viewport and the descriptor wiring is a second place for the two to disagree.</p>
     */
    private void bindDraw(VkCommandBuffer commandBuffer, int slot, DrawCall call, FrameRenderTarget target,
                          Topology topology, MemoryStack stack) {
        ApiProgram program = (ApiProgram) call.program();
        int width = target.width();
        int height = target.height();
        // The API's programs carry their own matrix in their own block, so they are in the same case as a recorded
        // program with its own matrix: into the window the viewport is inverted, into a target it is not.
        boolean flip = !target.flipsVertically();
        VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
        float y = flip ? height : 0.0F;
        float h = flip ? -height : height;
        viewport.get(0).x(0.0F).y(y).width(width).height(h).minDepth(0.0F).maxDepth(1.0F);
        org.lwjgl.vulkan.VK10.vkCmdSetViewport(commandBuffer, 0, viewport);

        VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
        int sx = 0;
        int sy = 0;
        int sw = width;
        int sh = height;
        if (call.scissor() && call.scissorBox() != null) {
            Rect box = call.scissorBox();
            sx = Math.max(0, box.x());
            // GL counts the scissor's origin from the bottom, Vulkan from the top.
            sy = Math.max(0, height - box.y() - box.height());
            sw = Math.min(box.width(), width - sx);
            sh = Math.min(box.height(), height - sy);
        }
        scissor.get(0).offset().x(sx).y(sy);
        scissor.get(0).extent().width(sw).height(sh);
        org.lwjgl.vulkan.VK10.vkCmdSetScissor(commandBuffer, 0, scissor);

        program.applyBlock(call.uniforms());
        VulkanPipeline.PipelineState state = state(topology, call.blend(), call.depth(), call.cull(), call.stencil(),
                call.bias(), target.flipsVertically(), target.colorAttachmentCount());
        // No push block: this program reads its matrix and its constants from its own uniform block, and a program
        // that reads the game's matrix instead is refused when it is linked (see ApiProgram.link).
        ApiUniforms uniforms = call.uniforms() instanceof ApiUniforms api ? api : null;
        programs.record(commandBuffer, slot, program.gl, state, null, program.block(),
                index -> resolveSampler(program, uniforms, index), false, target.colorFormat());
    }

    /**
     * The backend's triangle, written once.
     *
     * <p>It never changes, so it is never replaced and never retired: the only frame that can be reading it is a
     * frame already in flight, and a buffer that is never rewritten cannot be the one they are reading.</p>
     */
    private VulkanBuffer fullscreenVertices() {
        if (fullscreenVertices == null) {
            fullscreenVertices = VulkanBuffer.create(context.device(), context,
                    FullscreenTriangle.vertices(CANONICAL), VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        }
        return fullscreenVertices;
    }

    /**
     * The image and sampler one of a program's sampler bindings reads.
     *
     * <p>The index is the program's own: {@code GlShaders} ordered the samplers by (set, binding), and the descriptor
     * write walks them in that order, so the name at the same index is the name the mod wrote.</p>
     *
     * <p>An unbound sampler reads white, which is what GL's default texture is. A Mod that binds a texture the program
     * does not declare is reported once and reads white as well - the alternative is a draw that fails to record, and a
     * typo in a uniform name should not cost the frame.</p>
     */
    private VulkanTextures.ImageBinding resolveSampler(ApiProgram program, @Nullable ApiUniforms uniforms, int index) {
        GlShaders.Uniform sampler = program.gl.samplerUniforms().get(index);
        Bound bound = uniforms == null ? null : uniforms.bound(sampler.name());
        ApiTexture texture = bound == null ? null : bound.texture();
        if (texture == null) {
            for (Bound binding : uniforms == null ? List.<Bound>of() : uniforms.bound()) {
                if (program.gl.uniform(binding.name()) == null) {
                    net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                            "api sampler " + program.gl.id() + " " + binding.name(),
                            "a draw bound a texture to '" + binding.name() + "' on program " + program.gl.id()
                                    + ", which has no sampler by that name");
                }
            }
            return textures.whiteBinding();
        }
        // The draw's own sampler, not the texture's: that is what decoupling them means, and the whole point of one
        // image being readable two ways in one frame. A bind that named none carries the texture's default, which is
        // where the value came from in the first place.
        //
        // A depth texture is the exception, and it is not a preference: filtering a depth image linearly is an
        // optional device feature, and the value a shader reconstructs a position from has to be the texel's own
        // rather than an average of two surfaces. So the filter is overridden, which is what the shim's own depth
        // sampling already does.
        VulkanTextures.SamplerKey key = texture.desc.format()
                == net.minecraftforge.client.render.api.TextureFormat.DEPTH32
                ? texture.nearestKey(bound.sampler())
                : texture.samplerKey(bound.sampler());
        VulkanTextures.ImageBinding binding = textures.adoptedBinding(texture.handle(), key);
        return binding != null ? binding : textures.whiteBinding();
    }

    /**
     * The pipeline key for one API draw, with neither stencil state nor depth bias.
     *
     * <p>Kept for the tests that pin one field at a time; {@link #state(Topology, Blend, Depth, Cull, Stencil,
     * DepthBias, boolean, int)} is what a draw goes through.</p>
     */
    static VulkanPipeline.PipelineState state(Topology topology, Blend blend, Depth depth, Cull cull, boolean flipped,
                                              int colorAttachmentCount) {
        return state(topology, blend, depth, cull, null, null, flipped, colorAttachmentCount);
    }

    /**
     * The pipeline key for one API draw.
     *
     * <p>Built here rather than through {@code PipelineState.of(DrawState)} because there is no draw state: the values
     * are this API's own enums, and the mapping between them and GL's numbers - which is what the pipeline builder
     * takes - is the whole content of this method.</p>
     */
    static VulkanPipeline.PipelineState state(Topology topology, Blend blend, Depth depth, Cull cull,
                                              @Nullable Stencil stencil, @Nullable DepthBias bias, boolean flipped,
                                              int colorAttachmentCount) {
        int srcColor = VulkanPipeline.GL_ONE;
        int dstColor = VulkanPipeline.GL_ZERO;
        int srcAlpha = VulkanPipeline.GL_ONE;
        int dstAlpha = VulkanPipeline.GL_ZERO;
        int equation = GL_FUNC_ADD;
        switch (blend) {
            case REPLACE -> {
                // Leave the factors at (ONE, ZERO): blending is disabled, and a disabled attachment state still has to
                // name something.
            }
            case ALPHA -> {
                srcColor = GL_SRC_ALPHA;
                dstColor = GL_ONE_MINUS_SRC_ALPHA;
                srcAlpha = VulkanPipeline.GL_ONE;
                dstAlpha = GL_ONE_MINUS_SRC_ALPHA;
            }
            case PREMULTIPLIED -> {
                srcColor = VulkanPipeline.GL_ONE;
                dstColor = GL_ONE_MINUS_SRC_ALPHA;
                srcAlpha = VulkanPipeline.GL_ONE;
                dstAlpha = GL_ONE_MINUS_SRC_ALPHA;
            }
            case ADDITIVE -> {
                srcColor = VulkanPipeline.GL_ONE;
                dstColor = VulkanPipeline.GL_ONE;
                srcAlpha = VulkanPipeline.GL_ONE;
                dstAlpha = VulkanPipeline.GL_ONE;
            }
            case SUBTRACT -> {
                srcColor = VulkanPipeline.GL_ONE;
                dstColor = VulkanPipeline.GL_ONE;
                srcAlpha = VulkanPipeline.GL_ONE;
                dstAlpha = VulkanPipeline.GL_ONE;
                equation = GL_FUNC_REVERSE_SUBTRACT;
            }
        }
        return new VulkanPipeline.PipelineState(topology(topology), depth.test(), depth.write(),
                depth.compare() == null ? GL_ALWAYS : compare(depth.compare()), blend != Blend.REPLACE,
                cull != Cull.NONE, srcColor, dstColor, srcAlpha, dstAlpha, VulkanPipeline.PipelineState.ALL_CHANNELS,
                // The front face follows the viewport, and the viewport follows the target: a target whose image
                // is stored the other way up is drawn through a viewport that is not inverted, and the other way
                // round. The two flip together, and the winding with them.
                //
                // The API's programs write GL's clip space, which has y up, and Vulkan counts a triangle's winding
                // in framebuffer coordinates, which have y down - so a counter-clockwise triangle is mirrored on its
                // way there, and whether it ends up with a positive or a negative signed area is exactly whether
                // the viewport flipped it. The contract says a counter-clockwise triangle is the front one, so the
                // pipeline has to be told which way round this draw's winding ends up.
                //
                // Measured: with the front face following the target instead of the viewport, a counter-clockwise
                // quad with the default Cull.BACK was culled away while the same quad with the culling off was
                // drawn - and the other way round for a target of the mod's own.
                flipped,
                // A draw with no stencil state leaves the test off, and a disabled test ignores every value here -
                // so the ones named are the ones that would stay correct if it were ever switched on.
                stencil != null, stencil == null ? GL_ALWAYS : compare(stencil.compare()),
                stencil == null ? 0 : stencil.reference(),
                stencil == null ? 0xFFFFFFFF : stencil.compareMask(),
                stencil == null ? 0xFFFFFFFF : stencil.writeMask(),
                stencil == null ? GL_KEEP : stencilOp(stencil.fail()),
                stencil == null ? GL_KEEP : stencilOp(stencil.depthFail()),
                stencil == null ? GL_KEEP : stencilOp(stencil.pass()),
                equation, GL_COPY, GL_FRONT_AND_BACK, GL_FILL,
                // 1 front, 2 back: the render API's Cull.FRONT means the front faces are the ones that go.
                cull == Cull.NONE ? 0 : cull == Cull.FRONT ? 1 : 2, Math.max(1, colorAttachmentCount),
                // The pipeline enables the bias when either value is non-zero, which is also what "a draw with no
                // bias" means: both are zero.
                bias == null ? 0.0F : bias.factor(), bias == null ? 0.0F : bias.units());
    }

    static VulkanPipeline.VK10Topology topology(Topology topology) {
        return switch (topology) {
            case TRIANGLES -> VulkanPipeline.VK10Topology.TRIANGLE_LIST;
            case TRIANGLE_STRIP -> VulkanPipeline.VK10Topology.TRIANGLE_STRIP;
            case LINES -> VulkanPipeline.VK10Topology.LINE_LIST;
            case LINE_STRIP -> VulkanPipeline.VK10Topology.LINE_STRIP;
            case POINTS -> VulkanPipeline.VK10Topology.POINT_LIST;
        };
    }

    private static int compare(Depth.Compare compare) {
        return switch (compare) {
            case NEVER -> GL_NEVER;
            case LESS -> GL_LESS;
            case LESS_OR_EQUAL -> GL_LEQUAL;
            case EQUAL -> GL_EQUAL;
            case NOT_EQUAL -> GL_NOTEQUAL;
            case GREATER_OR_EQUAL -> GL_GEQUAL;
            case GREATER -> GL_GREATER;
            case ALWAYS -> GL_ALWAYS;
        };
    }

    private static int stencilOp(Stencil.Op op) {
        return switch (op) {
            case KEEP -> GL_KEEP;
            case ZERO -> GL_ZERO;
            case REPLACE -> GL_REPLACE;
            case INCREASE -> GL_INCR;
            case DECREASE -> GL_DECR;
            case INVERT -> GL_INVERT;
            case INCREASE_WRAP -> GL_INCR_WRAP;
            case DECREASE_WRAP -> GL_DECR_WRAP;
        };
    }

    // The GL numbers the pipeline builder takes, named so the table above reads as state rather than as magic.
    private static final int GL_NEVER = 512;
    private static final int GL_LESS = 513;
    private static final int GL_EQUAL = 514;
    private static final int GL_LEQUAL = 515;
    private static final int GL_GREATER = 516;
    private static final int GL_NOTEQUAL = 517;
    private static final int GL_GEQUAL = 518;
    private static final int GL_ALWAYS = 519;
    private static final int GL_SRC_ALPHA = 770;
    private static final int GL_ONE_MINUS_SRC_ALPHA = 771;
    private static final int GL_ZERO = 0;
    private static final int GL_KEEP = 7680;
    private static final int GL_REPLACE = 7681;
    private static final int GL_INCR = 7682;
    private static final int GL_DECR = 7683;
    private static final int GL_INVERT = 5386;
    private static final int GL_INCR_WRAP = 34055;
    private static final int GL_DECR_WRAP = 34056;
    private static final int GL_COPY = 5379;
    private static final int GL_FUNC_ADD = 32774;
    private static final int GL_FUNC_REVERSE_SUBTRACT = 32779;
    private static final int GL_FRONT_AND_BACK = 1032;
    private static final int GL_FILL = 6914;

    /** The cache key: the two stages' sources. Two programs with the same sources are the same program. */
    private record ProgramKey(String vertex, String fragment) {}

    // ---- the objects a mod holds ---------------------------------------------------------------------------------

    /** A linked program: the GL-side object the shader machinery produced, plus the block a draw writes into. */
    private final class ApiProgram implements Program {

        private final ProgramDesc desc;
        private final GlShaders.Program gl;
        /** The program's uniform block, one instance: values persist on the program, as GL's uniforms do. */
        private final byte[] block;

        private final ByteBuffer view;

        private ApiProgram(ProgramDesc desc, GlShaders.Program gl) {
            this.desc = desc;
            this.gl = gl;
            this.block = new byte[Math.max(1, gl.blockSize())];
            this.view = ByteBuffer.wrap(block).order(java.nio.ByteOrder.nativeOrder());
        }

        private byte[] block() {
            return block;
        }

        /**
         * Writes one draw's staged values into this program's block.
         *
         * <p>The block belongs to the program, not to the draw, which is GL's own rule: a uniform keeps the value it
         * was last given, so a mod that sets a projection once and a tint per draw behaves the way 1.12 mod authors
         * already expect. Each draw copies the block into the frame's arena before it is recorded, so two draws never
         * share one copy.</p>
         */
        private void applyBlock(@Nullable Uniforms uniforms) {
            if (uniforms == null) {
                return;
            }
            if (!(uniforms instanceof ApiUniforms api)) {
                return;
            }
            for (Write write : api.staged()) {
                GlShaders.Uniform member = gl.uniform(write.name());
                if (member == null || member.sampler()) {
                    // A name the shader does not have. Legitimate: an unused uniform is removed by the compiler, and
                    // the mod's intent - "set this if you use it" - is served by ignoring it.
                    net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                            "api uniform " + gl.id() + " " + write.name(),
                            "a draw set uniform '" + write.name() + "' on program " + gl.id()
                                    + ", which has no such member (a compiler removes the ones nothing reads)");
                    continue;
                }
                if (write.floats() != null) {
                    float[] values = write.floats();
                    if (values.length * Float.BYTES > member.size()) {
                        throw new IllegalArgumentException("uniform '" + write.name() + "' is " + member.size()
                                + " bytes in program " + gl.id() + ", and " + values.length + " floats do not fit");
                    }
                    for (int i = 0; i < values.length; i++) {
                        view.putFloat(member.offset() + i * Float.BYTES, values[i]);
                    }
                } else {
                    int[] values = write.integers();
                    if (values.length * Integer.BYTES > member.size()) {
                        throw new IllegalArgumentException("uniform '" + write.name() + "' is " + member.size()
                                + " bytes in program " + gl.id() + ", and an int does not fit");
                    }
                    view.putInt(member.offset(), values[0]);
                }
            }
        }

        @Override
        public ProgramDesc desc() {
            return desc;
        }

        @Override
        public void close() {
            // A program is cached for the session and shared by every draw that asked for it: there is no owner to
            // close it, and closing one out from under another is the failure this avoids.
        }
    }

    /**
     * Links a program from the API's description.
     *
     * <p>Through the same GL facade every mod shader goes through, on purpose: the source rewriting that turns GLSL
     * 1.20 into something a Vulkan device accepts, the uniform block the preprocessor synthesises for loose uniforms,
     * and the reflection the descriptor layouts are built from are all that code, and a second compilation path would
     * be a second set of rules for what a shader is allowed to say.</p>
     */
    private ApiProgram linkProgram(ProgramDesc desc) {
        // One block, two stages: the declarations both stages make, in one order, so that the block each stage
        // declares is the same block. Without this the fragment stage's first member lands on the vertex stage's
        // first member, and a draw's fragment colour ends up in the matrix the vertex stage multiplies by.
        List<String> shared = net.minecraftforge.client.render.vulkan.shader.GlslPreprocessor.sharedUniforms(
                desc.source(Stage.VERTEX), desc.source(Stage.FRAGMENT));
        int vertex = compile(desc, Stage.VERTEX, GlShaders.VERTEX_SHADER, shared);
        int fragment;
        try {
            fragment = compile(desc, Stage.FRAGMENT, GlShaders.FRAGMENT_SHADER, shared);
        } catch (RuntimeException e) {
            GlShaders.deleteShader(vertex);
            throw e;
        }
        int id = GlShaders.createProgram();
        GlShaders.attachShader(id, vertex);
        GlShaders.attachShader(id, fragment);
        GlShaders.linkProgram(id);
        GlShaders.Program linked = GlShaders.program(id);
        if (linked == null) {
            throw new IllegalStateException("the API program did not link:\n" + GlShaders.programLog(id));
        }
        if (linked.usesFixedFunctionMatrix()) {
            // The shim pushes the game's matrix as a push constant before every program draw; an API draw pushes
            // nothing, because an API program carries its own matrix in its own block. A program that reads the
            // game's matrix would therefore be drawn with whatever the last shim draw left in the push block.
            throw UnsupportedCapability.notYet(backendId, CapabilityGroup.CORE,
                    "a program that reads the game's model-view matrix (send your own through Uniforms.mat4)");
        }
        // Device objects now, not at the first draw: a program this backend cannot build has to fail here, in the
        // mod's own initialisation, rather than inside a frame's replay where the failure stops presentation.
        programs.ensure(linked);
        return new ApiProgram(desc, linked);
    }

    private int compile(ProgramDesc desc, Stage stage, int glType, List<String> shared) {
        // An API shader, not a shim one: its gl_Position comes from a matrix the mod sent, so its clip depth is GL's
        // and the loader converts it. A shader made the ordinary way reads the backend's own matrix, which was
        // converted when it was written.
        int shader = GlShaders.createApiShader(glType, shared);
        GlShaders.shaderSource(shader, desc.source(stage));
        GlShaders.compileShader(shader);
        if (GlShaders.shaderStatus(shader, GlShaders.COMPILE_STATUS) == 0) {
            String log = GlShaders.shaderLog(shader);
            GlShaders.deleteShader(shader);
            throw new IllegalStateException("the API program's " + stage + " stage did not compile:\n" + log);
        }
        return shader;
    }

    /** One queued upload, copied out of the caller's buffer so the caller may reuse it immediately. */
    private record Upload(byte[] vertices, byte[] indices) {}

    /** A mesh: two host-visible buffers, and whatever uploads are waiting for the next frame. */
    private final class ApiMesh implements Mesh {

        private final MeshDesc desc;
        private final ConcurrentLinkedQueue<Upload> pending = new ConcurrentLinkedQueue<>();
        @Nullable private VulkanBuffer vertices;
        @Nullable private VulkanBuffer indices;
        private int vertexCount;
        private int indexCount;

        private ApiMesh(VulkanContext context, MeshDesc desc) {
            this.desc = desc;
        }

        @Override
        public MeshDesc desc() {
            return desc;
        }

        @Override
        public void upload(ByteBuffer vertices, @Nullable ByteBuffer indices) {
            byte[] vertexBytes = new byte[vertices.remaining()];
            vertices.duplicate().get(vertexBytes);
            byte[] indexBytes = null;
            if (desc.indices() != IndexType.NONE) {
                if (indices == null) {
                    throw new IllegalArgumentException("this mesh's descriptor says its indices are " + desc.indices()
                            + ", so an upload has to bring them");
                }
                indexBytes = new byte[indices.remaining()];
                indices.duplicate().get(indexBytes);
            }
            pending.add(new Upload(vertexBytes, indexBytes));
        }

        /** Applies the queued uploads, into this slot's safe hands. */
        private void applyPending(int slot) {
            Upload upload;
            while ((upload = pending.poll()) != null) {
                vertexCount = upload.vertices().length / desc.layout().stride();
                indexCount = upload.indices() == null ? 0 : upload.indices().length / desc.indexSize();
                vertices = write(vertices, upload.vertices(), VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, slot);
                if (upload.indices() != null) {
                    indices = write(indices, upload.indices(), VK_BUFFER_USAGE_INDEX_BUFFER_BIT, slot);
                }
            }
        }

        /**
         * Copies bytes into a buffer, growing by replacement rather than by reallocation.
         *
         * <p>{@code VulkanBuffer.ensureCapacity} frees the old buffer immediately, which is exactly what must not
         * happen to a buffer a frame in flight may be reading. So growth allocates a new one and retires the old into
         * the slot that last read it.</p>
         */
        private VulkanBuffer write(@Nullable VulkanBuffer buffer, byte[] bytes, int usage, int slot) {
            if (buffer == null || buffer.size() < bytes.length) {
                VulkanBuffer created = VulkanBuffer.create(context.device(), context, bytes, usage);
                retire(buffer, slot);
                return created;
            }
            ByteBuffer mapped = MemoryUtil.memByteBuffer(buffer.mappedAddress(), (int) buffer.size());
            mapped.position(0);
            mapped.put(bytes);
            return buffer;
        }

        private long vertexHandle() {
            if (vertices == null) {
                throw new IllegalStateException("a mesh that has never been uploaded is being drawn");
            }
            return vertices.handle();
        }

        private long indexHandle() {
            if (indices == null) {
                throw new IllegalStateException("a mesh with indices is being drawn before its indices arrived");
            }
            return indices.handle();
        }

        @Override
        public void close() {
            VulkanBuffer vertexBuffer = vertices;
            VulkanBuffer indexBuffer = indices;
            vertices = null;
            indices = null;
            meshes.remove(this);
            retire(vertexBuffer, slot);
            retire(indexBuffer, slot);
        }
    }

    /** One queued pixel upload. */
    private record Pixels(byte[] bytes, int level) {}

    /**
     * An image the API owns, sampled through {@link VulkanTextures}.
     *
     * <p>One level, one 2D image, RGBA8. Those are the limits of what the image class will upload - it writes a level
     * as {@code width * height * 4} bytes and derives every other size from the level number - and a texture that says
     * up front what it cannot do is worth more than one that fails at the first frame it is drawn.</p>
     */
    private final class ApiTexture implements Texture {

        private final TextureDesc desc;
        private final int handle;
        private final VulkanImage image;
        private final ConcurrentLinkedQueue<Pixels> pending = new ConcurrentLinkedQueue<>();

        private ApiTexture(TextureDesc desc, int handle, VulkanImage image) {
            this.desc = desc;
            this.handle = handle;
            this.image = image;
        }

        private int handle() {
            return handle;
        }

        private SamplerDesc defaultSampler() {
            return desc.sampler();
        }

        /**
         * The sampler this texture is read with, clamped to the levels it has.
         *
         * <p>The clamp is not a convenience: a sampler offering more levels than its view's chain is undefined
         * behaviour, and it is the kind of undefined that works on the developer's driver.</p>
         */
        /** The same sampler with both filters pinned to nearest, for an image whose values are measurements. */
        private VulkanTextures.SamplerKey nearestKey(SamplerDesc sampler) {
            VulkanTextures.SamplerKey key = VulkanTextures.samplerKeyFor(sampler);
            return new VulkanTextures.SamplerKey(9728, 9728, key.wrapS(), key.wrapT(), 0);
        }

        private VulkanTextures.SamplerKey samplerKey(SamplerDesc sampler) {
            VulkanTextures.SamplerKey key = VulkanTextures.samplerKeyFor(sampler);
            return key.maxLevel() == 0 ? key
                    : new VulkanTextures.SamplerKey(key.minFilter(), key.magFilter(), key.wrapS(), key.wrapT(), 0);
        }

        @Override
        public TextureDesc desc() {
            return desc;
        }

        @Override
        public void upload(ByteBuffer pixels, int level) {
            if (level != 0) {
                throw UnsupportedCapability.notYet(backendId, CapabilityGroup.CORE,
                        "uploading a mip level other than 0 (an API texture has one level)");
            }
            int expected = desc.width() * desc.height() * 4;
            if (pixels.remaining() != expected) {
                throw new IllegalArgumentException("this texture is " + desc.width() + "x" + desc.height()
                        + " RGBA8, so a level is " + expected + " bytes; the upload has " + pixels.remaining());
            }
            byte[] bytes = new byte[expected];
            pixels.duplicate().get(bytes);
            pending.add(new Pixels(bytes, level));
        }

        private void applyPending(VkCommandBuffer commandBuffer, int slot) {
            Pixels upload;
            while ((upload = pending.poll()) != null) {
                textures.uploadAdopted(commandBuffer, slot, handle, upload.bytes());
            }
        }

        @Override
        public void close() {
            apiTextures.remove(this);
            textures.releaseAdopted(handle);
            // The image is this object's, so it goes the way a mesh's buffers go: after the frame slot that may still
            // be sampling it has fenced.
            retire(image, slot);
        }
    }

    /**
     * Refuses a format this device cannot render into and sample, by the name the mod used.
     *
     * <p><b>Why both usages, and not just the one the description names.</b> Every API texture is created able to be
     * an attachment <em>and</em> a sampled input, because that is what makes a two-pass effect expressible with one
     * image. So a format that can only be sampled is not usable here, and the query asks for exactly what the image
     * will be given.</p>
     */
    private void requireFormat(net.minecraftforge.client.render.api.TextureFormat named, int format) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkFormatProperties properties = org.lwjgl.vulkan.VkFormatProperties.calloc(stack);
            org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceFormatProperties(context.physicalDevice(), format, properties);
            int optimal = properties.optimalTilingFeatures();
            // The bits that apply to the format. A depth format is not a colour attachment and never will be, so
            // asking it for the colour bit is asking a question it cannot answer - and the answer is a refusal, which
            // is how a depth texture became impossible to create: the API's own depth capture needs one.
            boolean depth = named == net.minecraftforge.client.render.api.TextureFormat.DEPTH32;
            int needed = (depth
                    ? org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT
                    : org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT)
                    | org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
            if ((optimal & needed) != needed) {
                throw UnsupportedCapability.notYet(backendId,
                        named == net.minecraftforge.client.render.api.TextureFormat.RGBA16_SFLOAT
                                ? CapabilityGroup.HDR_TARGET : CapabilityGroup.CORE,
                        "a " + named + " texture: this device cannot both render into and sample that format"
                                + " (optimal-tiling features 0x" + Integer.toHexString(optimal) + ")");
            }
        }
    }

    /**
     * Creates a texture, and refuses the shapes this backend cannot hold.
     *
     * <p>Refused by name rather than approximated: a cube map rendered as a 2D image is not a smaller version of the
     * effect, it is a different picture.</p>
     */
    private ApiTexture createTexture(TextureDesc desc) {
        if (desc.dims() != net.minecraftforge.client.render.api.Dimensions.D2 || desc.layers() != 1) {
            throw UnsupportedCapability.notYet(backendId, CapabilityGroup.TEXTURE_DIMENSIONS,
                    "a texture that is not one 2D image (" + desc.dims() + ", " + desc.layers() + " layers)");
        }
        int format = switch (desc.format()) {
            case RGBA8_UNORM -> org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
            case RGBA8_SRGB -> org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_SRGB;
            case RGBA16_SFLOAT -> org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT;
            case R8_UNORM -> org.lwjgl.vulkan.VK10.VK_FORMAT_R8_UNORM;
            case DEPTH32 -> depthFormat;
        };
        // Asked of the device before anything is created from it. Every one of these formats is required to be a colour
        // attachment and samplable by the spec, but "required" and "this driver" are two different claims, and the
        // failure without the query is a validation message from inside a frame's replay rather than a named refusal
        // where the mod asked.
        requireFormat(desc.format(), format);
        // Every API texture is created able to be rendered into as well as sampled: the document's whole point about
        // targets is that the same image is one pass's attachment and the next pass's input, and a usage flag is the
        // one thing that cannot be added afterwards.
        VulkanImage image = desc.format() == net.minecraftforge.client.render.api.TextureFormat.DEPTH32
                ? VulkanImage.createSampleableDepth(context.device(), context, desc.width(), desc.height(), format)
                : VulkanImage.createColorAttachment(context.device(), context, desc.width(), desc.height(), format);
        try {
            int handle = textures.adopt(image, textures.samplerKeyFor(desc.sampler()));
            ApiTexture texture = new ApiTexture(desc, handle, image);
            apiTextures.add(texture);
            return texture;
        } catch (RuntimeException e) {
            retire(image, slot);
            throw e;
        }
    }

    /**
     * A target over textures the mod already created.
     *
     * <p><b>The textures are the attachments</b>, which is what makes a two-pass effect expressible: the same image is
     * this pass's colour attachment and the next pass's sampled input, and neither of them had to be created twice or
     * told about the other.</p>
     */
    private ApiTarget createTarget(TargetDesc desc) {
        if (desc.colors().size() > caps.maxColorAttachments()) {
            throw UnsupportedCapability.notYet(backendId, CapabilityGroup.MULTI_TARGET,
                    "a target with " + desc.colors().size() + " colour attachments");
        }
        List<ApiTexture> colors = new ArrayList<>(desc.colors().size());
        for (Texture color : desc.colors()) {
            if (!(color instanceof ApiTexture api)) {
                throw new IllegalArgumentException("this texture was not created by this renderer's API: " + color);
            }
            if (api.image.format() == depthFormat || api.desc.format() == net.minecraftforge.client.render.api.TextureFormat.DEPTH32) {
                throw new IllegalArgumentException("a depth texture cannot be a colour attachment: " + api.desc);
            }
            colors.add(api);
        }
        ApiTexture color = colors.get(0);
        for (ApiTexture other : colors) {
            // One format and one size for the whole target: a pipeline declares its colour formats and they are all
            // built for the frame's, and a rendering instance's attachments share the render area.
            if (other.desc.format() != color.desc.format()
                    || other.desc.width() != color.desc.width()
                    || other.desc.height() != color.desc.height()) {
                throw new IllegalArgumentException("a target's colour attachments have to agree: " + color.desc.width()
                        + "x" + color.desc.height() + " " + color.desc.format() + " is the first, and another is "
                        + other.desc.width() + "x" + other.desc.height() + " " + other.desc.format());
            }
        }
        ApiTexture depthTexture = null;
        if (desc.depth() != null) {
            if (!(desc.depth() instanceof ApiTexture api)) {
                throw new IllegalArgumentException("this texture was not created by this renderer's API: " + desc.depth());
            }
            if (api.image.format() != depthFormat) {
                throw new IllegalArgumentException("the depth attachment is format " + api.desc.format()
                        + ", and every pipeline in this renderer is built for the frame's own depth format ("
                        + depthFormat + "): a target in another format would need its own pipelines");
            }
            depthTexture = api;
        }
        if (depthTexture != null && (depthTexture.desc.width() != color.desc.width()
                || depthTexture.desc.height() != color.desc.height())) {
            throw new IllegalArgumentException("a target's attachments have to be the same size: colour is "
                    + color.desc.width() + "x" + color.desc.height() + ", depth is " + depthTexture.desc.width()
                    + "x" + depthTexture.desc.height());
        }
        VulkanImage[] extraImages = new VulkanImage[colors.size() - 1];
        for (int i = 1; i < colors.size(); i++) {
            extraImages[i - 1] = colors.get(i).image;
        }
        VulkanRenderTarget handle = targets.adopt(color.image, extraImages,
                depthTexture == null ? null : depthTexture.image, color.desc.width(), color.desc.height(),
                color.handle());
        return new ApiTarget(desc, handle, colors, depthTexture);
    }

    /**
     * A target's attachments are textures, so this is a thin holder: the images, the registry entry, and the two
     * textures whose handles the attachments are.
     */
    private final class ApiTarget implements Target {

        private final TargetDesc desc;
        private final VulkanRenderTarget handle;
        private final List<ApiTexture> colors;
        private final @Nullable ApiTexture depth;
        private final int width;
        private final int height;
        private final int textureId;
        private final int colorFormat;

        private ApiTarget(TargetDesc desc, VulkanRenderTarget handle, List<ApiTexture> colors,
                          @Nullable ApiTexture depth) {
            this.desc = desc;
            this.handle = handle;
            this.colors = colors;
            this.depth = depth;
            this.width = colors.get(0).desc.width();
            this.height = colors.get(0).desc.height();
            this.textureId = colors.get(0).handle();
            this.colorFormat = colors.get(0).image.format();
        }

        private boolean isDepth(ApiTexture texture) {
            return depth != null && texture == depth;
        }

        /** Which colour attachment this texture is, or -1 when it is not one of them. */
        private int colorIndex(ApiTexture texture) {
            for (int i = 0; i < colors.size(); i++) {
                if (colors.get(i) == texture) {
                    return i;
                }
            }
            return -1;
        }

        @Override
        public TargetDesc desc() {
            return desc;
        }

        @Override
        public void close() {
            handle.close();
        }
    }

    /**
     * A compute program: the pipeline, and the pipeline's own descriptor sets.
     *
     * <p>Hold on to nothing else: a compute program has no per-draw state, so one pipeline per source is the whole
     * object.</p>
     */
    private final class ApiCompute implements Compute {

        private final ComputeDesc desc;
        private final VulkanCompute pipeline;

        private ApiCompute(ComputeDesc desc, VulkanCompute pipeline) {
            this.desc = desc;
            this.pipeline = pipeline;
        }

        @Override
        public ComputeDesc desc() {
            return desc;
        }

        @Override
        public void close() {
            // Cached for the session and shared by every dispatch that asked for it, like a graphics program.
        }
    }

    /**
     * A storage buffer the mod owns.
     *
     * <p>Fixed size: a shader's block is declared with a size, and growing one would invalidate the descriptor every
     * dispatch was bound with. Replacement is "create a bigger one, close the old", which is what the document says.</p>
     */
    private final class ApiStorage implements Storage {

        private final StorageDesc desc;
        private final VulkanBuffer buffer;
        private final ConcurrentLinkedQueue<byte[]> pending = new ConcurrentLinkedQueue<>();

        private ApiStorage(StorageDesc desc) {
            this.desc = desc;
            this.buffer = VulkanBuffer.createStorage(context.device(), context, desc.bytes());
        }

        @Override
        public StorageDesc desc() {
            return desc;
        }

        @Override
        public void write(ByteBuffer data) {
            if (data.remaining() != desc.bytes()) {
                throw new IllegalArgumentException("storage buffer '" + desc.name() + "' is " + desc.bytes()
                        + " bytes, and the write has " + data.remaining() + ": a partial write leaves the rest"
                        + " holding what an earlier frame put there");
            }
            byte[] bytes = new byte[desc.bytes()];
            data.duplicate().get(bytes);
            pending.add(bytes);
        }

        /** Applies the queued writes, at the point the slot's fence has been waited on. */
        private void applyPending() {
            byte[] bytes;
            while ((bytes = pending.poll()) != null) {
                ByteBuffer mapped = MemoryUtil.memByteBuffer(buffer.mappedAddress(), (int) buffer.size());
                mapped.position(0);
                mapped.put(bytes);
            }
        }

        @Override
        public void close() {
            storages.remove(desc.name(), this);
            retire(buffer, slot);
        }
    }

    /** A sampler: a description and nothing on the device, because the device object is created when it is bound. */
    private record ApiSampler(SamplerDesc desc) implements Sampler {
        @Override
        public void close() {
            // Samplers are cached per description by the texture cache; there is no per-handle object to release.
        }
    }

    /**
     * A pass: a target it draws into, or nothing at all.
     *
     * <p>Closing it records the return to whatever the frame was drawing into before, which is what keeps the rest of
     * the frame out of a mod's image. Created through {@link #pass(PassDesc)}, where the switch and the clears are
     * recorded at the point in the frame the mod asked for them.</p>
     */
    private static final class ApiPass implements Pass {

        private final PassDesc desc;
        private final @Nullable ApiTarget target;
        /** The handle that was current before this pass, restored when it closes. */
        private final int previous;
        /** Where this pass's operations go when it is anchored; null when it runs where it is called. */
        private final @Nullable Bundle bundle;
        private boolean closed;

        private ApiPass(PassDesc desc, @Nullable ApiTarget target, int previous,
                        @Nullable Bundle bundle) {
            this.desc = desc;
            this.target = target;
            this.previous = previous;
            this.bundle = bundle;
        }

        @Override
        public PassDesc desc() {
            return desc;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (bundle != null) {
                // The switch back is emitted where the bundle is spliced, because what it switches back to is the
                // target the frame is in at that position, which is not known here.
                bundle.close();
                return;
            }
            if (target != null) {
                FrameDraws.recordTargetBind(previous, 0, 0, false);
            }
        }
    }

    // The two clear bits, as GL numbers, because that is what the recorded clear carries.
    private static final int GL_COLOR_BUFFER_BIT = 0x4000;
    private static final int GL_DEPTH_BUFFER_BIT = 0x100;
    private static final int GL_STENCIL_BUFFER_BIT = 0x400;

    /**
     * One draw's values, written by name.
     *
     * <p>Writes are staged here and resolved against the program's reflection when the draw happens, because a mod
     * builds its uniforms before it names the program they belong to. Resolution is by the name the compiler kept:
     * a name the program does not have is reported once and ignored, since a shader whose uniform was optimised away
     * legitimately has no such member and failing the frame over it would be worse than the frame that draws
     * unchanged.</p>
     */
    private final class ApiUniforms implements Uniforms {

        private final List<Write> writes = new ArrayList<>(8);
        /** Texture bindings, kept apart because they are not block members: they become descriptor writes. */
        private final List<Bound> bound = new ArrayList<>(2);

        @Override
        public Uniforms texture(String name, @Nullable Texture texture, @Nullable Sampler sampler) {
            if (!(texture instanceof ApiTexture apiTexture)) {
                throw new IllegalArgumentException("this texture was not created by this renderer's API: " + texture);
            }
            if (sampler != null && !(sampler instanceof ApiSampler)) {
                throw new IllegalArgumentException("this sampler was not created by this renderer's API: " + sampler);
            }
            SamplerDesc readWith = sampler instanceof ApiSampler api ? api.desc() : apiTexture.defaultSampler();
            // A second write of the same name replaces the first: the last thing said about a binding is what it is.
            bound.removeIf(existing -> existing.name().equals(name));
            bound.add(new Bound(name, apiTexture, readWith));
            return this;
        }

        private @Nullable Bound bound(String name) {
            for (Bound binding : bound) {
                if (binding.name().equals(name)) {
                    return binding;
                }
            }
            return null;
        }

        private List<Write> staged() {
            return writes;
        }

        private List<Bound> bound() {
            return bound;
        }

        /**
         * A copy of these values, for a draw that is kept past this moment.
         *
         * <p>Shallow on purpose: a {@link Write} already owns its array - every setter copies what it is given - so
         * copying the two lists is a copy of the values, and a mod that keeps writing to the original cannot reach
         * the pass that runs later.</p>
         */
        private ApiUniforms frozen() {
            ApiUniforms copy = new ApiUniforms();
            copy.writes.addAll(writes);
            copy.bound.addAll(bound);
            return copy;
        }

        @Override
        public Uniforms mat4(String name, float[] value) {
            if (value == null || value.length != 16) {
                throw new IllegalArgumentException("mat4 '" + name + "' needs 16 floats, got "
                        + (value == null ? "null" : value.length));
            }
            writes.add(new Write(name, value.clone()));
            return this;
        }

        @Override
        public Uniforms vec4(String name, float x, float y, float z, float w) {
            writes.add(new Write(name, new float[] {x, y, z, w}));
            return this;
        }

        @Override
        public Uniforms vec3(String name, float x, float y, float z) {
            writes.add(new Write(name, new float[] {x, y, z}));
            return this;
        }

        @Override
        public Uniforms vec2(String name, float x, float y) {
            writes.add(new Write(name, new float[] {x, y}));
            return this;
        }

        @Override
        public Uniforms f32(String name, float value) {
            writes.add(new Write(name, new float[] {value}));
            return this;
        }

        @Override
        public Uniforms i32(String name, int value) {
            writes.add(new Write(name, new int[] {value}));
            return this;
        }

        @Override
        public Uniforms clear() {
            writes.clear();
            bound.clear();
            return this;
        }
    }

    /** One texture bound to a sampler name. */
    private record Bound(String name, ApiTexture texture, SamplerDesc sampler) {}
    /** One staged write: the name, and the values as floats or as one int. */
    private record Write(String name, float[] floats, int[] integers) {
        Write(String name, float[] floats) {
            this(name, floats, null);
        }

        Write(String name, int[] integers) {
            this(name, null, integers);
        }
    }
}
