package net.minecraftforge.client.render.gl;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureManager;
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
import net.minecraftforge.client.render.stage.FrameBoundaries;
import net.minecraftforge.client.render.stage.RenderStages;
import net.minecraftforge.client.render.vertex.FrameViews;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBDrawBuffers;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.ARBVertexArrayObject;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
    private long enabledVertexAttributes;
    private final IntBuffer viewportQuery = BufferUtils.createIntBuffer(4);
    private final Map<ProgramKey, GlProgram> programs = new ConcurrentHashMap<>();
    private final ItemRenderApi itemRender = new GlItemRenderApi(this);
    private final ConcurrentLinkedQueue<Runnable> deletions = new ConcurrentLinkedQueue<>();
    private final Map<Integer, List<GlPass>> anchored = new HashMap<>();
    private final Set<GlPass> openPasses = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final FrameBoundaries.Cursor cursor = new FrameBoundaries.Cursor();
    private boolean anchorsFlushed;
    private final Map<VertexLayout, GlMesh> fullscreenMeshes = new HashMap<>();
    private final Map<ResourceLocation, GlTexture> importedTextures = new HashMap<>();
    private @Nullable GlTexture whiteTexture;
    private boolean closed;

    public GlRenderApi() {
        ContextCapabilities gl = GLContext.getCapabilities();
        if (!gl.OpenGL30 && !gl.GL_ARB_vertex_array_object) {
            throw new UnsupportedOperationException("the GL render API requires OpenGL 3.0 or ARB_vertex_array_object");
        }
        vao = ARBVertexArrayObject.glGenVertexArrays();
        int maxTextureSize = GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
        FloatBuffer lineWidthRange = BufferUtils.createFloatBuffer(2);
        GL11.glGetFloatv(GL12.GL_ALIASED_LINE_WIDTH_RANGE, lineWidthRange);
        float maxLineWidth = Math.max(1.0F, lineWidthRange.get(1));
        EnumSet<CapabilityGroup> groups = EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES);
        if (maxLineWidth > 1.0F) {
            groups.add(CapabilityGroup.LINE_WIDTH);
        }
        caps = Caps.of(backendId, groups, 1, maxTextureSize, 0, maxLineWidth);
        RenderStages.listener(this);
        LOGGER.info("GL render API: {} (max texture {}, max line width {})", caps.groups(), maxTextureSize,
                maxLineWidth);
    }

    public static boolean isSupported() {
        ContextCapabilities gl = GLContext.getCapabilities();
        return gl.OpenGL30 || gl.GL_ARB_vertex_array_object;
    }

    @Override
    public Caps caps() {
        return caps;
    }

    @Override
    public FrameView frameView() {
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
        if (desc.format() == TextureFormat.RGBA8_SRGB && !supportsSrgb()) {
            throw new UnsupportedOperationException("this GL context cannot encode sRGB textures");
        }
        if (desc.format() == TextureFormat.R8_UNORM && !supportsR8()) {
            throw new UnsupportedOperationException("this GL context cannot create single-channel R8 textures");
        }
        if (desc.width() > caps.maxTextureSize() || desc.height() > caps.maxTextureSize()) {
            throw new IllegalArgumentException("texture size " + desc.width() + "x" + desc.height()
                    + " exceeds the GL backend limit " + caps.maxTextureSize());
        }
        GlTextureUploads.validateSampler(desc);
        return new GlTexture(this, desc);
    }

    @Override
    public Texture importTexture(ResourceLocation location) {
        ensureRenderThread("importing a vanilla texture");
        ensureOpen();
        if (location == null) {
            throw new IllegalArgumentException("the imported texture location is null");
        }
        return importedTextures.computeIfAbsent(location, ignored -> new GlTexture(this, location));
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
            throw new IllegalArgumentException("the GL render API does not support depth-only targets");
        }
        GlTexture color = glTexture(desc.colors().getFirst(), "colour attachment");
        if (color.desc().format() == TextureFormat.DEPTH32) {
            throw new IllegalArgumentException("a depth texture cannot be a colour attachment");
        }
        GlTexture depth = desc.depth() == null ? null : glTexture(desc.depth(), "depth attachment");
        if (depth != null && depth.desc().format() != TextureFormat.DEPTH32) {
            throw new IllegalArgumentException("a GL depth attachment must use DEPTH32, not " + depth.desc().format());
        }
        if (depth != null && (depth.desc().width() != color.desc().width()
                || depth.desc().height() != color.desc().height())) {
            throw new IllegalArgumentException("colour and depth attachments must have the same size");
        }
        if (color.imported || (depth != null && depth.imported)) {
            throw new IllegalArgumentException("imported vanilla textures cannot be render targets");
        }
        return new GlTarget(this, desc, color, depth);
    }

    @Override
    public ItemRenderApi itemRender() {
        return itemRender;
    }

    @Override
    public Program program(ProgramDesc desc) {
        ensureOpen();
        ProgramKey key = new ProgramKey(desc.sources(), desc.layout());
        GlProgram program = programs.get(key);
        if (program == null) {
            program = programs.computeIfAbsent(key, ignored -> new GlProgram(this, desc));
        }
        if (program.closed) {
            programs.remove(key, program);
            return new GlProgram(this, desc);
        }
        return program;
    }

    @Override
    public Compute compute(ComputeDesc desc) {
        throw UnsupportedCapability.of(CapabilityGroup.COMPUTE, backendId, "a compute program");
    }

    @Override
    public Mesh mesh(MeshDesc desc) {
        ensureOpen();
        return new GlMesh(this, desc);
    }

    @Override
    public Storage storage(StorageDesc desc) {
        throw UnsupportedCapability.of(CapabilityGroup.STORAGE_BUFFERS, backendId, "a storage buffer");
    }

    @Override
    public Pass pass(PassDesc desc) {
        ensureRenderThread("creating a pass");
        ensureOpen();
        if (desc.target() != null && !(desc.target() instanceof GlTarget)) {
            throw new IllegalArgumentException("the pass target must be from the GL render API");
        }
        if (desc.anchor() == null) {
            GlPass pass = new GlPass(this, desc, -1);
            openPasses.add(pass);
            return pass;
        }
        int gap = FrameBoundaries.gapOf(desc.anchor());
        if (cursor.hasFired(gap)) {
            throw new IllegalStateException("the anchor '" + desc.anchor() + "' has already been passed this frame;"
                    + " use a current pass for work that starts here");
        }
        GlPass pass = new GlPass(this, desc, gap);
        anchored.computeIfAbsent(gap, ignored -> new ArrayList<>()).add(pass);
        return pass;
    }

    @Override
    public Uniforms uniforms() {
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
        glPass.requireFrame(FrameViews.current().frame());
        if (glPass.anchored) {
            glPass.record(call, false);
        } else {
            executeDraw(call, false, glPass.desc.target() == null);
        }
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
        glPass.requireFrame(FrameViews.current().frame());
        if (glPass.anchored) {
            glPass.record(call, true);
        } else {
            executeDraw(call, true, glPass.desc.target() == null);
        }
    }

    @Override
    public void changed(int stage) {
        if (stage == RenderStages.UNKNOWN) {
            return;
        }
        for (int gap : cursor.advance(stage)) {
            executeAnchored(gap);
        }
    }

    /**
     * Flushes every anchored pass into the game's current framebuffer before Minecraft copies it to the window.
     *
     * <p>This is deliberately separate from {@link #endFrame()}: content drawn after the framebuffer blit would be
     * visible on screen but absent from vanilla's {@code ScreenShotHelper}, which reads the Minecraft framebuffer
     * texture.</p>
     */
    public void beforePresent() {
        if (closed || anchorsFlushed) {
            return;
        }
        try {
            for (int gap : cursor.finish()) {
                executeAnchored(gap);
            }
            anchorsFlushed = true;
        } catch (RuntimeException | Error failure) {
            anchorsFlushed = false;
            throw failure;
        }
    }

    /**
     * Retires resources whose owners closed them and resets frame state.
     *
     * <p>Called from {@code Display.swapBuffers()}, including the splash renderer's thread before the normal client
     * render loop starts. If no earlier {@link #beforePresent()} hook ran, anchors are flushed here as a fallback.</p>
     */
    public void endFrame() {
        if (closed) {
            return;
        }
        try {
            beforePresent();
            for (GlPass pass : List.copyOf(openPasses)) {
                pass.close();
            }
        } finally {
            anchored.clear();
            runDeletions();
            cursor.reset();
            anchorsFlushed = false;
        }
    }

    /** Releases the API and all GPU resources still alive. Called while the GL context exists. */
    public void close() {
        if (closed) {
            return;
        }
        for (GlPass pass : List.copyOf(openPasses)) {
            pass.close();
        }
        for (List<GlPass> passes : anchored.values()) {
            for (GlPass pass : passes) {
                pass.close();
            }
        }
        anchored.clear();
        for (GlProgram program : programs.values()) {
            program.close();
        }
        programs.clear();
        for (GlMesh mesh : fullscreenMeshes.values()) {
            mesh.close();
        }
        fullscreenMeshes.clear();
        importedTextures.values().forEach(GlTexture::close);
        importedTextures.clear();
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
        closed = true;
    }

    private void executeAnchored(int gap) {
        List<GlPass> passes = anchored.remove(gap);
        if (passes == null) {
            return;
        }
        for (GlPass pass : passes) {
            pass.execute();
        }
    }

    private void executeDraw(DrawCall call, boolean fullscreen, boolean flipY) {
        if (closed) {
            throw new IllegalStateException("the GL render API is closed");
        }
        GlProgram program = glProgram(call.program());
        GlMesh mesh;
        if (fullscreen) {
            mesh = fullscreenMeshes.computeIfAbsent(program.desc().layout(), layout -> {
                GlMesh generated = new GlMesh(this,
                        new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES));
                generated.upload(fullscreenVertices(layout), null);
                return generated;
            });
        } else {
            mesh = glMesh(call.mesh());
            if (!mesh.desc().layout().equals(program.desc().layout())) {
                throw new IllegalArgumentException("the mesh and program declare different vertex layouts");
            }
        }

        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int previousArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int previousElementBuffer = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        float previousLineWidth = GL11.glGetFloat(GL11.GL_LINE_WIDTH);
        GL11.glPushAttrib(ALL_ATTRIB_BITS);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            program.ensureCompiled();
            GL20.glUseProgram(program.id);
            if (program.flipYLocation >= 0) {
                GL20.glUniform1i(program.flipYLocation, flipY ? 1 : 0);
            }
            applyState(call, flipY);
            if (call.uniforms() instanceof GlUniforms uniforms) {
                uniforms.apply(program, this);
            }
            mesh.draw(call);
        } finally {
            GL20.glUseProgram(previousProgram);
            GL13.glActiveTexture(previousActiveTexture);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousArrayBuffer);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, previousElementBuffer);
            GL11.glPopClientAttrib();
            GL11.glPopAttrib();
            GL11.glLineWidth(previousLineWidth);
        }
    }

    private void applyState(DrawCall call, boolean flipY) {
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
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

        if (call.cull() == Cull.NONE) {
            GL11.glDisable(GL11.GL_CULL_FACE);
        } else {
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glFrontFace(GL11.GL_CW);
            GL11.glCullFace(call.cull() == Cull.FRONT ? GL11.GL_FRONT : GL11.GL_BACK);
        }

        if (call.scissor()) {
            Rect box = call.scissorBox();
            int y = box.y();
            if (flipY) {
                GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewportQuery);
                y = viewportQuery.get(3) - box.y() - box.height();
            }
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(box.x(), y, box.width(), box.height());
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
                throw new UnsupportedOperationException("the current render target has no stencil attachment");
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

    private static boolean supportsSrgb() {
        ContextCapabilities caps = GLContext.getCapabilities();
        return caps.OpenGL30 || caps.GL_EXT_texture_sRGB;
    }

    private static boolean supportsR8() {
        ContextCapabilities caps = GLContext.getCapabilities();
        return caps.OpenGL30 || caps.GL_ARB_texture_rg;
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

    private static GlTexture glTexture(Texture texture, String what) {
        if (texture instanceof GlTexture gl) {
            return gl;
        }
        throw new IllegalArgumentException(what + " must be a texture from the GL render API");
    }

    private static GlProgram glProgram(Program program) {
        if (program instanceof GlProgram gl) {
            return gl;
        }
        throw new IllegalArgumentException("the program must be from the GL render API");
    }

    private static GlMesh glMesh(Mesh mesh) {
        if (mesh instanceof GlMesh gl) {
            return gl;
        }
        throw new IllegalArgumentException("the mesh must be from the GL render API");
    }

    private static GlPass glPass(Pass pass) {
        if (pass instanceof GlPass gl) {
            return gl;
        }
        throw new IllegalArgumentException("the pass must be from the GL render API");
    }

    private void ensureOpen() {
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
            for (VertexLayout.Attribute attribute : layout.attributesArray()) {
                int at = vertex * stride + attribute.offset();
                if (!attribute.isAttribute()) {
                    continue;
                }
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

    private record ProgramKey(Map<Stage, String> sources, VertexLayout layout) {}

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

        GlUniforms copy() {
            GlUniforms copy = new GlUniforms();
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof float[] array) {
                    value = array.clone();
                }
                copy.values.put(entry.getKey(), value);
            }
            return copy;
        }

        void apply(GlProgram program, GlRenderApi api) {
            int unit = 0;
            for (String sampler : program.samplers) {
                int location = program.uniform(sampler);
                if (location < 0) {
                    continue;
                }
                Object value = values.get(sampler);
                GlTexture texture;
                if (value instanceof TextureBinding binding) {
                    texture = glTexture(binding.texture(), "sampler " + sampler);
                    if (texture.desc().format() == TextureFormat.DEPTH32
                            && !api.caps.supports(CapabilityGroup.DEPTH_AS_TEXTURE)) {
                        throw UnsupportedCapability.of(CapabilityGroup.DEPTH_AS_TEXTURE, api.backendId,
                                "sampling depth texture '" + sampler + "'");
                    }
                    if (binding.sampler() != null) {
                        throw UnsupportedCapability.of(CapabilityGroup.SEPARATE_SAMPLER, api.backendId,
                                "sampler object '" + sampler + "'");
                    }
                } else {
                    texture = api.whiteTexture();
                }
                texture.bind(unit);
                GL20.glUniform1i(location, unit);
                unit++;
            }

            for (Map.Entry<String, Object> entry : values.entrySet()) {
                if (entry.getValue() instanceof TextureBinding) {
                    continue;
                }
                int location = program.uniform(entry.getKey());
                if (location < 0) {
                    continue;
                }
                Object value = entry.getValue();
                if (value instanceof float[] array) {
                    switch (array.length) {
                        case 2 -> GL20.glUniform2fv(location, array);
                        case 3 -> GL20.glUniform3fv(location, array);
                        case 4 -> GL20.glUniform4fv(location, array);
                        case 16 -> GL20.glUniformMatrix4fv(location, false, array);
                        default -> throw new IllegalArgumentException("uniform '" + entry.getKey() + "' has "
                                + array.length + " floats");
                    }
                } else if (value instanceof Float number) {
                    GL20.glUniform1f(location, number);
                } else if (value instanceof Integer number) {
                    GL20.glUniform1i(location, number);
                } else {
                    throw new IllegalArgumentException("unsupported uniform value for '" + entry.getKey() + "'");
                }
            }
        }
    }

    private static final class GlTexture implements Texture {
        private final GlRenderApi api;
        private volatile TextureDesc desc;
        private final @Nullable ResourceLocation location;
        private final boolean imported;
        private final ConcurrentLinkedQueue<PendingUpload> pending = new ConcurrentLinkedQueue<>();
        private final boolean[] wholeUploadQueued;
        private final boolean[] initializedLevels;
        private int id;
        private boolean created;
        private volatile boolean closed;

        private GlTexture(GlRenderApi api, TextureDesc desc) {
            this(api, desc, null, false);
        }

        private GlTexture(GlRenderApi api, ResourceLocation location) {
            this(api, describeImported(location), location, true);
        }

        private GlTexture(GlRenderApi api, TextureDesc desc, @Nullable ResourceLocation location, boolean imported) {
            this.api = api;
            this.desc = desc;
            this.location = location;
            this.imported = imported;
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
            rejectImportedUpload();
            if (closed) {
                throw new IllegalStateException("the texture is closed");
            }
            Region region = GlTextureUploads.whole(desc, level);
            enqueue(region, pixels);
            wholeUploadQueued[level] = true;
        }

        @Override
        public synchronized void uploadRegion(ByteBuffer pixels, int level, int x, int y, int width, int height) {
            rejectImportedUpload();
            if (closed) {
                throw new IllegalStateException("the texture is closed");
            }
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
        }

        private void ensureCreated() {
            if (closed) {
                throw new IllegalStateException("the texture is closed");
            }
            if (imported) {
                throw new IllegalStateException("imported vanilla textures cannot be render targets");
            }
            if (created) {
                applyPending();
                return;
            }
            id = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            applySampler(desc);
            int alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            try {
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat(), desc.width(), desc.height(), 0,
                        format(), type(), (ByteBuffer) null);
            } finally {
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
            }
            created = true;
            applyPending();
        }

        private synchronized void applyPending() {
            if (pending.isEmpty()) {
                return;
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            int alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            try {
                PendingUpload upload;
                while ((upload = pending.peek()) != null) {
                    Region region = upload.region();
                    ByteBuffer rows = GlTextureUploads.validatedRows(upload.pixels(), region, desc);
                    if (region.whole()) {
                        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, region.level(), internalFormat(),
                                region.width(), region.height(), 0, format(), type(), rows);
                        initializedLevels[region.level()] = true;
                    } else {
                        if (!initializedLevels[region.level()]) {
                            throw new IllegalStateException("a texture region cannot be uploaded before mip level "
                                    + region.level());
                        }
                        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, region.level(), region.x(),
                                GlTextureUploads.glY(desc, region), region.width(), region.height(),
                                format(), type(), rows);
                    }
                    pending.poll();
                }
            } finally {
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
            }
        }

        private void bind(int unit) {
            if (closed) {
                throw new IllegalStateException("the texture is closed");
            }
            if (imported) {
                ResourceLocation location = this.location;
                if (location == null) {
                    throw new IllegalStateException("an imported texture has no resource location");
                }
                id = resolveTextureId(location);
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
                desc = describeBoundTexture(id);
                return;
            }
            ensureCreated();
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            applySampler(desc);
        }

        private void rejectImportedUpload() {
            if (imported) {
                throw new UnsupportedOperationException("imported vanilla textures are read-only");
            }
        }

        private static TextureDesc describeImported(ResourceLocation location) {
            int id = resolveTextureId(location);
            int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            try {
                return describeBoundTexture(id);
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            }
        }

        private static int resolveTextureId(ResourceLocation location) {
            TextureManager manager = Minecraft.getMinecraft().getTextureManager();
            ITextureObject texture = manager.getTexture(location);
            if (texture == null) {
                texture = new SimpleTexture(location);
                if (!manager.loadTexture(location, texture)) {
                    throw new IllegalArgumentException("could not load the vanilla texture: " + location);
                }
            } else if (texture.getGlTextureId() == 0) {
                if (!manager.loadTexture(location, texture)) {
                    throw new IllegalArgumentException("could not load the vanilla texture: " + location);
                }
            }
            int id = texture.getGlTextureId();
            if (id == 0) {
                throw new IllegalArgumentException("the vanilla texture has no GL id: " + location);
            }
            return id;
        }

        private static TextureDesc describeBoundTexture(int id) {
            int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0) {
                throw new IllegalStateException("the vanilla texture has no level-zero image: " + id);
            }
            int internal = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
            return new TextureDesc(width, height, 1, 1, Dimensions.D2, importedFormat(internal), true,
                    importedSampler(width, height));
        }

        private static TextureFormat importedFormat(int internal) {
            return switch (internal) {
                case GL21.GL_SRGB8_ALPHA8 -> TextureFormat.RGBA8_SRGB;
                case GL30.GL_R8 -> TextureFormat.R8_UNORM;
                case GL14.GL_DEPTH_COMPONENT32, GL14.GL_DEPTH_COMPONENT24, GL11.GL_DEPTH_COMPONENT ->
                        TextureFormat.DEPTH32;
                default -> TextureFormat.RGBA8_UNORM;
            };
        }

        private static SamplerDesc importedSampler(int width, int height) {
            int min = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER);
            int mag = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER);
            int wrapS = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S);
            int wrapT = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T);
            SamplerDesc.Filter minFilter = switch (min) {
                case GL11.GL_NEAREST, GL11.GL_NEAREST_MIPMAP_NEAREST, GL11.GL_NEAREST_MIPMAP_LINEAR ->
                        SamplerDesc.Filter.NEAREST;
                default -> SamplerDesc.Filter.LINEAR;
            };
            SamplerDesc.Filter magFilter = mag == GL11.GL_NEAREST
                    ? SamplerDesc.Filter.NEAREST : SamplerDesc.Filter.LINEAR;
            SamplerDesc.MipRange mips = switch (min) {
                case GL11.GL_NEAREST_MIPMAP_NEAREST, GL11.GL_LINEAR_MIPMAP_NEAREST,
                        GL11.GL_NEAREST_MIPMAP_LINEAR, GL11.GL_LINEAR_MIPMAP_LINEAR -> {
                    int physicalMax = GlTextureUploads.physicalMaxLevel(width, height);
                    int base = Math.max(0, Math.min(physicalMax,
                            GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL)));
                    int max = Math.max(base, Math.min(physicalMax,
                            GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL)));
                    yield new SamplerDesc.MipRange(base, max);
                }
                default -> null;
            };
            return new SamplerDesc(minFilter, magFilter, importedWrap(wrapS), importedWrap(wrapT), mips);
        }

        private static SamplerDesc.Wrap importedWrap(int wrap) {
            return switch (wrap) {
                case GL11.GL_REPEAT -> SamplerDesc.Wrap.REPEAT;
                case GL14.GL_MIRRORED_REPEAT -> SamplerDesc.Wrap.MIRRORED_REPEAT;
                default -> SamplerDesc.Wrap.CLAMP;
            };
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
                case RGBA8_UNORM -> GL11.GL_RGBA;
                case RGBA8_SRGB -> GL21.GL_SRGB8_ALPHA8;
                case RGBA16_SFLOAT -> GL30.GL_RGBA16F;
                case R8_UNORM -> GL30.GL_R8;
                case DEPTH32 -> GL14.GL_DEPTH_COMPONENT32;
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
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            pending.clear();
            int texture = id;
            if (created) {
                api.deleteLater(() -> GL11.glDeleteTextures(texture));
            }
        }

        private record PendingUpload(Region region, ByteBuffer pixels) {}
    }

    private static final class GlTarget implements Target {
        private final GlRenderApi api;
        private final TargetDesc desc;
        private final GlTexture color;
        private final @Nullable GlTexture depth;
        private int fbo;
        private int stencil;
        private boolean created;
        private boolean closed;

        private GlTarget(GlRenderApi api, TargetDesc desc, GlTexture color, @Nullable GlTexture depth) {
            this.api = api;
            this.desc = desc;
            this.color = color;
            this.depth = depth;
        }

        @Override
        public TargetDesc desc() {
            return desc;
        }

        private void ensureCreated() {
            if (closed) {
                throw new IllegalStateException("the target is closed");
            }
            if (created) {
                return;
            }
            color.ensureCreated();
            if (depth != null) {
                depth.ensureCreated();
            }
            fbo = ARBFramebufferObject.glGenFramebuffers();
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, fbo);
            ARBFramebufferObject.glFramebufferTexture2D(ARBFramebufferObject.GL_FRAMEBUFFER,
                    ARBFramebufferObject.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, color.id, 0);
            if (depth != null) {
                ARBFramebufferObject.glFramebufferTexture2D(ARBFramebufferObject.GL_FRAMEBUFFER,
                        ARBFramebufferObject.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depth.id, 0);
            }
            int previousRenderbuffer = GL11.glGetInteger(ARBFramebufferObject.GL_RENDERBUFFER_BINDING);
            int stencil = ARBFramebufferObject.glGenRenderbuffers();
            try {
                ARBFramebufferObject.glBindRenderbuffer(ARBFramebufferObject.GL_RENDERBUFFER, stencil);
                ARBFramebufferObject.glRenderbufferStorage(ARBFramebufferObject.GL_RENDERBUFFER,
                        ARBFramebufferObject.GL_STENCIL_INDEX8, color.desc.width(), color.desc.height());
                ARBFramebufferObject.glFramebufferRenderbuffer(ARBFramebufferObject.GL_FRAMEBUFFER,
                        ARBFramebufferObject.GL_STENCIL_ATTACHMENT, ARBFramebufferObject.GL_RENDERBUFFER, stencil);
            } finally {
                ARBFramebufferObject.glBindRenderbuffer(ARBFramebufferObject.GL_RENDERBUFFER, previousRenderbuffer);
            }
            ARBDrawBuffers.glDrawBuffersARB(new int[] {ARBFramebufferObject.GL_COLOR_ATTACHMENT0});
            int status = ARBFramebufferObject.glCheckFramebufferStatus(ARBFramebufferObject.GL_FRAMEBUFFER);
            if (status != ARBFramebufferObject.GL_FRAMEBUFFER_COMPLETE) {
                int framebuffer = fbo;
                ARBFramebufferObject.glDeleteFramebuffers(framebuffer);
                ARBFramebufferObject.glDeleteRenderbuffers(stencil);
                created = false;
                throw new IllegalStateException("GL framebuffer is incomplete: 0x" + Integer.toHexString(status));
            }
            this.stencil = stencil;
            created = true;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            int framebuffer = fbo;
            int stencil = this.stencil;
            if (created) {
                api.deleteLater(() -> {
                    ARBFramebufferObject.glDeleteFramebuffers(framebuffer);
                    if (stencil != 0) {
                        ARBFramebufferObject.glDeleteRenderbuffers(stencil);
                    }
                });
            }
        }
    }

    private static final class GlProgram implements Program {
        private final GlRenderApi api;
        private final ProgramDesc desc;
        private final Map<String, Integer> uniforms = new HashMap<>();
        private final List<String> samplers = new ArrayList<>();
        private int flipYLocation = -1;
        private int id;
        private boolean compiled;
        private boolean closed;

        private GlProgram(GlRenderApi api, ProgramDesc desc) {
            this.api = api;
            this.desc = desc;
        }

        @Override
        public ProgramDesc desc() {
            return desc;
        }

        private void ensureCompiled() {
            if (closed) {
                throw new IllegalStateException("the program is closed");
            }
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
                for (VertexLayout.Attribute attribute : desc.layout().attributesArray()) {
                    if (attribute.isAttribute()) {
                        GL20.glBindAttribLocation(program, VertexLayout.glAttributeLocation(attribute),
                                VertexLayout.attributeName(attribute));
                    }
                }
                GL20.glLinkProgram(program);
                if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                    throw new IllegalStateException("GL program link failed:\n" + GL20.glGetProgramInfoLog(program));
                }
                flipYLocation = GL20.glGetUniformLocation(program, GlShaderSources.API_FLIP_Y_UNIFORM);
                int count = GL20.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS);
                for (int i = 0; i < count; i++) {
                    IntBuffer uniformSize = BufferUtils.createIntBuffer(1);
                    IntBuffer uniformType = BufferUtils.createIntBuffer(1);
                    String name = GL20.glGetActiveUniform(program, i, 256, uniformSize, uniformType);
                    int type = uniformType.get(0);
                    if (type == GL20.GL_SAMPLER_2D) {
                        samplers.add(name);
                    } else if (type == GL20.GL_SAMPLER_CUBE) {
                        throw new UnsupportedOperationException("the GL render API does not support cube samplers yet");
                    } else if (type == GL30.GL_SAMPLER_2D_ARRAY) {
                        throw UnsupportedCapability.of(CapabilityGroup.SAMPLER_ARRAYS, api.backendId,
                                "sampler array '" + name + "'");
                    }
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
                if (!compiled && program != 0) {
                    GL20.glDeleteProgram(program);
                }
            }
        }

        private static int compile(Stage stage, String source) {
            int shader = GL20.glCreateShader(stage == Stage.VERTEX ? GL20.GL_VERTEX_SHADER : GL20.GL_FRAGMENT_SHADER);
            GL20.glShaderSource(shader, GlShaderSources.normalize(stage, source));
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetShaderInfoLog(shader);
                GL20.glDeleteShader(shader);
                throw new IllegalStateException("GL " + stage + " shader compile failed:\n" + log);
            }
            return shader;
        }

        private int uniform(String name) {
            Integer location = uniforms.get(name);
            if (location == null) {
                location = GL20.glGetUniformLocation(id, name);
                uniforms.put(name, location);
            }
            return location;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            int program = id;
            if (compiled) {
                api.deleteLater(() -> GL20.glDeleteProgram(program));
            }
        }
    }

    private static final class GlMesh implements Mesh {
        private final GlRenderApi api;
        private final MeshDesc desc;
        private volatile @Nullable ByteBuffer vertices;
        private volatile @Nullable ByteBuffer indices;
        private int vertexBuffer;
        private int indexBuffer;
        private int vertexCount;
        private int indexCount;
        private boolean created;
        private boolean closed;

        private GlMesh(GlRenderApi api, MeshDesc desc) {
            this.api = api;
            this.desc = desc;
        }

        @Override
        public MeshDesc desc() {
            return desc;
        }

        @Override
        public void upload(ByteBuffer vertices, ByteBuffer indices) {
            if (closed) {
                throw new IllegalStateException("the mesh is closed");
            }
            if (vertices.remaining() % desc.layout().stride() != 0) {
                throw new IllegalArgumentException("vertex data is not a whole number of vertices");
            }
            if ((indices == null) != (desc.indices() == IndexType.NONE)) {
                throw new IllegalArgumentException("the index buffer does not match the mesh's index type");
            }
            if (indices != null && indices.remaining() % desc.indexSize() != 0) {
                throw new IllegalArgumentException("index data is not a whole number of indices");
            }
            this.vertices = copy(vertices);
            this.indices = indices == null ? null : copy(indices);
            vertexCount = vertices.remaining() / desc.layout().stride();
            indexCount = indices == null ? 0 : indices.remaining() / desc.indexSize();
        }

        private void ensureCreated() {
            if (closed) {
                throw new IllegalStateException("the mesh is closed");
            }
            ByteBuffer vertexData = vertices;
            if (vertexData == null) {
                throw new IllegalStateException("the mesh has not been uploaded");
            }
            if (created) {
                return;
            }
            vertexBuffer = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertexData, GL15.GL_STATIC_DRAW);
            if (indices != null) {
                indexBuffer = GL15.glGenBuffers();
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indices, GL15.GL_STATIC_DRAW);
            }
            created = true;
        }

        private void draw(DrawCall call) {
            ensureCreated();
            int previousVao = GL11.glGetInteger(ARBVertexArrayObject.GL_VERTEX_ARRAY_BINDING);
            ARBVertexArrayObject.glBindVertexArray(api.vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
            if (desc.indices() != IndexType.NONE) {
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
            }
            try {
                long attributeMask = desc.layout().glAttributeMask();
                long staleAttributes = api.enabledVertexAttributes & ~attributeMask;
                while (staleAttributes != 0) {
                    int location = Long.numberOfTrailingZeros(staleAttributes);
                    GL20.glDisableVertexAttribArray(location);
                    staleAttributes &= staleAttributes - 1;
                }
                api.enabledVertexAttributes = attributeMask;
                for (VertexLayout.Attribute attribute : desc.layout().attributesArray()) {
                    if (!attribute.isAttribute()) {
                        continue;
                    }
                    int size = attribute.count();
                    int type = attribute.type().getGlConstant();
                    int stride = desc.layout().stride();
                    long offset = attribute.offset();
                    int location = VertexLayout.glAttributeLocation(attribute);
                    GL20.glEnableVertexAttribArray(location);
                    GL20.glVertexAttribPointer(location, size, type, attribute.normalized(), stride, offset);
                }

                int mode = primitive(desc.topology());
                for (int instance = 0; instance < call.instances(); instance++) {
                    if (desc.indices() == IndexType.NONE) {
                        GL11.glDrawArrays(mode, 0, vertexCount);
                    } else {
                        int type = desc.indices() == IndexType.U16 ? GL11.GL_UNSIGNED_SHORT : GL11.GL_UNSIGNED_INT;
                        GL11.glDrawElements(mode, indexCount, type, 0L);
                    }
                }
            } finally {
                ARBVertexArrayObject.glBindVertexArray(previousVao);
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            int vertex = vertexBuffer;
            int index = indexBuffer;
            if (created) {
                api.deleteLater(() -> {
                    GL15.glDeleteBuffers(vertex);
                    if (index != 0) {
                        GL15.glDeleteBuffers(index);
                    }
                });
            }
        }

        private static ByteBuffer copy(ByteBuffer source) {
            ByteBuffer copy = BufferUtils.createByteBuffer(source.remaining());
            copy.put(source.duplicate()).flip();
            return copy;
        }
    }

    private final class GlPass implements Pass {
        private final GlRenderApi api;
        private final PassDesc desc;
        private final boolean anchored;
        private final int gap;
        private final long frame;
        private final List<RecordedDraw> draws = new ArrayList<>();
        private @Nullable TargetScope scope;
        private boolean closed;

        private GlPass(GlRenderApi api, PassDesc desc, int gap) {
            this.api = api;
            this.desc = desc;
            this.anchored = gap >= 0;
            this.gap = gap;
            this.frame = FrameViews.current().frame();
            if (!anchored && desc.target() != null) {
                TargetScope targetScope = new TargetScope((GlTarget) desc.target());
                targetScope.begin();
                scope = targetScope;
                try {
                    applyAttachmentOps();
                } catch (RuntimeException | Error failure) {
                    targetScope.close();
                    scope = null;
                    throw failure;
                }
            }
        }

        @Override
        public PassDesc desc() {
            return desc;
        }

        private void requireFrame(long current) {
            if (closed) {
                throw new IllegalStateException("the pass is closed");
            }
            if (current != frame) {
                throw new IllegalStateException("the pass belongs to frame " + frame + ", not frame " + current);
            }
        }

        private void record(DrawCall call, boolean fullscreen) {
            if (closed) {
                throw new IllegalStateException("the pass is closed");
            }
            GlUniforms snapshot = call.uniforms() instanceof GlUniforms uniforms ? uniforms.copy() : new GlUniforms();
            DrawCall frozen = new DrawCall(call.program(), snapshot, call.mesh(), call.blend(), call.depth(),
                    call.cull(), call.instances(), call.scissor(), call.scissorBox(), call.stencil(), call.bias(),
                    call.lineWidth(), call.colorWriteMask());
            draws.add(new RecordedDraw(frozen, fullscreen));
        }

        private void execute() {
            if (desc.target() != null) {
                TargetScope targetScope = new TargetScope((GlTarget) desc.target());
                try {
                    targetScope.begin();
                    applyAttachmentOps();
                    for (RecordedDraw draw : draws) {
                        api.executeDraw(draw.call(), draw.fullscreen(), false);
                    }
                } finally {
                    targetScope.close();
                }
            } else {
                for (RecordedDraw draw : draws) {
                    api.executeDraw(draw.call(), draw.fullscreen(), true);
                }
            }
            draws.clear();
        }

        private void applyAttachmentOps() {
            for (AttachmentOp op : desc.ops()) {
                if (op.content() != Content.CLEAR) {
                    continue;
                }
                float[] value = op.clearValue();
                if (op.target() instanceof GlTexture texture
                        && texture.desc.format() == TextureFormat.DEPTH32) {
                    GL11.glClearDepth(value[0]);
                    GL11.glClearStencil(0);
                    int mask = GL11.GL_DEPTH_BUFFER_BIT;
                    if (GL11.glGetInteger(GL11.GL_STENCIL_BITS) != 0) {
                        mask |= GL11.GL_STENCIL_BUFFER_BIT;
                    }
                    GL11.glClear(mask);
                } else {
                    GL11.glClearColor(value[0], value[1], value[2], value[3]);
                    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                }
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (scope != null) {
                scope.close();
                scope = null;
            }
            api.openPasses.remove(this);
        }

        private record RecordedDraw(DrawCall call, boolean fullscreen) {}

        private final class TargetScope {
            private final GlTarget target;
            private int previousFbo;
            private boolean previousSrgb;
            private final IntBuffer previousViewport = BufferUtils.createIntBuffer(4);
            private boolean pushed;

            private TargetScope(GlTarget target) {
                this.target = target;
            }

            private void begin() {
                previousFbo = GL11.glGetInteger(ARBFramebufferObject.GL_FRAMEBUFFER_BINDING);
                previousSrgb = supportsSrgb() && GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
                GL11.glGetIntegerv(GL11.GL_VIEWPORT, previousViewport);
                GL11.glPushAttrib(ALL_ATTRIB_BITS);
                pushed = true;
                try {
                    target.ensureCreated();
                    GL11.glDisable(GL11.GL_SCISSOR_TEST);
                    ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, target.fbo);
                    if (supportsSrgb()) {
                        if (target.color.desc.format() == TextureFormat.RGBA8_SRGB) {
                            GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
                        } else {
                            GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                        }
                    }
                    GL11.glViewport(0, 0, target.color.desc.width(), target.color.desc.height());
                } catch (RuntimeException | Error failure) {
                    close();
                    throw failure;
                }
            }

            private void close() {
                if (!pushed) {
                    return;
                }
                ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, previousFbo);
                if (supportsSrgb()) {
                    if (previousSrgb) {
                        GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
                    } else {
                        GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                    }
                }
                GL11.glViewport(previousViewport.get(0), previousViewport.get(1),
                        previousViewport.get(2), previousViewport.get(3));
                GL11.glPopAttrib();
                pushed = false;
            }
        }
    }
}
