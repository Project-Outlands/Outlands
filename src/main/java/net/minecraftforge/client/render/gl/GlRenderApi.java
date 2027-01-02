package net.minecraftforge.client.render.gl;

import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.RenderBackends;
import net.minecraftforge.client.render.api.AttachmentOp;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Compute;
import net.minecraftforge.client.render.api.ComputeDesc;
import net.minecraftforge.client.render.api.ColorWriteMask;
import net.minecraftforge.client.render.api.Content;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DepthBias;
import net.minecraftforge.client.render.api.Dimensions;
import net.minecraftforge.client.render.api.DispatchSize;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.DrawIndirect;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.Sampler;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.SceneSource;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Stencil;
import net.minecraftforge.client.render.api.Storage;
import net.minecraftforge.client.render.api.StorageDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.Uniforms;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.gl.GlTextureUploads.Region;
import net.minecraftforge.client.render.item.GlItemRenderApi;
import net.minecraftforge.client.render.item.ItemRenderApi;
import net.minecraftforge.client.render.model.GlModelRenderApi;
import net.minecraftforge.client.render.model.ModelRenderApi;
import net.minecraftforge.client.render.stage.FrameBoundaries;
import net.minecraftforge.client.render.stage.RenderStages;
import net.minecraftforge.client.render.vertex.FrameViews;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.ARBSamplerObjects;
import org.lwjgl.opengl.ARBVertexArrayObject;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.NVPrimitiveRestart;
import org.lwjgl.opengl.GLCapabilities;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The render API on the game's own OpenGL compatibility context.
 *
 * <p>GL is immediate, so ordinary passes execute at the call site. An anchored pass is the one deferred thing: its
 * draws and uniform snapshots are kept until the named stage boundary, then executed there. GPU resources are created
 * lazily on the render thread, which lets the object-creation and upload calls keep the API's worker-thread contract.</p>
 */
public final class GlRenderApi implements RenderApi, RenderStages.Listener {

    private static final Logger LOGGER = LogManager.getLogger("RenderApi/GL");
    private static final int ALL_ATTRIB_BITS = GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT
            | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_STENCIL_BUFFER_BIT | GL11.GL_TEXTURE_BIT
            | GL11.GL_POLYGON_BIT | GL11.GL_SCISSOR_BIT | GL11.GL_VIEWPORT_BIT;

    private final Thread renderThread = Thread.currentThread();
    private final String backendId = RenderBackends.VANILLA_GL_ID;
    private final Caps caps;
    private final int vao;
    private final int maxClipPlanes;
    private final boolean depthClampSupported;
    private final boolean primitiveRestartSupported;
    private final boolean fixedIndexRestartSupported;
    private final boolean nvPrimitiveRestartSupported;
    private final boolean rasterizerDiscardSupported;
    private final boolean samplerObjectsSupported;
    private final boolean packedDepth32Supported;
    private final boolean framebufferSrgbSupported;
    private final boolean r8Supported;
    private final int maxVertexAttributes;
    private int enabledVertexAttributes;
    private final IntBuffer viewportQuery = BufferUtils.createIntBuffer(4);
    // Creation and close may come from workers. The API monitor guards membership and handle counts;
    // compilation, reflection and native deletion are confined to the render thread.
    private final Map<ProgramDesc, GlProgram> programs = new HashMap<>();
    private final GlItemRenderApi itemRender = new GlItemRenderApi(this);
    private final GlModelRenderApi modelRender = new GlModelRenderApi(this);
    private final ConcurrentLinkedQueue<Runnable> deletions = new ConcurrentLinkedQueue<>();
    private final Map<Integer, List<GlPass>> anchored = new HashMap<>();
    // Render-thread scopes, innermost first. Anchored recordings are not native scopes until replay.
    private final ArrayDeque<GlPass> openPasses = new ArrayDeque<>();
    private @Nullable TargetScope activeScope;
    private final FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
    private long boundaryFrame = -1;
    private boolean replaying;
    private final Map<VertexLayout, GlMesh> fullscreenMeshes = new HashMap<>();
    private final GlVanillaTextures vanillaTextures = new GlVanillaTextures(this);
    private @Nullable GlTexture whiteTexture;
    private volatile boolean closed;

    public GlRenderApi() {
        this(requireContext()); // Check before initializing effects or allocating any GPU resources.
    }

