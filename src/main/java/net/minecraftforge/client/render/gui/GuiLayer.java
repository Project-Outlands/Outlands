package net.minecraftforge.client.render.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.vertex.VertexLayout;
import net.minecraftforge.client.resource.ResourceReloadVersion;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/**
 * Entry point for the portable GUI second layer.
 *
 * <p>The layer owns the shared program and image caches. Each {@link #begin(int, int)} call creates an independent
 * draw scope, so one screen, tooltip or world label does not interfere with another.</p>
 *
 * <p>Screens normally share one layer through {@link #shared()}; {@link #create()} is for the rare caller that needs
 * one of its own and is willing to close it.</p>
 */
public final class GuiLayer implements IResourceManagerReloadListener, AutoCloseable {
    private final RenderApi api;
    private final VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION_TEX_COLOR);
    private final Program program;
    private final Map<ResourceLocation, GuiImage> vanillaImages = new HashMap<>();
    private final GuiCounters counters = new GuiCounters();
    private GuiImage white;
    private GuiText text;
    private GuiSpatial spatial;
    private ResourceReloadVersion reloads;
    private boolean closed;

    private static GuiLayer shared;

    GuiLayer(RenderApi api) {
        this.api = api;
        this.program = api.program(programDesc(layout));
    }

    /**
     * Creates an isolated layer on the installed backend. Only {@code CORE} is required.
     *
     * <p>The caller owns it and must {@link #close()} it. Almost every mod wants {@link #shared()} instead: a layer
     * holds no per-screen state. Create, use and close GUI layers on the render thread.</p>
     */
    public static GuiLayer create() {
        if (!RenderApis.isInstalled()) throw UnsupportedCapability.noBackend("the GUI layer");
        RenderApi api = RenderApi.get();
        api.caps().require(CapabilityGroup.CORE, "the GUI layer");
        return createRegistered(api);
    }

    /**
     * The layer every screen should use: one per installed backend, shared by every mod.
     *
     * <p>{@link #begin(int, int)} scopes are independent, so sharing costs no isolation. The layer is created on
     * first use, replaced when the installed backend changes or when the previous one was closed, and a screen never
     * has to close it.</p>
     */
    public static GuiLayer shared() {
        if (!RenderApis.isInstalled()) throw UnsupportedCapability.noBackend("the GUI layer");
        RenderApi api = RenderApi.get();
        api.caps().require(CapabilityGroup.CORE, "the GUI layer");
        synchronized (GuiLayer.class) {
            GuiLayer layer = shared;
            if (layer == null || layer.closed || layer.api != api) {
                if (layer != null) layer.close();
                shared = layer = createRegistered(api);
            }
            return layer;
        }
    }

    /** Engine shutdown hook. Release the shared layer while its backend can still retire resources. */
    public static synchronized void closeShared(RenderApi api) {
        if (shared != null && shared.api == api) shared.close();
    }

    /** Safe to query during mod preInit. */
    public static boolean isAvailable() {
        if (!RenderApis.isInstalled()) return false;
        return RenderApi.get().caps().supports(CapabilityGroup.CORE);
    }

    /** Starts one logical GUI draw scope. */
    public GuiFrame begin(int guiWidth, int guiHeight) {
        ensureOpen();
        if (guiWidth <= 0 || guiHeight <= 0) throw new IllegalArgumentException("GUI dimensions must be positive");
        return new GuiFrame(this, guiWidth, guiHeight);
    }

    /**
     * The layer's vanilla-font text cache: per-string meshes, dropped when the font's layout version moves.
     * Requires {@code VANILLA_TEXTURES} for the vanilla atlases.
     */
    public GuiText text() {
        ensureOpen();
        synchronized (this) {
            if (text == null) text = new GuiText(this);
            return text;
        }
    }

    /** A retained quad block the caller owns and has to close; see {@link GuiQuadBlock}. */
    public GuiQuadBlock quadBlock() {
        ensureOpen();
        return new GuiQuadBlock(this);
    }

    /** World-space drawing with the same canvas; see {@link GuiSpatial}. */
    public GuiSpatial spatial() {
        ensureOpen();
        synchronized (this) {
            if (spatial == null) spatial = new GuiSpatial(this);
            return spatial;
        }
    }

    /** A caller-owned picture-in-picture target without depth. For 3D item icons use {@link #offscreenWithDepth}. */
    public GuiOffscreen offscreen(int width, int height) {
        ensureOpen();
        return new GuiOffscreen(this, width, height, false);
    }

    /**
     * A caller-owned picture-in-picture target with a {@link TextureFormat#DEPTH32} attachment. Only the colour
     * image is sampled; this does not require {@link CapabilityGroup#DEPTH_AS_TEXTURE}. A backend that cannot
     * render this combination may reject it at creation or on the first {@link GuiOffscreen#begin}.
     */
    public GuiOffscreen offscreenWithDepth(int width, int height) {
        ensureOpen();
        return new GuiOffscreen(this, width, height, true);
    }

    /** What the layer has done so far: cache behaviour, block rebuilds and what is still open. */
    public GuiDiagnostics diagnostics() {
        ensureOpen();
        return new GuiDiagnostics(counters.textHits, counters.textMisses, counters.textEvictions,
                counters.textEntries, counters.missingGlyphs, counters.blockBuilds, counters.blockQuads,
                counters.openBlocks, counters.openOffscreens);
    }

    GuiCounters counters() {
        return counters;
    }

    /**
     * A layer-owned view that follows resource reloads until this layer closes. Both the image and its texture
     * handle may be used in retained quad blocks; do not close the layer's handle. To own a separate view use
     * {@link RenderApi#importTexture(ResourceLocation)}. Requires {@code VANILLA_TEXTURES}.
     */
    public GuiImage vanilla(ResourceLocation location) {
        ensureOpen();
        api.caps().require(CapabilityGroup.VANILLA_TEXTURES, "GUI vanilla image " + location);
        synchronized (vanillaImages) {
            return vanillaImages.computeIfAbsent(location, ignored -> GuiImage.borrowed(api.importTexture(location)));
        }
    }

    /** Creates an API-owned image. The caller uploads pixels and closes the image when finished. */
    public GuiImage owned(int width, int height) {
        ensureOpen();
        return GuiImage.owned(api.texture(TextureDesc.of(width, height, TextureFormat.RGBA8_UNORM)));
    }

    /** The shared 1x1 white image used for solid and gradient rectangles. */
    public GuiImage white() {
        ensureOpen();
        synchronized (this) {
            if (white == null) {
                Texture texture = api.texture(TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM));
                ByteBuffer pixels = ByteBuffer.allocateDirect(4);
                pixels.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).flip();
                texture.upload(pixels, 0);
                white = GuiImage.shared(texture);
            }
            return white;
        }
    }

    Program program() {
        return program;
    }

    public VertexLayout layout() {
        return layout;
    }

    public MeshDesc meshDesc() {
        return new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES);
    }

    public RenderApi api() {
        return api;
    }

    @Override
    public synchronized void onResourceManagerReload(IResourceManager manager) {
        // Text geometry depends on font metrics. In contrast, vanilla image handles follow the manager and
        // must stay usable by caller-owned GuiQuadBlocks that may not be rebuilt just because a pack changed.
        if (!closed && text != null) text.onResourceManagerReload();
    }

    /**
     * Releases this layer's program, text cache, white image and borrowed texture handles.
     *
     * <p>Vanilla images remain owned by the texture manager. Images created through {@link #owned(int, int)}
     * remain caller-owned. Do not depend on the identity of handles cached by this layer or another.</p>
     */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        synchronized (GuiLayer.class) {
            if (shared == this) shared = null;
        }
        if (reloads != null) reloads.removeListener(this);
        synchronized (vanillaImages) {
            for (GuiImage image : vanillaImages.values()) image.texture().close();
            vanillaImages.clear();
        }
        synchronized (this) {
            if (white != null) {
                white.texture().close();
                white = null;
            }
            if (text != null) {
                text.close();
                text = null;
            }
        }
        program.close();
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("GuiLayer is closed");
    }

    private static GuiLayer createRegistered(RenderApi api) {
        GuiLayer layer = new GuiLayer(api);
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.getResourceManager() != null) {
                layer.reloads = ResourceReloadVersion.track(mc.getResourceManager());
                layer.reloads.addListener(layer);
            }
            return layer;
        } catch (RuntimeException | Error failure) {
            layer.close();
            throw failure;
        }
    }

    private static ProgramDesc programDesc(VertexLayout layout) {
        EnumMap<Stage, String> sources = new EnumMap<>(Stage.class);
        sources.put(Stage.VERTEX, """
                #version 150
                in vec3 position;
                in vec2 uv0;
                in vec4 color;
                uniform mat4 uViewProj;
                uniform mat4 uModel;
                out vec2 vUv;
                out vec4 vColor;
                void main() {
                  gl_Position = uViewProj * uModel * vec4(position, 1.0);
                  vUv = uv0;
                  vColor = color;
                }
                """);
        sources.put(Stage.FRAGMENT, """
                #version 150
                in vec2 vUv;
                in vec4 vColor;
                uniform sampler2D image;
                uniform vec3 uTint;
                uniform float uAlpha;
                uniform int uPremultiplied;
                out vec4 fragColor;
                void main() {
                  vec4 texel = texture(image, vUv);
                  float fade = vColor.a * uAlpha;
                  vec3 color = texel.rgb * vColor.rgb * uTint;
                  // A premultiplied texel already carries its alpha in its colour; a fade scales both together.
                  fragColor = uPremultiplied != 0 ? vec4(color * fade, texel.a * fade) : vec4(color, texel.a * fade);
                }
                """);
        return new ProgramDesc(sources, layout);
    }
}