    private GlRenderApi(GLCapabilities gl) {
        // Resource descriptors can be checked on workers, where no GL context is current.
        framebufferSrgbSupported = gl.OpenGL30 || gl.GL_ARB_framebuffer_sRGB || gl.GL_EXT_framebuffer_sRGB;
        r8Supported = gl.OpenGL30 || gl.GL_ARB_texture_rg;
        maxVertexAttributes = GL11.glGetInteger(GL20.GL_MAX_VERTEX_ATTRIBS);
        maxClipPlanes = Math.max(0, GL11.glGetInteger(GL11.GL_MAX_CLIP_PLANES));
        depthClampSupported = gl.OpenGL32 || gl.GL_ARB_depth_clamp;
        primitiveRestartSupported = gl.OpenGL31;
        fixedIndexRestartSupported = gl.OpenGL43 || gl.GL_ARB_ES3_compatibility;
        nvPrimitiveRestartSupported = gl.GL_NV_primitive_restart;
        rasterizerDiscardSupported = gl.OpenGL30 || gl.GL_EXT_transform_feedback || gl.GL_NV_transform_feedback;
        samplerObjectsSupported = gl.OpenGL33 || gl.GL_ARB_sampler_objects;
        packedDepth32Supported = gl.OpenGL30 || gl.GL_ARB_depth_buffer_float;
        int maxTextureSize = GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
        FloatBuffer lineWidthRange = BufferUtils.createFloatBuffer(2);
        GL11.glGetFloatv(GL12.GL_ALIASED_LINE_WIDTH_RANGE, lineWidthRange);
        float maxLineWidth = Math.max(1.0F, lineWidthRange.get(1));
        EnumSet<CapabilityGroup> groups = EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES,
                CapabilityGroup.ITEM_EFFECT, CapabilityGroup.MODEL_EFFECT);
        if (maxLineWidth > 1.0F) {
            groups.add(CapabilityGroup.LINE_WIDTH);
        }
        caps = Caps.of(backendId, groups, 1, maxTextureSize, 0, maxLineWidth);
        vao = ARBVertexArrayObject.glGenVertexArrays();
        if (vao == 0) {
            throw new UnsupportedOperationException("the driver could not allocate a vertex array object");
        }
        RenderStages.listener(this);
        LOGGER.info("GL render API: {} (max texture {}, max line width {})", caps.groups(), maxTextureSize,
                maxLineWidth);
    }

    /** Checks the current native context, not a requested profile or the legacy shim's advertised extensions. */
    public static boolean isSupported() {
        return unavailableReason(currentContext()) == null;
    }

    private static @Nullable GLCapabilities currentContext() {
        try {
            return GL.getCapabilities();
        } catch (IllegalStateException noContext) {
            return null;
        }
    }

    private static GLCapabilities requireContext() {
        GLCapabilities gl = currentContext();
        String reason = unavailableReason(gl);
        if (reason != null) throw new UnsupportedOperationException(reason);
        return gl;
    }

    private static @Nullable String unavailableReason(@Nullable GLCapabilities gl) {
        if (gl == null) return "no current OpenGL context";
        // LWJGL also sets this for core profiles and GL 3.1 without ARB_compatibility. The draw scopes use
        // glPushAttrib/glPushClientAttrib, and camera capture needs the fixed-function matrix stacks.
        if (gl.forwardCompatible) {
            return "OpenGL compatibility context required (matrix and attribute stacks)";
        }
        // LWJGL checks each version's entry points independently, not cumulatively.
        if (!gl.OpenGL21) return "OpenGL 2.1 required (GLSL 1.20)";
        if (!gl.OpenGL20) return "OpenGL 2.0 shader entry points required";
        if (!gl.OpenGL11 || !gl.OpenGL12 || !gl.OpenGL13 || !gl.OpenGL14 || !gl.OpenGL15) {
            return "OpenGL 1.1 through 1.5 compatibility entry points required";
        }
        if (!gl.OpenGL30 && !gl.GL_ARB_vertex_array_object) {
            return "OpenGL 3.0 or GL_ARB_vertex_array_object required";
        }
        // EXT_framebuffer_object alone has different entry points and no independent READ/DRAW bindings.
        if (!gl.OpenGL30 && !gl.GL_ARB_framebuffer_object) {
            return "OpenGL 3.0 or GL_ARB_framebuffer_object required";
        }
        return null;
    }

    @Override
    public Caps caps() {
        return caps;
    }

    @Override
    public FrameView frameView() {
        ensureRenderThread("reading the frame");
        return FrameViews.current();
    }

    @Override
    public Texture texture(TextureDesc desc) {
        ensureOpen();
        if (desc.dims() != Dimensions.D2) {
            throw UnsupportedCapability.of(CapabilityGroup.TEXTURE_DIMENSIONS, backendId,
                    "a " + desc.dims() + " texture");
        }
        if (desc.format() == TextureFormat.RGBA16_SFLOAT) {
            throw UnsupportedCapability.of(CapabilityGroup.HDR_TARGET, backendId, "a floating-point colour texture");
        }
        if (desc.format() == TextureFormat.R8_UNORM && !r8Supported) {
            throw new UnsupportedOperationException("render backend '" + backendId
                    + "' cannot create single-channel R8 textures on this GL context");
        }
        if (desc.width() > caps.maxTextureSize() || desc.height() > caps.maxTextureSize()) {
            throw new IllegalArgumentException("texture size " + desc.width() + "x" + desc.height()
                    + " exceeds the GL backend limit " + caps.maxTextureSize());
        }
        GlTextureUploads.validateSampler(desc);
        // NPOT textures and sRGB sampling are core in GL 2.0 and 2.1 respectively. sRGB writes are separate.
        return new GlTexture(this, desc);
    }

    @Override
    public Texture importTexture(ResourceLocation location) {
        ensureRenderThread("importing a vanilla texture");
        ensureOpen();
        caps.require(CapabilityGroup.VANILLA_TEXTURES, "importing a vanilla texture");
        if (location == null) {
            throw new IllegalArgumentException("the imported texture location is null");
        }
        return vanillaTextures.acquire(location);
    }

    @Override
    public Sampler sampler(SamplerDesc desc) {
        throw UnsupportedCapability.of(CapabilityGroup.SEPARATE_SAMPLER, backendId, "a sampler object");
    }

    @Override
    public Target target(TargetDesc desc) {
        ensureOpen();
        if (desc.colors().size() > 1) {
            throw UnsupportedCapability.of(CapabilityGroup.MULTI_TARGET, backendId,
                    "a target with " + desc.colors().size() + " colour attachments");
        }
        if (desc.colors().isEmpty()) {
            throw new IllegalArgumentException("render backend '" + backendId
                    + "' does not support depth-only targets");
        }
        GlTexture color = glTexture(desc.colors().getFirst(), "colour attachment");
        color.requireOpen();
        if (color.desc().format() == TextureFormat.DEPTH32) {
            throw new IllegalArgumentException("a depth texture cannot be a colour attachment");
        }
        if (color.desc().format() == TextureFormat.RGBA8_SRGB && !framebufferSrgbSupported) {
            throw new UnsupportedOperationException("render backend '" + backendId + "' cannot render into an sRGB"
                    + " attachment on this GL context: it has no framebuffer-sRGB extension, so the values would be"
                    + " stored unencoded");
        }
        GlTexture depth = desc.depth() == null ? null : glTexture(desc.depth(), "depth attachment");
        if (depth != null) depth.requireOpen();
        if (depth != null && depth.desc().format() != TextureFormat.DEPTH32) {
            throw new IllegalArgumentException("a GL depth attachment must use DEPTH32, not " + depth.desc().format());
        }
        if (depth != null && (depth.desc().width() != color.desc().width()
                || depth.desc().height() != color.desc().height())) {
            throw new IllegalArgumentException("colour and depth attachments must have the same size");
        }
        return new GlTarget(this, desc, color, depth);
    }

    @Override
    public ItemRenderApi itemRender() {
        return itemRender;
    }

    @Override
    public ModelRenderApi modelRender() {
        return modelRender;
    }

    @Override
    public synchronized Program program(ProgramDesc desc) {
        ensureOpen();
        checkLayout(desc.layout());
        GlProgram shared = programs.computeIfAbsent(desc, key -> new GlProgram(this, key));
        shared.handles++;
        return new ProgramHandle(shared);
    }

    @Override
    public Compute compute(ComputeDesc desc) {
        throw UnsupportedCapability.of(CapabilityGroup.COMPUTE, backendId, "a compute program");
    }

    @Override
    public Mesh mesh(MeshDesc desc) {
        ensureOpen();
        checkLayout(desc.layout());
        return new GlMesh(this, desc);
    }

    private void checkLayout(VertexLayout layout) {
        int count = layout.shaderAttributes().size();
        if (count == 0 || count > maxVertexAttributes) {
            throw new IllegalArgumentException("GL vertex layout has " + count + " attributes; expected 1.."
                    + maxVertexAttributes);
        }
    }

    @Override
    public Storage storage(StorageDesc desc) {
        throw UnsupportedCapability.of(CapabilityGroup.STORAGE_BUFFERS, backendId, "a storage buffer");
    }

    @Override
    public Pass pass(PassDesc desc) {
        ensureRenderThread("creating a pass");
        ensureOpen();
        syncFrame();
        if (desc.target() != null) {
            if (!(desc.target() instanceof GlTarget target) || target.api != this) {
                throw new IllegalArgumentException("the pass target must be from this GL render API");
            }
            target.requireAttachmentsOpen();
        }
        if (desc.anchor() == null) {
            GlPass pass = new GlPass(desc, -1);
            openPasses.push(pass);
            return pass;
        }
        int gap = FrameBoundaries.gapOf(desc.anchor());
        if (boundaryFrame == 0) throw new IllegalStateException("cannot schedule an anchor before the first game frame");
        if (cursor.hasFired(gap)) {
            throw new IllegalStateException("the anchor '" + desc.anchor() + "' has already been passed this frame;"
                    + " use a current pass for work that starts here");
        }
        GlPass pass = new GlPass(desc, gap);
        anchored.computeIfAbsent(gap, ignored -> new ArrayList<>()).add(pass);
        return pass;
    }

    @Override
    public Uniforms uniforms() {
        ensureRenderThread("creating uniforms");
        return new GlUniforms();
    }

    @Override
    public void captureScene(SceneSource source, Texture into) {
        throw UnsupportedCapability.of(CapabilityGroup.SCENE_INPUTS, backendId, "scene capture");
    }

    @Override
    public void captureScene(Pass pass, SceneSource source, Texture into) {
        throw UnsupportedCapability.of(CapabilityGroup.SCENE_INPUTS, backendId, "scene capture");
    }

    @Override
    public void draw(Pass pass, DrawCall call) {
        ensureRenderThread("drawing");
        GlPass glPass = glPass(pass);
        glPass.requireFrame(FrameViews.frame());
        glPass.submit(call, false);
    }

    @Override
    public void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands) {
        throw UnsupportedCapability.of(CapabilityGroup.INDIRECT_DRAW, backendId, "an indirect draw");
    }

    @Override
    public void dispatch(Pass pass, Compute compute, DispatchSize groups) {
        throw UnsupportedCapability.of(CapabilityGroup.COMPUTE, backendId, "a compute dispatch");
    }

    @Override
    public void fullscreenPass(Pass pass, DrawCall call) {
        ensureRenderThread("drawing a full-screen pass");
        GlPass glPass = glPass(pass);
        glPass.requireFrame(FrameViews.frame());
        glPass.submit(call, true);
    }

    @Override
    public void changed(int stage) {
        if (closed || stage == RenderStages.UNKNOWN || !isRenderThread()) return;
        syncFrame();
        if (replaying && cursor.wouldAdvance(stage)) {
            // A lazy mod texture can enter a renderer from inside replay. Queuing just the new gap here
            // would run it later against the wrong target/viewport; reject it BEFORE advancing the cursor.
            throw new IllegalStateException("cannot cross a new render boundary during anchor replay: "
                    + RenderStages.name(stage));
        }
        deliver(cursor.advance(stage));
    }

    /**
     * Flushes every anchored pass into the game's current framebuffer before Minecraft copies it to the window.
     *
     * <p>This is deliberately separate from {@link #endFrame()}: content drawn after the framebuffer blit would be
     * visible on screen but absent from vanilla's {@code ScreenShotHelper}, which reads the Minecraft framebuffer
     * texture.</p>
     *
     * <p><b>Render thread only, and silent about it.</b> A frame's anchors belong to the thread that recorded them.
     * The splash renderer calls {@code present()} from its own thread with a shared context, and running a frame's
     * passes or resetting its state there would race the client thread; a call from anywhere else does nothing.</p>
     */
    public void beforePresent() {
        if (closed || !isRenderThread()) return;
        syncFrame();
        if (replaying && !cursor.finished()) {
            throw new IllegalStateException("cannot cross before:present during anchor replay");
        }
        deliver(cursor.finish());
    }

    /** A native buffer swap is not a game-frame boundary. F11, loading screens and mods can swap in the
     * middle of a tick; a shared splash context can swap from a different thread. Retire only after the
     * game-loop pre-blit hook has already consumed this frame's final gap. */
    public void onDisplaySwap() {
        if (closed || !isRenderThread() || replaying) return;
        if (boundaryFrame == FrameViews.frame() && cursor.finished()) {
            endFrame();
        } else if (anchored.isEmpty() && openPasses.isEmpty()) {
            // Loading screens can swap many times before a game frame begins. Nothing can still consume
            // these deletions; retire them without moving the cursor or closing any API scope.
            runDeletions();
        }
    }

    /** Explicitly finishes the game frame and retires closed resources. A host without a separate pre-blit hook
     * may call this at the actual end of the frame, not on every native swap. */
    public void endFrame() {
        if (closed || Thread.currentThread() != renderThread) {
            return;
        }
        if (replaying) throw new IllegalStateException("cannot end the frame during anchor replay");
        try {
            beforePresent();
        } finally {
            closeOrdinaryPasses();
            discardAnchors();
            runDeletions();
            // Keep the gaps fired. A second swap or a late registration is not a new game frame.
        }
    }

    /** Retires backend-owned resources and pending deletions while the GL context still exists. */
    public synchronized void close() {
        if (closed) {
            return;
        }
        ensureRenderThread("closing the GL render API");
        if (replaying) throw new IllegalStateException("cannot close the GL render API during anchor replay");
        closed = true;
        itemRender.close();
        modelRender.close();
        closeOrdinaryPasses();
        discardAnchors();
        for (GlProgram program : programs.values()) {
            program.delete();
        }
        programs.clear();
        for (GlMesh mesh : fullscreenMeshes.values()) {
            mesh.close();
        }
        fullscreenMeshes.clear();
        if (whiteTexture != null) {
            whiteTexture.close();
            whiteTexture = null;
        }
        int vertexArray = vao;
        if (vertexArray != 0) {
            deleteLater(() -> ARBVertexArrayObject.glDeleteVertexArrays(vertexArray));
        }
        runDeletions();
        RenderStages.clearListener(this);
    }

    private void closeOrdinaryPasses() {
        while (!openPasses.isEmpty()) openPasses.element().close();
    }

    /** A current pass inside an API target inherits its image orientation and attachment hazards. A legacy
     * renderer may have temporarily bound a different FBO: only the actual DRAW binding matters here. */
    private @Nullable GlTarget currentTarget() {
        if (activeScope != null) {
            int draw = GL11.glGetInteger(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER_BINDING);
            for (TargetScope scope = activeScope; scope != null; scope = scope.enclosing) {
                if (scope.target.fbo == draw) return scope.target;
            }
        }
        return null; // game/native target, not an API image
    }

    private void syncFrame() {
        long current = FrameViews.frame();
        if (boundaryFrame == current) return;
        if (replaying) throw new IllegalStateException("frame changed during anchor replay");
        if (boundaryFrame != -1) {
            // Even if a previous frame aborted before swap, its work must not draw into this frame.
            closeOrdinaryPasses();
            discardAnchors();
            runDeletions();
        }
        cursor.reset();
        boundaryFrame = current;
    }

    private void discardAnchors() {
        for (List<GlPass> passes : anchored.values()) {
            for (GlPass pass : passes) pass.discard();
        }
        anchored.clear();
    }

    private void deliver(int[] crossed) {
        if (crossed.length == 0 || anchored.isEmpty()) return;
        replaying = true;
        int next = 0;
        try {
            while (next < crossed.length) {
                List<GlPass> passes = anchored.remove(crossed[next++]);
                if (passes == null) continue;
                try {
                    for (GlPass pass : passes) pass.execute();
                } finally {
                    for (GlPass pass : passes) pass.discard();
                }
            }
        } finally {
            // All these gaps have crossed, even if a shader or callback failed halfway through. Release the
            // work that did not run without retrying a partial pass or retaining it until the next frame.
            while (next < crossed.length) {
                List<GlPass> skipped = anchored.remove(crossed[next++]);
                if (skipped != null) for (GlPass pass : skipped) pass.discard();
            }
            replaying = false;
        }
    }

    private void executeDraw(DrawCall call, GlProgram program, @Nullable GlMeshData version,
                             @Nullable GlTarget destination, boolean namedViewport) {
        boolean flipY = destination == null; // native target is bottom-up; an API image keeps v=0 at its top
        if (closed) {
            throw new IllegalStateException("the GL render API is closed");
        }
        GlMesh mesh;
        if (version == null) {
            // Fullscreen submissions never access the caller's mesh, including while taking a snapshot.
            mesh = fullscreenMeshes.computeIfAbsent(program.desc.layout(), layout -> {
                GlMesh generated = new GlMesh(this,
                        new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES));
                generated.upload(fullscreenVertices(layout), null);
                return generated;
            });
            version = mesh.version();
        } else {
            mesh = glMesh(call.mesh());
        }

        GlUniforms uniforms = call.uniforms() == null ? new GlUniforms() : glUniforms(call.uniforms());
        // Resolving a vanilla image can run a lazy TextureManager upload. Do that on vanilla's original unit,
        // before the draw temporarily binds its own textures. Only native names cross into the binding loop.
        TextureUnits units = new TextureUnits(program.samplers.size(), samplerObjectsSupported);
        uniforms.prepareVanillaImages(program, this, units);

        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int previousArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int previousElementBuffer = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        float previousLineWidth = GL11.glGetFloat(GL11.GL_LINE_WIDTH);
        GL11.glPushAttrib(ALL_ATTRIB_BITS);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        int silenced = 0;
        try {
            silenced = silenceExternalState();
            GL20.glUseProgram(program.id);
            if (program.flipYLocation >= 0) {
                GL20.glUniform1i(program.flipYLocation, flipY ? 1 : 0);
            }
            if (destination != null) {
                destination.applyEncoding();
                if (namedViewport) GL11.glViewport(0, 0, destination.viewport.width(), destination.viewport.height());
            }
            applyState(call, flipY);
            // Pending attachment uploads use the entry unit. Samplers select their own units below.
            units.rememberActive(previousActiveTexture - GL13.GL_TEXTURE0);
            // An upload can also arrive BETWEEN two draws of an already open pass.
            if (destination != null) destination.prepareAttachments(units);
            uniforms.apply(program, this, units, destination);
            if (mesh.draw(call, version) && destination != null) destination.markDrawn(call);
        } finally {
            restoreExternalState(silenced);
            units.restore();
            GL20.glUseProgram(previousProgram);
            GL13.glActiveTexture(previousActiveTexture);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousArrayBuffer);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, previousElementBuffer);
            GL11.glPopClientAttrib();
            GL11.glPopAttrib();
            GL11.glLineWidth(previousLineWidth);
        }
    }

    private static final int SILENCED_RESTART = 1;
    private static final int SILENCED_FIXED_INDEX = 2;
    private static final int SILENCED_NV_RESTART = 4;
    private static final int SILENCED_DISCARD = 8;

    /**
     * Switches off the states another renderer can leave on that drop a draw's primitives, or its pixels, with no
     * error to show for it: primitive restart in its core, fixed-index and NV forms, and rasterizer discard.
     *
     * <p>Each is saved, switched off for the duration of one draw or one clear, and switched back on by
     * {@link #restoreExternalState(int)} - the pushed attribute mask does not cover all of them, and a caller that
     * enabled one still expects it on afterwards. A restart index is the caller's and is left alone. Only the
     * entries this context has are touched, so a GL 2.1 context never sees an enum it does not know.</p>
     *
     * @return which of the states were on, as the bits {@link #restoreExternalState(int)} takes
     */
    private int silenceExternalState() {
        int silenced = 0;
        if (primitiveRestartSupported && GL11.glIsEnabled(GL31.GL_PRIMITIVE_RESTART)) {
            GL11.glDisable(GL31.GL_PRIMITIVE_RESTART);
            silenced |= SILENCED_RESTART;
        }
        if (fixedIndexRestartSupported && GL11.glIsEnabled(GL43.GL_PRIMITIVE_RESTART_FIXED_INDEX)) {
            GL11.glDisable(GL43.GL_PRIMITIVE_RESTART_FIXED_INDEX);
            silenced |= SILENCED_FIXED_INDEX;
        }
        if (nvPrimitiveRestartSupported) {
            // The NV form is a client-state enable. It is switched off either way; the client's attribute stack
            // is what puts it back, so a driver that does not report it to glIsEnabled cannot lose it.
            if (GL11.glIsEnabled(NVPrimitiveRestart.GL_PRIMITIVE_RESTART_NV)) silenced |= SILENCED_NV_RESTART;
            GL11.glDisableClientState(NVPrimitiveRestart.GL_PRIMITIVE_RESTART_NV);
        }
        if (rasterizerDiscardSupported && GL11.glIsEnabled(GL30.GL_RASTERIZER_DISCARD)) {
            GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
            silenced |= SILENCED_DISCARD;
        }
        return silenced;
    }

    private static void restoreExternalState(int silenced) {
        if ((silenced & SILENCED_RESTART) != 0) GL11.glEnable(GL31.GL_PRIMITIVE_RESTART);
        if ((silenced & SILENCED_FIXED_INDEX) != 0) GL11.glEnable(GL43.GL_PRIMITIVE_RESTART_FIXED_INDEX);
        if ((silenced & SILENCED_NV_RESTART) != 0) GL11.glEnableClientState(NVPrimitiveRestart.GL_PRIMITIVE_RESTART_NV);
        if ((silenced & SILENCED_DISCARD) != 0) GL11.glEnable(GL30.GL_RASTERIZER_DISCARD);
    }

    private static GlUniforms glUniforms(Uniforms uniforms) {
        if (uniforms instanceof GlUniforms gl) {
            return gl;
        }
        throw new IllegalArgumentException("a draw's uniforms must come from this backend's RenderApi.uniforms(),"
                + " not from " + uniforms.getClass().getName());
    }

    /**
     * The texture bindings a draw or target scope touches, and the native samplers displaced by a draw.
     *
     * <p>Minecraft's {@code GlStateManager} caches the bound texture per unit and skips {@code glBindTexture} when it
     * believes the texture is already there. A draw that leaves an API texture on unit 0 desynchronises that cache, and
     * the next vanilla bind of the texture it thinks is bound becomes a no-op that samples the API's instead. Putting
     * back every unit this API touched is what keeps the compatibility lane's state the compatibility lane's.</p>
     */
    private static final class TextureUnits {

        // The native entry unit (possibly above the fragment stage's unit limit), plus one per sampler.
        // One array: touched unit numbers, their previous textures, staged vanilla names indexed by sampler
        // unit, then (only on supporting contexts) displaced sampler names indexed by touched slot.
        private final int capacity;
        private final int samplerOffset;
        private final int[] bindings;
        private int count;

        TextureUnits() { this(0, false); } // attachment allocation/upload never changes a sampler

        TextureUnits(int samplers, boolean samplerObjectsSupported) {
            capacity = samplers + 1;
            int textureSlots = 2 * capacity + samplers;
            samplerOffset = samplerObjectsSupported && samplers > 0 ? textureSlots : -1;
            bindings = new int[samplerOffset < 0 ? textureSlots : textureSlots + capacity];
        }

        void stage(int unit, int vanillaName) { bindings[2 * capacity + unit] = vanillaName; }
        int staged(int unit) { return bindings[2 * capacity + unit]; }

        /** A draw samples with the texture's parameters, not a sampler another renderer left on this unit. */
        void selectForSampling(int unit) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            int slot = rememberActive(unit);
            if (samplerOffset >= 0) {
                int sampler = GL11.glGetInteger(ARBSamplerObjects.GL_SAMPLER_BINDING);
                if (sampler != 0) {
                    bindings[samplerOffset + slot] = sampler;
                    ARBSamplerObjects.glBindSampler(unit, 0);
                }
            }
        }

        /** Saves this already-active unit's texture once. Upload-only callers leave its sampler untouched. */
        int rememberActive(int unit) {
            for (int i = 0; i < count; i++) if (bindings[i] == unit) return i;
            bindings[count] = unit;
            bindings[capacity + count] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            return count++;
        }

        /** Puts back every remembered binding. The active unit is left to the caller to restore. */
        void restore() {
            for (int i = 0; i < count; i++) {
                int unit = bindings[i];
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, bindings[capacity + i]);
                if (samplerOffset >= 0 && bindings[samplerOffset + i] != 0) {
                    ARBSamplerObjects.glBindSampler(unit, bindings[samplerOffset + i]);
                }
            }
        }
    }

    private void applyState(DrawCall call, boolean flipY) {
        // Everything a draw does not say, it must not inherit. The state an earlier draw - vanilla's, a mod's or this
        // API's - left enabled is exactly what makes two identical draws produce two different pictures, so the raster
        // state this API has no vocabulary for is switched off rather than sampled. Every one of these is an enable bit
        // or a value the pushed attribute mask covers, so popping restores them; the states that would drop the whole
        // draw are saved and restored by hand around it.
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        GL11.glDisable(GL11.GL_LINE_STIPPLE);
        GL11.glDisable(GL11.GL_POLYGON_STIPPLE);
        GL11.glDisable(GL11.GL_COLOR_LOGIC_OP);
        GL11.glDisable(GL11.GL_INDEX_LOGIC_OP);
        GL11.glDisable(GL13.GL_MULTISAMPLE);
        GL11.glDisable(GL13.GL_SAMPLE_ALPHA_TO_COVERAGE);
        GL11.glDisable(GL13.GL_SAMPLE_COVERAGE);
        if (depthClampSupported) {
            GL11.glDisable(GL32.GL_DEPTH_CLAMP);
        }
        for (int plane = 0; plane < maxClipPlanes; plane++) {
            GL11.glDisable(GL11.GL_CLIP_PLANE0 + plane);
        }
        GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
        GL11.glDepthRange(0.0, 1.0);
        ColorWriteMask mask = call.colorWriteMask();
        GL11.glColorMask(mask.red(), mask.green(), mask.blue(), mask.alpha());

        if (call.lineWidth() > 1.0F && !caps.supports(CapabilityGroup.LINE_WIDTH)) {
            throw UnsupportedCapability.of(CapabilityGroup.LINE_WIDTH, backendId,
                    "a draw with line width " + call.lineWidth());
        }
        if (call.lineWidth() > caps.maxLineWidth()) {
            throw new IllegalArgumentException("line width " + call.lineWidth() + " exceeds the GL backend limit "
                    + caps.maxLineWidth());
        }
        GL11.glLineWidth(call.lineWidth());

        if (call.blend() == Blend.REPLACE) {
            GL11.glDisable(GL11.GL_BLEND);
        } else {
            GL11.glEnable(GL11.GL_BLEND);
            GlBlendState blend = GlBlendState.of(call.blend());
            GL14.glBlendEquation(blend.equation());
            GL14.glBlendFuncSeparate(blend.srcColor(), blend.dstColor(), blend.srcAlpha(), blend.dstAlpha());
        }

        if (call.depth().test()) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(compare(call.depth().compare()));
        } else {
            GL11.glDisable(GL11.GL_DEPTH_TEST);
        }
        GL11.glDepthMask(call.depth().write());

        // A front face in Y-down API coordinates has negative signed area. The shader
        // reflects Y for native targets (GL CCW), but leaves top-first API images alone (GL CW).
        // The winding is set even when nothing is culled: gl_FrontFacing has to name the same face either way.
        GL11.glFrontFace(flipY ? GL11.GL_CCW : GL11.GL_CW);
        if (call.cull() == Cull.NONE) {
            GL11.glDisable(GL11.GL_CULL_FACE);
        } else {
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(call.cull() == Cull.FRONT ? GL11.GL_FRONT : GL11.GL_BACK);
        }

        if (call.scissor()) {
            Rect box = call.scissorBox();
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewportQuery);
            int x = viewportQuery.get(0) + box.x();
            int y = viewportQuery.get(1) + (flipY ? viewportQuery.get(3) - box.y() - box.height() : box.y());
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(x, y, box.width(), box.height());
        } else {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }

        if (call.bias() == null) {
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
        } else {
            GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glPolygonOffset(call.bias().factor(), call.bias().units());
        }

        Stencil stencil = call.stencil();
        if (stencil == null) {
            GL11.glDisable(GL11.GL_STENCIL_TEST);
        } else {
            if (GL11.glGetInteger(GL11.GL_STENCIL_BITS) == 0) {
                throw new UnsupportedOperationException("render backend '" + backendId
                        + "': the current render target has no stencil attachment");
            }
            GL11.glEnable(GL11.GL_STENCIL_TEST);
            GL11.glStencilFunc(compare(stencil.compare()), stencil.reference(), stencil.compareMask());
            GL11.glStencilMask(stencil.writeMask());
            GL11.glStencilOp(stencilOp(stencil.fail()), stencilOp(stencil.depthFail()), stencilOp(stencil.pass()));
        }
    }

    private GlTexture whiteTexture() {
        if (whiteTexture == null) {
            GlTexture texture = new GlTexture(this, TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM));
            ByteBuffer white = BufferUtils.createByteBuffer(4);
            white.put(new byte[] {(byte) 255, (byte) 255, (byte) 255, (byte) 255}).flip();
            texture.upload(white, 0);
            whiteTexture = texture;
        }
        return whiteTexture;
    }

    private void runDeletions() {
        Runnable deletion;
        while ((deletion = deletions.poll()) != null) {
            deletion.run();
        }
    }

    void deleteLater(Runnable deletion) {
        deletions.add(deletion);
    }

    private static int compare(Depth.Compare compare) {
        if (compare == null) {
            return GL11.GL_ALWAYS;
        }
        return switch (compare) {
            case NEVER -> GL11.GL_NEVER;
            case LESS -> GL11.GL_LESS;
            case LESS_OR_EQUAL -> GL11.GL_LEQUAL;
            case EQUAL -> GL11.GL_EQUAL;
            case NOT_EQUAL -> GL11.GL_NOTEQUAL;
            case GREATER_OR_EQUAL -> GL11.GL_GEQUAL;
            case GREATER -> GL11.GL_GREATER;
            case ALWAYS -> GL11.GL_ALWAYS;
        };
    }

    private static int stencilOp(Stencil.Op op) {
        return switch (op) {
            case KEEP -> GL11.GL_KEEP;
            case ZERO -> GL11.GL_ZERO;
            case REPLACE -> GL11.GL_REPLACE;
            case INCREASE -> GL11.GL_INCR;
            case DECREASE -> GL11.GL_DECR;
            case INVERT -> GL11.GL_INVERT;
            case INCREASE_WRAP -> GL14.GL_INCR_WRAP;
            case DECREASE_WRAP -> GL14.GL_DECR_WRAP;
        };
    }

    private static int primitive(Topology topology) {
        return switch (topology) {
            case TRIANGLES -> GL11.GL_TRIANGLES;
            case TRIANGLE_STRIP -> GL11.GL_TRIANGLE_STRIP;
            case LINES -> GL11.GL_LINES;
            case LINE_STRIP -> GL11.GL_LINE_STRIP;
            case POINTS -> GL11.GL_POINTS;
        };
    }

    private GlTexture glTexture(Texture texture, String what) {
        if (texture instanceof GlTexture gl && gl.api == this) {
            return gl;
        }
        if (texture instanceof GlVanillaTextures.Handle) {
            throw new IllegalArgumentException("imported vanilla textures cannot be render targets");
        }
        throw new IllegalArgumentException(what + " must be a texture from this GL render API");
    }

    private GlProgram glProgram(Program program) {
        ensureOpen();
        if (program instanceof ProgramHandle handle) {
            GlProgram shared = handle.shared;
            if (shared == null) throw new IllegalStateException("the program handle is closed");
            if (shared.api == this) return shared;
        }
        throw new IllegalArgumentException("the program must be from this GL render API");
    }

    private GlMesh glMesh(Mesh mesh) {
        if (mesh instanceof GlMesh gl && gl.api == this) {
            return gl;
        }
        throw new IllegalArgumentException("the mesh must be from the GL render API");
    }

    /** Resolve the geometry at submission, not at the boundary. Each upload already published its own copy. */
    private @Nullable GlMeshData geometry(DrawCall call, GlProgram program, boolean fullscreen) {
        if (fullscreen) return null;
        GlMesh mesh = glMesh(call.mesh());
        if (!mesh.desc.layout().equals(program.desc.layout())) {
            throw new IllegalArgumentException("the mesh and program declare different vertex layouts");
        }
        return mesh.version();
    }

    private GlPass glPass(Pass pass) {
        if (pass instanceof GlPass gl && gl.owner() == this) {
            return gl;
        }
        throw new IllegalArgumentException("the pass must be from the GL render API");
    }

    boolean isRenderThread() {
        return Thread.currentThread() == renderThread;
    }

    void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("the GL render API is closed");
        }
    }

    private void ensureRenderThread(String what) {
        if (Thread.currentThread() != renderThread) {
            throw new IllegalStateException(what + " is render-thread only");
        }
    }

    static ByteBuffer fullscreenVertices(VertexLayout layout) {
        int stride = layout.stride();
        ByteBuffer vertices = BufferUtils.createByteBuffer(stride * 3);
        float[] positions = {-1.0F, -1.0F, 0.0F, -1.0F, 3.0F, 0.0F, 3.0F, -1.0F, 0.0F};
        float[] uvs = {0.0F, 0.0F, 0.0F, 2.0F, 2.0F, 0.0F};
        for (int vertex = 0; vertex < 3; vertex++) {
            for (VertexLayout.Attribute attribute : layout.shaderAttributes()) {
                int at = vertex * stride + attribute.offset();
                switch (attribute.usage()) {
                    case POSITION -> writeFloats(vertices, at, attribute,
                            positions[vertex * 3], positions[vertex * 3 + 1], positions[vertex * 3 + 2], 1.0F);
                    case UV -> writeFloats(vertices, at, attribute,
                            uvs[vertex * 2], uvs[vertex * 2 + 1], 0.0F, 1.0F);
                    case COLOR -> writeFloats(vertices, at, attribute, 1.0F, 1.0F, 1.0F, 1.0F);
                    case NORMAL -> writeFloats(vertices, at, attribute, 0.0F, 0.0F, 1.0F, 0.0F);
                    default -> writeFloats(vertices, at, attribute, 0.0F, 0.0F, 0.0F, 0.0F);
                }
            }
        }
        vertices.clear();
        return vertices;
    }

    private static void writeFloats(ByteBuffer out, int offset, VertexLayout.Attribute attribute,
                                    float x, float y, float z, float w) {
        int count = attribute.count();
        VertexFormatElement.EnumType type = attribute.type();
        for (int i = 0; i < count; i++) {
            float value = switch (i) {
                case 0 -> x;
                case 1 -> y;
                case 2 -> z;
                default -> w;
            };
            switch (type) {
                case FLOAT -> out.putFloat(offset + i * 4, value);
                case UBYTE -> out.put(offset + i, (byte) Math.round(attribute.normalized() ? value * 255.0F : value));
                case BYTE -> out.put(offset + i, (byte) Math.round(attribute.normalized() ? value * 127.0F : value));
                case USHORT -> out.putShort(offset + i * 2,
                        (short) Math.round(attribute.normalized() ? value * 65535.0F : value));
                case SHORT -> out.putShort(offset + i * 2,
                        (short) Math.round(attribute.normalized() ? value * 32767.0F : value));
                case UINT -> out.putInt(offset + i * 4, Math.round(value));
                case INT -> out.putInt(offset + i * 4, Math.round(value));
            }
        }
    }

    /** The caller owns this handle, not the compiled executable shared by equivalent descriptions. */
    private static final class ProgramHandle implements Program {
        private final ProgramDesc desc;
        private volatile @Nullable GlProgram shared;

        private ProgramHandle(GlProgram shared) {
            this.desc = shared.desc;
            this.shared = shared;
        }

        @Override
        public ProgramDesc desc() {
            return desc;
        }

        @Override
        public void close() {
            GlProgram program = shared;
            if (program == null) return;
            GlRenderApi api = program.api;
            synchronized (api) {
                if (shared == null) return;
                shared = null;
                if (--program.handles == 0 && !api.closed) {
                    api.programs.remove(program.desc);
                    // Recorded draws keep the executable, not the handle. Drain after all this frame's anchors,
                    // even if the last handle closed before the first draw compiled it.
                    api.deleteLater(program::delete);
                }
            }
        }
    }

    /** Public close and native retirement are distinct. GL consumes all submissions for this frame before
     * draining deletions. Never capture native names at close: a sealed pass may create them for the first
     * time after that close. Internal replay uses already accepted bindings; new submissions check the handle. */
    private abstract static class FrameResource implements AutoCloseable {
        final GlRenderApi api;
        private final String kind;
        private volatile boolean closed;

        FrameResource(GlRenderApi api, String kind) {
            this.api = api;
            this.kind = kind;
        }

        final void requireOpen() {
            api.ensureOpen();
            if (closed) throw new IllegalStateException("the " + kind + " is closed");
        }

        @Override
        public final synchronized void close() {
            if (closed) return;
            closed = true;
            api.deleteLater(this::retire);
        }

        abstract void retire(); // render thread, after consumption/discard, even on frame failure
    }

    private record TextureBinding(Texture texture, @Nullable Sampler sampler) {}

    private static final class GlUniforms implements Uniforms {
        private final Map<String, Object> values = new LinkedHashMap<>();

        @Override
        public Uniforms texture(String name, Texture texture, @Nullable Sampler sampler) {
            values.put(name, new TextureBinding(texture, sampler));
            return this;
        }

        @Override
        public Uniforms mat4(String name, float[] value) {
            if (value.length != 16) {
                throw new IllegalArgumentException("a mat4 has 16 floats, not " + value.length);
            }
            values.put(name, value.clone());
            return this;
        }

        @Override
        public Uniforms mat4(String name, Matrix4fc value) {
            Objects.requireNonNull(value, "value");
            float[] copy = new float[16];
            value.get(copy);
            values.put(name, copy);
            return this;
        }

        @Override
        public Uniforms vec4(String name, float x, float y, float z, float w) {
            values.put(name, new float[] {x, y, z, w});
            return this;
        }

        @Override
        public Uniforms vec3(String name, float x, float y, float z) {
            values.put(name, new float[] {x, y, z});
            return this;
        }

        @Override
        public Uniforms vec2(String name, float x, float y) {
            values.put(name, new float[] {x, y});
            return this;
        }

        @Override
        public Uniforms f32(String name, float value) {
            values.put(name, value);
            return this;
        }

        @Override
        public Uniforms i32(String name, int value) {
            values.put(name, value);
            return this;
        }

        @Override
        public Uniforms clear() {
            values.clear();
            return this;
        }

        /** Validate at submission; an anchored draw retains only the inputs the linked program reads. */
        GlUniforms forDraw(GlProgram program, boolean snapshot) {
            GlRenderApi api = program.api;
            GlUniforms result = snapshot ? new GlUniforms() : this;
            for (var entry : values.entrySet()) {
                String name = entry.getKey();
                Object value = entry.getValue();
                if (!program.activeInput(name, value)) continue;
                if (value instanceof TextureBinding binding) {
                    if (binding.sampler() != null) throw UnsupportedCapability.of(CapabilityGroup.SEPARATE_SAMPLER,
                            api.backendId, "sampler object '" + name + "'");
                    if (binding.texture() instanceof GlVanillaTextures.Handle borrowed) {
                        // Ordinary draws resolve below; recorded draws retain the location, not today's image.
                        if (snapshot) value = new TextureBinding(borrowed.snapshot(api), null);
                    } else {
                        api.glTexture(binding.texture(), "sampler " + name).requireOpen();
                    }
                }
                if (snapshot) result.values.put(name, value); // setters already own their arrays
            }
            return result;
        }

        private void prepareVanillaImages(GlProgram program, GlRenderApi api, TextureUnits units) {
            for (int unit = 0; unit < program.samplers.size(); unit++) {
                Object value = values.get(program.samplers.get(unit).name());
                if (value instanceof TextureBinding binding
                        && binding.texture() instanceof GlVanillaTextures.Handle borrowed) {
                    units.stage(unit, borrowed.prepare(api));
                }
            }
        }

        void apply(GlProgram program, GlRenderApi api, TextureUnits units, @Nullable GlTarget destination) {
            for (int unit = 0; unit < program.samplers.size(); unit++) {
                var input = program.samplers.get(unit);
                String sampler = input.name();
                TextureBinding binding = (TextureBinding) values.get(sampler);
                int vanillaName = units.staged(unit);
                if (vanillaName != 0) {
                    units.selectForSampling(unit);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, vanillaName);
                } else {
                    // forDraw validated this handle; live vanilla images are always staged above.
                    GlTexture owned = binding == null ? api.whiteTexture() : (GlTexture) binding.texture();
                    if (destination != null && (owned == destination.color || owned == destination.depth)) {
                        throw new IllegalArgumentException("sampler '" + sampler + "' reads an attachment of the"
                                + " current draw target; sample a different image");
                    }
                    if (!owned.desc.sampled()) {
                        throw new IllegalArgumentException("texture for sampler '" + sampler + "' is not sampleable");
                    }
                    if (owned.desc.format() == TextureFormat.DEPTH32) {
                        throw UnsupportedCapability.of(CapabilityGroup.DEPTH_AS_TEXTURE, api.backendId,
                                "sampling depth texture '" + sampler + "'");
                    }
                    owned.bind(unit, units);
                }
                GL20.glUniform1i(input.location(), unit);
            }
            for (var number : program.numbers) {
                number.writeNumber(values.get(number.name()));
            }
        }
    }

    private static final class GlTexture extends FrameResource implements Texture {
        private final TextureDesc desc;
        private final ConcurrentLinkedQueue<PendingUpload> pending = new ConcurrentLinkedQueue<>();
        private final boolean[] wholeUploadQueued;
        private final boolean[] initializedLevels;
        private int id;
        private boolean created;

        private GlTexture(GlRenderApi api, TextureDesc desc) {
            super(api, "texture");
            this.desc = desc;
            int levels = GlTextureUploads.physicalMaxLevel(desc) + 1;
            this.wholeUploadQueued = new boolean[levels];
            this.initializedLevels = new boolean[levels];
        }

        @Override
        public TextureDesc desc() {
            return desc;
        }

        @Override
        public synchronized void upload(ByteBuffer pixels, int level) {
            requireOpen();
            Region region = GlTextureUploads.whole(desc, level);
            enqueue(region, pixels);
            wholeUploadQueued[level] = true;
        }

        @Override
        public synchronized void uploadRegion(ByteBuffer pixels, int level, int x, int y, int width, int height) {
            requireOpen();
            Region region = GlTextureUploads.region(desc, level, x, y, width, height);
            if (!initializedLevels[level] && !wholeUploadQueued[level]) {
                throw new IllegalStateException("upload mip level " + level
                        + " before updating a region of it");
            }
            enqueue(region, pixels);
        }

        private void enqueue(Region region, ByteBuffer pixels) {
            int expected = GlTextureUploads.expectedBytes(desc, region);
            if (pixels.remaining() != expected) {
                throw new IllegalArgumentException("texture upload has " + pixels.remaining() + " bytes, expected "
                        + expected + " for " + region.width() + "x" + region.height() + " " + desc.format());
            }
            ByteBuffer copy = BufferUtils.createByteBuffer(expected);
            copy.put(pixels.duplicate()).flip();
            pending.add(new PendingUpload(region, copy));
            // A native draw or read may immediately follow this upload without another API call. Only
            // attachments in a live scope need this eager path; workers never touch GL or the scope stack.
            if (Thread.currentThread() == api.renderThread) {
                for (TargetScope s = api.activeScope; s != null; s = s.enclosing) {
                    if (this == s.target.color || this == s.target.depth) {
                        flushUploads();
                        break;
                    }
                }
            }
        }

        private void flushUploads() {
            if (pending.isEmpty()) return;
            int previousUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            TextureUnits units = new TextureUnits();
            try {
                ensureCreated(units);
            } finally {
                units.restore();
                GL13.glActiveTexture(previousUnit);
            }
        }

        private void ensureCreated(TextureUnits units) {
            if (!created || !pending.isEmpty()) allocateOrUpload(units);
        }

        private synchronized void allocateOrUpload(TextureUnits units) {
            units.rememberActive(currentUnit());
            // Null storage and CPU pointers are byte offsets if vanilla left an unpack PBO bound. The client
            // pixel-store group includes that binding and the unpack parameters; restore them even on failure.
            GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
            try {
                GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
                GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SWAP_BYTES, 0);
                if (!created) {
                    id = GL11.glGenTextures();
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
                    applySampler(desc);
                    GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat(), desc.width(), desc.height(), 0,
                            format(), type(), (ByteBuffer) null);
                    created = true;
                } else {
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
                }
                PendingUpload upload;
                while ((upload = pending.peek()) != null) {
                    Region region = upload.region();
                    ByteBuffer rows = GlTextureUploads.validatedRows(upload.pixels(), region, desc);
                    if (region.whole() && region.level() != 0 && !initializedLevels[region.level()]) {
                        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, region.level(), internalFormat(),
                                region.width(), region.height(), 0, format(), type(), rows);
                    } else {
                        // Level zero already has storage. Update rather than reallocating the image attached to
                        // a live FBO. A depth-only subimage also preserves the packed image's stencil aspect.
                        if (!region.whole() && !initializedLevels[region.level()]) {
                            throw new IllegalStateException("a texture region cannot be uploaded before mip level "
                                    + region.level());
                        }
                        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, region.level(), region.x(),
                                GlTextureUploads.glY(desc, region), region.width(), region.height(),
                                format(), type(), rows);
                    }
                    if (region.whole()) initializedLevels[region.level()] = true;
                    pending.poll();
                }
            } finally {
                GL11.glPopClientAttrib();
                if (!created && id != 0) {
                    GL11.glDeleteTextures(id);
                    id = 0;
                }
            }
        }

        private void bind(int unit, TextureUnits units) {
            units.selectForSampling(unit);
            ensureCreated(units); // allocation and pending uploads bind on the active unit, too
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            applySampler(desc);
            checkMipCompleteness();
        }

        /** A clear or a raster write initializes level zero, not every mip. Workers can now update a region. */
        private synchronized void markAttachmentWritten() {
            initializedLevels[0] = true;
        }

        /**
         * Refuses a bind whose sampler reads mip levels that have never been written.
         *
         * <p>A texture with a mip range wider than the levels it has is mipmap-incomplete in GL, and an incomplete
         * texture samples black - a missing picture with no error anywhere. The levels this texture has are known
         * here, so the mismatch is said instead.</p>
         */
        private void checkMipCompleteness() {
            int base = GlTextureUploads.sampledBaseLevel(desc);
            int max = GlTextureUploads.sampledMaxLevel(desc);
            for (int level = base; level <= max; level++) {
                if (!initializedLevels[level]) {
                    throw new IllegalStateException("this texture's sampler reads mip level " + level
                            + ", which has not been initialized by an upload or an attachment write");
                }
            }
        }

        private static int currentUnit() {
            return GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE) - GL13.GL_TEXTURE0;
        }

        private static void applySampler(TextureDesc desc) {
            SamplerDesc sampler = desc.sampler();
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                    GlTextureUploads.glMinFilter(sampler));
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER,
                    sampler.mag() == SamplerDesc.Filter.NEAREST ? GL11.GL_NEAREST : GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GlTextureUploads.glWrap(sampler.wrapS()));
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GlTextureUploads.glWrap(sampler.wrapT()));
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL,
                    GlTextureUploads.sampledBaseLevel(desc));
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL,
                    GlTextureUploads.sampledMaxLevel(desc));
        }


        private int internalFormat() {
            return switch (desc.format()) {
                case RGBA8_UNORM -> GL11.GL_RGBA8;
                case RGBA8_SRGB -> GL21.GL_SRGB8_ALPHA8;
                case RGBA16_SFLOAT -> GL30.GL_RGBA16F;
                case R8_UNORM -> GL30.GL_R8;
                case DEPTH32 -> api.packedDepth32Supported ? GL30.GL_DEPTH32F_STENCIL8 : GL14.GL_DEPTH_COMPONENT32;
            };
        }

        private int format() {
            return switch (desc.format()) {
                case RGBA8_UNORM, RGBA8_SRGB, RGBA16_SFLOAT -> GL11.GL_RGBA;
                case R8_UNORM -> GL11.GL_RED;
                case DEPTH32 -> GL11.GL_DEPTH_COMPONENT;
            };
        }

        private int type() {
            return switch (desc.format()) {
                case RGBA16_SFLOAT -> GL30.GL_HALF_FLOAT;
                case DEPTH32 -> GL11.GL_UNSIGNED_INT;
                default -> GL11.GL_UNSIGNED_BYTE;
            };
        }

        @Override
        void retire() {
            pending.clear();
            if (id != 0) GL11.glDeleteTextures(id);
            id = 0;
        }

        private record PendingUpload(Region region, ByteBuffer pixels) {}
    }

    private static final class GlTarget extends FrameResource implements Target {
        private final TargetDesc desc;
        private final GlTexture color;
        private final @Nullable GlTexture depth;
        private final Rect viewport;
        private int fbo;
        private int stencil;
        private boolean created;

        private GlTarget(GlRenderApi api, TargetDesc desc, GlTexture color, @Nullable GlTexture depth) {
            super(api, "target");
            this.desc = desc;
            this.color = color;
            this.depth = depth;
            this.viewport = new Rect(0, 0, color.desc.width(), color.desc.height());
        }

        @Override
        public TargetDesc desc() {
            return desc;
        }

        private void requireAttachmentsOpen() {
            requireOpen();
            color.requireOpen();
            if (depth != null) depth.requireOpen();
        }

        private void prepareAttachments(TextureUnits units) {
            color.ensureCreated(units);
            if (depth != null) depth.ensureCreated(units);
        }

        /** Entering an already bound target through current() has no attachment ops, but is still ordered
         * after earlier uploads (including if the next operation is a vanilla draw, not an API draw). */
        private void flushUploads() {
            color.flushUploads();
            if (depth != null) depth.flushUploads();
        }

        private void applyEncoding() {
            if (!api.framebufferSrgbSupported) return;
            if (color.desc.format() == TextureFormat.RGBA8_SRGB) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
            else GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
        }

        private void markDrawn(DrawCall call) {
            if (call.scissor() && (call.scissorBox().width() == 0 || call.scissorBox().height() == 0)) return;
            if (!ColorWriteMask.NONE.equals(call.colorWriteMask())) color.markAttachmentWritten();
            if (depth != null && call.depth().test() && call.depth().write()) depth.markAttachmentWritten();
        }

        private synchronized void ensureCreated(TextureUnits units) {
            // Storage and contents are separate: even a cached FBO must see earlier attachment uploads before ops.
            prepareAttachments(units);
            if (created) return;
            fbo = ARBFramebufferObject.glGenFramebuffers();
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, fbo);
            ARBFramebufferObject.glFramebufferTexture2D(ARBFramebufferObject.GL_FRAMEBUFFER,
                    ARBFramebufferObject.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, color.id, 0);
            try {
                if (depth != null) {
                    // Separate depth and stencil images are not a required renderable combination. Use both
                    // aspects of the same 32-bit depth image where available; never silently downgrade to D24.
                    int point = api.packedDepth32Supported ? ARBFramebufferObject.GL_DEPTH_STENCIL_ATTACHMENT
                            : ARBFramebufferObject.GL_DEPTH_ATTACHMENT;
                    ARBFramebufferObject.glFramebufferTexture2D(ARBFramebufferObject.GL_FRAMEBUFFER,
                            point, GL11.GL_TEXTURE_2D, depth.id, 0);
                }
                if (depth == null || !api.packedDepth32Supported) attachPrivateStencil();
                GL11.glDrawBuffer(ARBFramebufferObject.GL_COLOR_ATTACHMENT0);
                int status = ARBFramebufferObject.glCheckFramebufferStatus(ARBFramebufferObject.GL_FRAMEBUFFER);
                if (status != ARBFramebufferObject.GL_FRAMEBUFFER_COMPLETE) {
                    String attachments = color.desc.format() + (depth == null ? "" : " + DEPTH32") + " + stencil";
                    throw new IllegalStateException("GL framebuffer for " + attachments + " is incomplete: 0x"
                            + Integer.toHexString(status));
                }
                if (depth != null) {
                    int bits = GL11.glGetInteger(GL11.GL_DEPTH_BITS);
                    if (bits < 32) {
                        throw new IllegalStateException("GL framebuffer requested DEPTH32 but got " + bits + " depth bits");
                    }
                }
                created = true;
            } finally {
                if (!created) {
                    ARBFramebufferObject.glDeleteFramebuffers(fbo);
                    if (stencil != 0) ARBFramebufferObject.glDeleteRenderbuffers(stencil);
                    fbo = stencil = 0;
                }
            }
        }

        private void attachPrivateStencil() {
            int previous = GL11.glGetInteger(ARBFramebufferObject.GL_RENDERBUFFER_BINDING);
            stencil = ARBFramebufferObject.glGenRenderbuffers();
            try {
                ARBFramebufferObject.glBindRenderbuffer(ARBFramebufferObject.GL_RENDERBUFFER, stencil);
                ARBFramebufferObject.glRenderbufferStorage(ARBFramebufferObject.GL_RENDERBUFFER,
                        ARBFramebufferObject.GL_STENCIL_INDEX8, color.desc.width(), color.desc.height());
                ARBFramebufferObject.glFramebufferRenderbuffer(ARBFramebufferObject.GL_FRAMEBUFFER,
                        ARBFramebufferObject.GL_STENCIL_ATTACHMENT, ARBFramebufferObject.GL_RENDERBUFFER, stencil);
            } finally {
                ARBFramebufferObject.glBindRenderbuffer(ARBFramebufferObject.GL_RENDERBUFFER, previous);
            }
        }

        @Override
        void retire() {
            if (fbo != 0) ARBFramebufferObject.glDeleteFramebuffers(fbo);
            if (stencil != 0) ARBFramebufferObject.glDeleteRenderbuffers(stencil);
            fbo = stencil = 0;
        }
    }

    private static final class GlProgram {

        /** Source declarations supply the type even when the linker gives an input no location. */
        private record Input(String name, String type, int location, int nativeType, int size) {
            Input(String name, String type) { this(name, type, -1, 0, 0); }

            void writeNumber(@Nullable Object value) {
                if (value == null) {
                    zero(location, name, nativeType, size);
                    return;
                }
                switch (nativeType) {
                    case GL11.GL_INT, GL20.GL_BOOL -> GL20.glUniform1i(location, (int) value);
                    case GL11.GL_FLOAT -> GL20.glUniform1f(location, (float) value);
                    case GL20.GL_FLOAT_VEC2 -> GL20.glUniform2fv(location, (float[]) value);
                    case GL20.GL_FLOAT_VEC3 -> GL20.glUniform3fv(location, (float[]) value);
                    case GL20.GL_FLOAT_VEC4 -> GL20.glUniform4fv(location, (float[]) value);
                    case GL20.GL_FLOAT_MAT4 -> GL20.glUniformMatrix4fv(location, false, (float[]) value);
                    default -> throw new IllegalStateException("no numeric setter for '" + name + "' of type " + type);
                }
            }
        }

        private final GlRenderApi api;
        private final ProgramDesc desc;
        private final Map<String, Input> inputs = new HashMap<>();
        private final List<Input> samplers = new ArrayList<>();
        private final List<Input> numbers = new ArrayList<>();
        private int flipYLocation = -1;
        private int id;
        private boolean compiled;
        private int handles;

        private GlProgram(GlRenderApi api, ProgramDesc desc) {
            this.api = api;
            this.desc = desc;
        }

        private void ensureCompiled() {
            if (compiled) {
                return;
            }
            int vertex = 0;
            int fragment = 0;
            int program = 0;
            try {
                vertex = compile(Stage.VERTEX, desc.source(Stage.VERTEX));
                fragment = compile(Stage.FRAGMENT, desc.source(Stage.FRAGMENT));
                program = GL20.glCreateProgram();
                GL20.glAttachShader(program, vertex);
                GL20.glAttachShader(program, fragment);
                // Assign dense GL slots in layout order, skipping padding. GlMesh uses the same immutable list.
                List<VertexLayout.Attribute> attributes = desc.layout().shaderAttributes();
                for (int slot = 0; slot < attributes.size(); slot++) {
                    GL20.glBindAttribLocation(program, slot, VertexLayout.attributeName(attributes.get(slot)));
                }
                GL20.glLinkProgram(program);
                if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                    throw new IllegalStateException("GL program link failed:\n" + GL20.glGetProgramInfoLog(program));
                }
                flipYLocation = GL20.glGetUniformLocation(program, GlShaderSources.API_FLIP_Y_UNIFORM);
                GlShaderSources.declaredUniforms(desc.source(Stage.VERTEX), desc.source(Stage.FRAGMENT))
                        .forEach((name, type) -> inputs.put(name, new Input(name, type)));
                int count = GL20.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS);
                int maxName = GL20.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORM_MAX_LENGTH);
                IntBuffer uniformSize = BufferUtils.createIntBuffer(1), uniformType = BufferUtils.createIntBuffer(1);
                for (int i = 0; i < count; i++) {
                    String reflected = GL20.glGetActiveUniform(program, i, maxName, uniformSize, uniformType);
                    if (reflected.equals(GlShaderSources.API_FLIP_Y_UNIFORM)) continue; // not a caller input
                    int location = GL20.glGetUniformLocation(program, reflected);
                    if (location < 0) continue;
                    int type = uniformType.get(0), size = uniformSize.get(0);
                    boolean firstElement = reflected.endsWith("[0]");
                    String name = firstElement ? reflected.substring(0, reflected.length() - 3) : reflected;
                    Input declaration = inputs.get(name);
                    boolean array = firstElement || size > 1 || (declaration != null && declaration.type().endsWith("[]"));
                    if ((type == GL20.GL_SAMPLER_2D && array) || type == GL30.GL_SAMPLER_2D_ARRAY) {
                        throw UnsupportedCapability.of(CapabilityGroup.SAMPLER_ARRAYS, api.backendId,
                                "sampler array '" + name + "'");
                    } else if (type == GL20.GL_SAMPLER_CUBE) {
                        throw UnsupportedCapability.of(CapabilityGroup.TEXTURE_DIMENSIONS, api.backendId,
                                "cube sampler '" + name + "'");
                    }
                    // For live inputs the linked type (including after preprocessing) is authoritative.
                    Input input = new Input(name, typeName(type) + (array ? "[]" : ""), location, type, size);
                    // Reflected struct/array leaves still need their defaults, not new public setter names.
                    if (name.indexOf('.') < 0 && name.indexOf('[') < 0) inputs.put(name, input);
                    (type == GL20.GL_SAMPLER_2D ? samplers : numbers).add(input);
                }
                id = program;
                compiled = true;
            } finally {
                if (vertex != 0) {
                    GL20.glDeleteShader(vertex);
                }
                if (fragment != 0) {
                    GL20.glDeleteShader(fragment);
                }
                if (!compiled) {
                    // A retry by another handle must not see partial reflection from this failed link.
                    inputs.clear();
                    samplers.clear();
                    numbers.clear();
                    if (program != 0) GL20.glDeleteProgram(program);
                }
            }
        }

        private int compile(Stage stage, String source) {
            String normalized = GlShaderSources.normalize(stage, source, api.backendId);
            int shader = GL20.glCreateShader(stage == Stage.VERTEX ? GL20.GL_VERTEX_SHADER : GL20.GL_FRAGMENT_SHADER);
            GL20.glShaderSource(shader, normalized);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetShaderInfoLog(shader);
                GL20.glDeleteShader(shader);
                throw new IllegalStateException("GL " + stage + " shader compile failed:\n" + log);
            }
            return shader;
        }

        /** Type-check even inactive inputs. Only active inputs consume values or resources. */
        private boolean activeInput(String name, Object value) {
            Input input = inputs.get(name);
            if (input == null) throw new IllegalArgumentException("the program does not declare a uniform named '"
                    + name + "'; it declares " + inputs.keySet());
            String supplied = switch (value) {
                case TextureBinding ignored -> "sampler2D";
                case Integer ignored -> "int";
                case Float ignored -> "float";
                case float[] v -> switch (v.length) {
                    case 2 -> "vec2";
                    case 3 -> "vec3";
                    case 4 -> "vec4";
                    case 16 -> "mat4";
                    default -> throw new IllegalStateException("unexpected uniform length " + v.length);
                };
                default -> throw new IllegalStateException("unexpected uniform value " + value);
            };
            if (!input.type().equals(supplied) && !(input.type().equals("bool") && value instanceof Integer)) {
                throw new IllegalArgumentException("uniform '" + name + "' is " + input.type() + ", not " + supplied);
            }
            return input.location() >= 0;
        }

        private static String typeName(int nativeType) {
            return switch (nativeType) {
                case GL20.GL_SAMPLER_2D -> "sampler2D";
                case GL11.GL_INT -> "int";
                case GL20.GL_BOOL -> "bool";
                case GL11.GL_FLOAT -> "float";
                case GL20.GL_FLOAT_VEC2 -> "vec2";
                case GL20.GL_FLOAT_VEC3 -> "vec3";
                case GL20.GL_FLOAT_VEC4 -> "vec4";
                case GL20.GL_FLOAT_MAT4 -> "mat4";
                default -> "GL type 0x" + Integer.toHexString(nativeType);
            };
        }

        private static void zero(int location, String name, int type, int size) {
            switch (type) {
                case GL11.GL_FLOAT -> GL20.glUniform1fv(location, zeroFloats(size));
                case GL20.GL_FLOAT_VEC2 -> GL20.glUniform2fv(location, zeroFloats(2 * size));
                case GL20.GL_FLOAT_VEC3 -> GL20.glUniform3fv(location, zeroFloats(3 * size));
                case GL20.GL_FLOAT_VEC4 -> GL20.glUniform4fv(location, zeroFloats(4 * size));
                case GL11.GL_INT, GL20.GL_BOOL -> GL20.glUniform1iv(location, zeroInts(size));
                case GL20.GL_INT_VEC2, GL20.GL_BOOL_VEC2 -> GL20.glUniform2iv(location, zeroInts(2 * size));
                case GL20.GL_INT_VEC3, GL20.GL_BOOL_VEC3 -> GL20.glUniform3iv(location, zeroInts(3 * size));
                case GL20.GL_INT_VEC4, GL20.GL_BOOL_VEC4 -> GL20.glUniform4iv(location, zeroInts(4 * size));
                case GL20.GL_FLOAT_MAT2 -> GL20.glUniformMatrix2fv(location, false, zeroFloats(4 * size));
                case GL20.GL_FLOAT_MAT3 -> GL20.glUniformMatrix3fv(location, false, zeroFloats(9 * size));
                case GL20.GL_FLOAT_MAT4 -> GL20.glUniformMatrix4fv(location, false, zeroFloats(16 * size));
                default -> throw new UnsupportedOperationException("the GL render API cannot write uniform '" + name
                        + "' of type 0x" + Integer.toHexString(type));
            }
        }

        // Zero arrays are shared: GL only reads them, and a draw that leaves a uniform out should not allocate.
        private static final Map<Integer, float[]> ZERO_FLOATS = new HashMap<>();
        private static final Map<Integer, int[]> ZERO_INTS = new HashMap<>();

        private static float[] zeroFloats(int length) {
            return ZERO_FLOATS.computeIfAbsent(length, float[]::new);
        }

        private static int[] zeroInts(int length) {
            return ZERO_INTS.computeIfAbsent(length, int[]::new);
        }

        private void delete() {
            if (compiled) {
                GL20.glDeleteProgram(id);
                id = 0;
                compiled = false;
            }
        }
    }

    private static final class GlMesh extends FrameResource implements Mesh {
        private final MeshDesc desc;
        /** The latest upload, published as one value so a draw sees all of it or none of it. */
        private volatile @Nullable GlMeshData pending;
        /** What the GL buffers hold. Render thread only. */
        private @Nullable GlMeshData applied;
        private int vertexBuffer;
        private int indexBuffer;
        private boolean created;

        private GlMesh(GlRenderApi api, MeshDesc desc) {
            super(api, "mesh");
            this.desc = desc;
        }

        @Override
        public MeshDesc desc() {
            return desc;
        }

        @Override
        public synchronized void upload(ByteBuffer vertices, ByteBuffer indices) {
            requireOpen();
            // One volatile write of one immutable value: a draw on the render thread sees the whole upload or the one
            // before it, never a new count against an old buffer.
            pending = GlMeshData.of(desc, vertices, indices);
        }

        private GlMeshData version() {
            requireOpen();
            GlMeshData data = pending;
            if (data == null) throw new IllegalStateException("the mesh has not been uploaded");
            return data;
        }

        /** Materialize this submission's immutable vertex/index version into the same native buffers. */
        private void ensureUploaded(GlMeshData data) {
            if (data == applied) return;
            if (!created) {
                vertexBuffer = GL15.glGenBuffers();
                if (data.indices() != null) {
                    indexBuffer = GL15.glGenBuffers();
                }
                created = true;
            }
            // The caller has this API's vertex array bound, so the element array binding lands there and not in
            // whatever vertex array the game had bound.
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data.vertices(), GL15.GL_STATIC_DRAW);
            if (data.indices() != null) {
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, data.indices(), GL15.GL_STATIC_DRAW);
            }
            applied = data;
        }

        private boolean draw(DrawCall call, GlMeshData data) {
            int previousVao = GL11.glGetInteger(ARBVertexArrayObject.GL_VERTEX_ARRAY_BINDING);
            ARBVertexArrayObject.glBindVertexArray(api.vao);
            try {
                ensureUploaded(data);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
                if (desc.indices() != IndexType.NONE) {
                    GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
                }
                List<VertexLayout.Attribute> inputs = desc.layout().shaderAttributes();
                for (int slot = inputs.size(); slot < api.enabledVertexAttributes; slot++) {
                    GL20.glDisableVertexAttribArray(slot);
                }
                api.enabledVertexAttributes = inputs.size();
                for (int slot = 0; slot < inputs.size(); slot++) {
                    VertexLayout.Attribute attribute = inputs.get(slot);
                    GL20.glEnableVertexAttribArray(slot);
                    GL20.glVertexAttribPointer(slot, attribute.count(), attribute.type().getGlConstant(),
                            attribute.normalized(), desc.layout().stride(), (long) attribute.offset());
                }

                int mode = primitive(desc.topology());
                for (int instance = 0; instance < call.instances(); instance++) {
                    if (desc.indices() == IndexType.NONE) {
                        GL11.glDrawArrays(mode, 0, data.vertexCount());
                    } else {
                        int type = desc.indices() == IndexType.U16 ? GL11.GL_UNSIGNED_SHORT : GL11.GL_UNSIGNED_INT;
                        GL11.glDrawElements(mode, data.indexCount(), type, 0L);
                    }
                }
                return (desc.indices() == IndexType.NONE ? data.vertexCount() : data.indexCount()) > 0;
            } finally {
                ARBVertexArrayObject.glBindVertexArray(previousVao);
            }
        }

        @Override
        void retire() {
            pending = applied = null;
            if (vertexBuffer != 0) GL15.glDeleteBuffers(vertexBuffer);
            if (indexBuffer != 0) GL15.glDeleteBuffers(indexBuffer);
            vertexBuffer = indexBuffer = 0;
        }
    }

    private enum PassState { OPEN, SEALED, CONSUMED }

    private final class GlPass implements Pass {
        private final PassDesc desc;
        private final int gap;
        private final long frame;
        private final @Nullable GlTarget namedTarget;
        private @Nullable Rect viewport;
        private final List<RecordedDraw> draws;
        private @Nullable TargetScope scope;
        private PassState state = PassState.OPEN;

        private GlPass(PassDesc desc, int gap) {
            this.desc = desc;
            this.gap = gap;
            this.frame = FrameViews.frame();
            namedTarget = (GlTarget) desc.target();
            draws = gap >= 0 ? new ArrayList<>() : List.of();
            if (gap >= 0) return;
            if (namedTarget != null) {
                TargetScope targetScope = new TargetScope(namedTarget);
                targetScope.begin();
                scope = targetScope;
                try {
                    applyAttachmentOps();
                } catch (RuntimeException | Error failure) {
                    targetScope.close();
                    scope = null;
                    throw failure;
                }
            } else {
                GlTarget borrowed = currentTarget();
                if (borrowed != null) {
                    borrowed.requireAttachmentsOpen();
                    borrowed.flushUploads();
                }
            }
        }

        private GlRenderApi owner() { return GlRenderApi.this; }

        @Override
        public PassDesc desc() {
            return desc;
        }

        @Override
        public Rect viewport() {
            ensureRenderThread("reading a pass viewport");
            requireFrame(FrameViews.frame());
            if (namedTarget != null) {
                return namedTarget.viewport;
            }
            if (gap >= 0) throw new IllegalStateException("an anchored current viewport is not known until its boundary");
            // A current pass can span vanilla draws that change the native viewport. FrameView is the window,
            // and caching the first observed extent would give the wrong scissor after a later resize/rebind.
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewportQuery);
            int w = viewportQuery.get(2), h = viewportQuery.get(3);
            if (viewport == null || viewport.width() != w || viewport.height() != h) viewport = new Rect(0, 0, w, h);
            return viewport;
        }

        @Override
        public boolean hasDepth() {
            ensureRenderThread("checking a pass depth attachment");
            requireFrame(FrameViews.frame());
            if (namedTarget != null) return namedTarget.depth != null;
            // GL_DEPTH_BITS follows DRAW, even if READ differs or vanilla rebound an FBO inside this pass.
            return gap < 0 && GL11.glGetInteger(GL11.GL_DEPTH_BITS) > 0;
        }

        private void submit(DrawCall call, boolean fullscreen) {
            if (namedTarget != null) namedTarget.requireAttachmentsOpen();
            GlProgram program = glProgram(call.program());
            GlMeshData version = geometry(call, program, fullscreen);
            program.ensureCompiled(); // link at first submission to identify the inputs this draw will read
            boolean deferred = gap >= 0;
            if (call.uniforms() != null) {
                GlUniforms uniforms = glUniforms(call.uniforms()).forDraw(program, deferred);
                if (deferred) call = call.withUniforms(uniforms);
            }
            if (deferred) {
                draws.add(new RecordedDraw(call, program, version));
                return;
            }
            GlTarget bound = currentTarget();
            if (namedTarget == null && bound != null) bound.requireAttachmentsOpen();
            if (namedTarget != null && bound != namedTarget) {
                // Vanilla temporarily rebound a native framebuffer. An explicit pass still names its own target;
                // borrow it for this draw only, without repeating the pass's clear or disturbing vanilla's FBO.
                TargetScope temporary = new TargetScope(namedTarget);
                temporary.begin();
                try {
                    executeDraw(call, program, version, namedTarget, true);
                } finally {
                    temporary.close();
                }
            } else {
                executeDraw(call, program, version, bound, namedTarget != null);
            }
        }

        private void requireFrame(long current) {
            if (current != frame) {
                throw new IllegalStateException("the pass belongs to frame " + frame + ", not frame " + current);
            }
            if (state != PassState.OPEN || (gap >= 0 && cursor.hasFired(gap))) {
                throw new IllegalStateException("the pass is closed or its boundary has been reached");
            }
            if (gap < 0 && openPasses.peek() != this) {
                throw new IllegalStateException("only the innermost ordinary pass may draw");
            }
        }

        private void execute() {
            if (state == PassState.CONSUMED) return;
            state = PassState.CONSUMED; // open or sealed: the boundary takes the recording exactly once
            if (namedTarget != null) {
                TargetScope targetScope = new TargetScope(namedTarget);
                targetScope.begin();
                try {
                    applyAttachmentOps(); // even an empty pass can have observable attachment ops
                    playDraws(namedTarget);
                } finally {
                    targetScope.close();
                }
            } else {
                GlTarget borrowed = currentTarget(); // at the boundary, not while recording
                if (borrowed != null) borrowed.flushUploads();
                playDraws(borrowed);
            }
        }

        private void playDraws(@Nullable GlTarget destination) {
            for (RecordedDraw draw : draws) {
                executeDraw(draw.call(), draw.program(), draw.version(), destination, namedTarget != null);
            }
        }

        /** Backend-only abandonment/retirement; public close never cancels an accepted recording. */
        private void discard() {
            state = PassState.CONSUMED;
            draws.clear();
        }

        private void applyAttachmentOps() {
            // KEEP has no state or initialization effect. Scope clear state just around glClear, not around
            // the caller's entire pass (vanilla caches its own masks, texture bindings and enable bits).
            for (AttachmentOp op : desc.ops()) {
                if (op.content() != Content.CLEAR) continue;
                GL11.glPushAttrib(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_STENCIL_BUFFER_BIT
                        | GL11.GL_SCISSOR_BIT);
                int silenced = 0;
                try {
                    silenced = silenceExternalState(); // rasterizer discard drops a clear as silently as a draw
                    GL11.glDisable(GL11.GL_SCISSOR_TEST);
                    float[] value = op.clearValue();
                    if (op.target() == namedTarget.depth) {
                        GL11.glDepthMask(true);
                        GL11.glStencilMask(-1);
                        GL11.glClearDepth(value[0]);
                        GL11.glClearStencil(0);
                        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_STENCIL_BUFFER_BIT);
                    } else {
                        GL11.glColorMask(true, true, true, true);
                        GL11.glClearColor(value[0], value[1], value[2], value[3]);
                        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                    }
                    ((GlTexture) op.target()).markAttachmentWritten();
                } finally {
                    restoreExternalState(silenced);
                    GL11.glPopAttrib();
                }
            }
        }

        @Override
        public void close() {
            ensureRenderThread("closing a pass");
            if (state != PassState.OPEN) return;
            if (gap >= 0) {
                state = PassState.SEALED;
                return;
            }
            if (openPasses.peek() != this) {
                throw new IllegalStateException("ordinary passes must close in reverse opening order");
            }
            openPasses.pop();
            state = PassState.CONSUMED;
            if (scope != null) {
                scope.close();
                scope = null;
            }
        }

        private record RecordedDraw(DrawCall call, GlProgram program, @Nullable GlMeshData version) {}

    }

    private final class TargetScope {
        private final GlTarget target;
        private final @Nullable TargetScope enclosing;
        private int previousReadFbo;
        private int previousDrawFbo;
        private int x, y, width, height;
        private boolean previousSrgb;
        private boolean entered;

        private TargetScope(GlTarget target) {
            this.target = target;
            this.enclosing = activeScope;
        }

        private void begin() {
            previousReadFbo = GL11.glGetInteger(ARBFramebufferObject.GL_READ_FRAMEBUFFER_BINDING);
            previousDrawFbo = GL11.glGetInteger(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER_BINDING);
            int previousActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            previousSrgb = framebufferSrgbSupported && GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewportQuery);
            x = viewportQuery.get(0); y = viewportQuery.get(1);
            width = viewportQuery.get(2); height = viewportQuery.get(3);
            entered = true;
            try {
                TextureUnits units = new TextureUnits();
                try {
                    target.ensureCreated(units);
                } finally {
                    // Do not leave an attachment texture bound across intervening vanilla draws.
                    units.restore();
                    GL13.glActiveTexture(previousActiveTexture);
                }
                ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, target.fbo);
                target.applyEncoding();
                GL11.glViewport(0, 0, target.color.desc.width(), target.color.desc.height());
                activeScope = this;
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void close() {
            if (!entered) return;
            activeScope = enclosing;
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_READ_FRAMEBUFFER, previousReadFbo);
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER, previousDrawFbo);
            GL11.glViewport(x, y, width, height);
            if (framebufferSrgbSupported) {
                if (previousSrgb) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
                else GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
            }
            entered = false;
        }
    }
}
