package net.minecraftforge.client.render.gl;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.gui.GuiFrame;
import net.minecraftforge.client.render.gui.GuiImage;
import net.minecraftforge.client.render.gui.GuiLayer;
import net.minecraftforge.client.model.BakedModelWrapper;
import net.minecraftforge.client.render.gui.GuiOffscreen;
import net.minecraftforge.client.render.testing.ItemRenderFixture;
import net.minecraftforge.client.render.vertex.ClipSpaces;
import net.minecraftforge.client.render.vertex.FrameViews;
import net.minecraftforge.client.render.vertex.VertexLayout;
import net.minecraftforge.common.ForgeEarlyConfig;
import org.apache.commons.lang3.tuple.Pair;
import org.joml.Matrix4f;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.DisplayMode;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.NVPrimitiveRestart;
import top.outlands.foundation.boot.MainThreadExecutor;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;

import static org.lwjgl.opengl.ARBFramebufferObject.GL_DRAW_FRAMEBUFFER;
import static org.lwjgl.opengl.ARBFramebufferObject.GL_DRAW_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.ARBFramebufferObject.GL_FRAMEBUFFER_UNSUPPORTED;
import static org.lwjgl.opengl.ARBFramebufferObject.GL_READ_FRAMEBUFFER;
import static org.lwjgl.opengl.ARBFramebufferObject.glBindFramebuffer;
import static org.lwjgl.opengl.ARBSamplerObjects.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE;
import static org.lwjgl.opengl.GL13.GL_CLAMP_TO_BORDER;
import static org.lwjgl.opengl.GL13.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13.glActiveTexture;

/** Opt-in real-driver tests. Run with :outlands:glPixelChecks, not the ordinary unit test task. */
public final class GlPixelChecks {
    private static final int SIZE = 32;
    private static final int BLACK = 0x000000, WHITE = 0xFFFFFF;
    private static final String PASSTHROUGH = "#version 150\nin vec3 position;\nvoid main() { gl_Position = vec4(position, 1.0); }";

    public static void main(String[] args) throws Exception {
        String profile = args.length == 0 ? "4.6" : args[0];
        if (args.length > 1 || !(profile.equals("4.6") || profile.equals("2.1"))) {
            throw new IllegalArgumentException("Expected a GL compatibility version: 2.1 or 4.6");
        }
        // SDL creates the window on the first thread. Propagate failures on the render thread to Gradle.
        FutureTask<Void> checks = new FutureTask<>(() -> {
            run(profile);
            return null;
        });
        MainThreadExecutor.start("gl-pixel-checks", checks);
        checks.get();
    }

    private static void run(String profile) throws Exception {
        boolean legacy = profile.equals("2.1");
        ForgeEarlyConfig.openglVersionMajor = legacy ? 2 : 4;
        ForgeEarlyConfig.openglVersionMinor = legacy ? 1 : 6;
        ForgeEarlyConfig.openglCompatProfile = true;
        Display.setDisplayMode(new DisplayMode(SIZE, SIZE));
        Display.create();
        try {
            String version = glGetString(GL_VERSION);
            System.out.println("GL pixel checks: " + version + " / " + glGetString(GL_RENDERER));
            if (version == null || !version.startsWith(profile) || GL.getCapabilities().forwardCompatible) {
                throw new AssertionError("Expected a " + profile + " compatibility context, got " + version);
            }
            glViewport(0, 0, SIZE, SIZE);
            FrameViews.beginFrame(SIZE, SIZE);
            RenderApi api = RenderApi.get();
            var gl = GL.getCapabilities();
            boolean nativeSamplers = gl.OpenGL33 || gl.GL_ARB_sampler_objects;
            System.out.println("GL sampler objects: core=" + gl.OpenGL33 + ", ARB=" + gl.GL_ARB_sampler_objects);
            List<String> failures = new ArrayList<>();
            if (api.caps().supports(CapabilityGroup.SEPARATE_SAMPLER)) failures.add("unexpected separate sampler API");
            try (Texture color = api.texture(TextureDesc.of(SIZE, SIZE, TextureFormat.RGBA8_UNORM));
                 Target target = api.target(TargetDesc.color(color))) {
                for (PassDesc desc : List.of(PassDesc.current(), PassDesc.clearing(target, color, 0, 0, 0, 1, null))) {
                    try (Pass pass = api.pass(desc)) {
                        winding(api, pass, failures);
                        frontFacing(api, pass, failures);
                        twoSamplers(api, pass, failures);
                        samplerIsolation(api, pass, nativeSamplers, failures);
                    }
                }
            }
            silencing((GlRenderApi) api, failures);
            FrameViews.beginFrame(SIZE, SIZE); // the replays above crossed the boundary
            uniformBindings((GlRenderApi) api);
            FrameViews.beginFrame(SIZE, SIZE);
            if (api.frameView().partialTicks() != 0.0f) throw new AssertionError("interpolation before client startup");
            try (var item = new ItemRenderFixture()) {
                FrameInterpolationTest.checkClock(item, () -> api.frameView().partialTicks());
                itemDepth((GlRenderApi) api, item);
            }
            imageMips();
            offscreenBlend();
            int error = glGetError();
            if (error != GL_NO_ERROR) failures.add("GL error 0x" + Integer.toHexString(error));
            if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
            System.out.println("PASS front-face pixels: fullscreen and model on window and named target");
            System.out.println("PASS gl_FrontFacing without culling: the same face on window and named target");
            System.out.println("PASS two-sampler pixels and native bindings: first upload and reupload on both targets");
            System.out.println("PASS primitive restart and rasterizer discard: draws, clears and deferred replays");
            System.out.println("PASS uniform declarations, inactive bindings and sealed replay");
            System.out.println("PASS pause-aware frame interpolation and live legacy timer");
            System.out.println("PASS GUI item depth and colour-only fallback");
            System.out.println("PASS GUI item perspective: depth, built-in refusal and per-draw matrices");
            System.out.println("PASS GUI item tint: a cached mesh follows the color handler");
            System.out.println("PASS GUI image mips: a mipmapped picture draws at every scale");
            System.out.println("PASS GUI offscreen compositing: premultiplied image, plain and faded");
            System.out.println(nativeSamplers ? "PASS external sampler isolation and restoration on both targets"
                    : "PASS texture defaults without sampler objects on both targets");
        } finally {
            Display.destroy();
        }
    }

    private static void itemDepth(GlRenderApi api, ItemRenderFixture item) {
        try (var layer = GuiLayer.create(); var flat = layer.offscreen(SIZE, SIZE)) {
            var white = new DynamicTexture(1, 1);
            white.getTextureData()[0] = -1;
            white.updateDynamicTexture();
            item.textures.loadTexture(TextureMap.LOCATION_BLOCKS_TEXTURE, white);
            // Near red first, then far green. Without depth testing, submission order wins and we see green.
            var near = item.quad(0, 0.75f, 0xFF0000FF);
            var far = item.quad(0, 0.25f, 0xFF00FF00);
            var solid = item.model(true, near, far);
            itemTint(item, layer);
            item.register(solid);
            clear();
            glClearDepth(1);
            glClear(GL_DEPTH_BUFFER_BIT);
            try (var window = layer.begin(16, 16)) {
                expectIcon("window", window.canvas().item(item.stack, 0, 0, 1), true, 0xFF0000);
            }
            clear();
            try (var color = flat.begin(16, 16)) {
                expectIcon("colour only", color.canvas().item(item.stack, 0, 0, 1), false, BLACK);
                try (var borrowed = layer.begin(16, 16)) {
                    expectIcon("borrowed colour", borrowed.canvas().item(item.stack, 0, 0, 1), false, BLACK);
                }
                expectIcon("implicit current", api.itemRender().drawGui(item.stack, 16, 16, 0, 0, 1, null), false, BLACK);
            }
            if (rgb(SIZE / 2) != BLACK) throw new AssertionError("declined item touched the window");
            int windowFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            try (var depth = layer.offscreenWithDepth(SIZE, SIZE)) {
                depthTarget(api, layer, item, flat, depth);
                itemPerspective(item, layer, flat, depth);
            }
            if (glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != windowFbo) throw new AssertionError("lost window target");
            item.register(solid);
            try (Pass anchored = api.pass(PassDesc.current().at("before:present"))) {
                if (api.itemRender().drawGui(anchored, item.stack, 16, 16, 0, 0, 1, null)) {
                    throw new AssertionError("an anchored current pass cannot guarantee depth at replay");
                }
                item.register(item.model(false, far));
                if (!api.itemRender().drawGui(anchored, item.stack, 16, 16, 0, 0, 1, null)) {
                    throw new AssertionError("declined an anchored 2D icon");
                }
            }
            try (var color = flat.begin(16, 16)) {
                api.beforePresent();
                if (rgb(SIZE / 2) != 0x00FF00) throw new AssertionError("anchored 2D icon not drawn");
                clear();
                expectIcon("flat 2D", color.canvas().item(item.stack, 0, 0, 1), true, 0x00FF00);
            }
        }
    }

    private static void depthTarget(GlRenderApi api, GuiLayer layer, ItemRenderFixture item,
                                    GuiOffscreen flat, GuiOffscreen depth) {
        GuiFrame first;
        try {
            first = depth.begin(16, 16);
        } catch (IllegalStateException unsupported) {
            // GL 2.1 without packed D32F/S8 may reject separate D32 + S8. No silent fallback to D24.
            if (!depthTargetRefused(unsupported)) throw unsupported;
            System.out.println("GUI item target explicitly refused: " + unsupported.getMessage());
            return;
        }
        PassDesc named;
        try (first) {
            if (glGetInteger(GL_DEPTH_BITS) != 32) throw new AssertionError("expected DEPTH32");
            named = first.pass().desc();
            expectIcon("DEPTH32", first.canvas().item(item.stack, 0, 0, 1), true, 0xFF0000);
            clear();
            try (var borrowed = layer.begin(16, 16)) {
                expectIcon("borrowed depth", borrowed.canvas().item(item.stack, 0, 0, 1), true, 0xFF0000);
            }
            clear(); // sampling red below must depend on replay, not this draw
        }
        // Record from a colour-only scope. A named pass uses its own attachments, not those bound now.
        try (var color = flat.begin(16, 16); Pass pass = api.pass(named.at("before:present"))) {
            if (!api.itemRender().drawGui(pass, item.stack, 16, 16, 0, 0, 1, null)) {
                throw new AssertionError("declined a named anchored pass with depth");
            }
            if (rgb(SIZE / 2) != BLACK) throw new AssertionError("anchored icon drawn early");
        }
        api.beforePresent();
        FrameViews.beginFrame(SIZE, SIZE);
        try (var window = layer.begin(16, 16)) {
            window.canvas().quad(depth.image(), 0, 0, 16, 16, 0, 0, 1, 1);
        }
        if (rgb(SIZE / 2) != 0xFF0000) throw new AssertionError("could not sample the 3D icon");

        // The far face alone must pass after begin clears the previous near value, even with writes masked.
        item.register(item.model(true, item.quad(0, 0.25f, 0xFF00FF00)));
        glDepthMask(false);
        try (var second = depth.begin(16, 16)) {
            expectIcon("second begin", second.canvas().item(item.stack, 0, 0, 1), true, 0x00FF00);
            int deepFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            try (var color = flat.begin(16, 16); var borrowed = layer.begin(16, 16)) {
                // Legacy code may rebind DRAW alone inside an open current pass. READ still has no depth.
                int colorFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, deepFbo);
                clear();
                boolean accepted = borrowed.canvas().item(item.stack, 0, 0, 1);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, colorFbo);
                glBindFramebuffer(GL_READ_FRAMEBUFFER, deepFbo);
                if (!accepted || rgb(SIZE / 2) != 0x00FF00) throw new AssertionError("did not use rebound DRAW depth");
                if (borrowed.canvas().item(item.stack, 0, 0, 1)) throw new AssertionError("used READ depth for DRAW");
                glBindFramebuffer(GL_READ_FRAMEBUFFER, colorFbo);
                if (rgb(SIZE / 2) != BLACK) throw new AssertionError("declined icon modified the colour target");
            }
        } finally {
            glDepthMask(true);
        }
    }

    /** A model that answers every perspective with another model and a translation along x. */
    private static final class Perspective extends BakedModelWrapper<IBakedModel> {
        private final IBakedModel answer;
        private float x;

        Perspective(IBakedModel inner, IBakedModel answer) {
            super(inner);
            this.answer = answer;
        }

        @Override
        public Pair<? extends IBakedModel, javax.vecmath.Matrix4f> handlePerspective(
                ItemCameraTransforms.TransformType type) {
            javax.vecmath.Matrix4f matrix = new javax.vecmath.Matrix4f();
            matrix.setIdentity();
            matrix.m03 = x;
            return Pair.of(answer, matrix);
        }
    }

    /** Whether an offscreen depth scope was refused for exactly the reason a 2.1 context without packed depth may. */
    private static boolean depthTargetRefused(IllegalStateException unsupported) {
        var gl = GL.getCapabilities();
        return !(gl.OpenGL30 || gl.GL_ARB_depth_buffer_float) && unsupported.getMessage().contains("DEPTH32")
                && unsupported.getMessage().contains("0x" + Integer.toHexString(GL_FRAMEBUFFER_UNSUPPORTED));
    }

    /**
     * The model a perspective answers with decides depth and built-in refusal, and its matrix belongs to one draw:
     * a cached mesh must not keep the matrix an earlier draw asked for.
     */
    private static void itemPerspective(ItemRenderFixture item, GuiLayer layer, GuiOffscreen flat, GuiOffscreen depth) {
        var red = item.quad(0, 0.75f, 0xFF0000FF);
        var green = item.quad(0, 0.25f, 0xFF00FF00);
        IBakedModel solid = item.model(true, red, green);
        item.register(new Perspective(item.model(false, red), solid));
        clear();
        glClearDepth(1);
        glClear(GL_DEPTH_BUFFER_BIT);
        try (var window = layer.begin(16, 16)) {
            expectIcon("perspective 3D window", window.canvas().item(item.stack, 0, 0, 1), true, 0xFF0000);
        }
        clear();
        try (var color = flat.begin(16, 16)) {
            expectIcon("perspective 3D colour only", color.canvas().item(item.stack, 0, 0, 1), false, BLACK);
        }
        try (var deep = depth.begin(16, 16)) {
            expectIcon("perspective 3D DEPTH32", deep.canvas().item(item.stack, 0, 0, 1), true, 0xFF0000);
        } catch (IllegalStateException unsupported) {
            if (!depthTargetRefused(unsupported)) throw unsupported;
            System.out.println("GUI item target explicitly refused: " + unsupported.getMessage());
        }
        item.register(new Perspective(solid, item.model(false, green)));
        clear();
        try (var color = flat.begin(16, 16)) {
            expectIcon("perspective 2D colour only", color.canvas().item(item.stack, 0, 0, 1), true, 0x00FF00);
        }
        item.register(new Perspective(item.model(false, red), new BakedModelWrapper<>(item.model(false, red)) {
            @Override public boolean isBuiltInRenderer() { return true; }
        }));
        clear();
        try (var window = layer.begin(16, 16)) {
            expectIcon("perspective built-in", window.canvas().item(item.stack, 0, 0, 1), false, BLACK);
        }
        Perspective moving = new Perspective(item.model(false, red), item.model(false, red));
        item.register(moving);
        clear();
        try (var window = layer.begin(16, 16)) {
            window.canvas().item(item.stack, 0, 0, 1);
        }
        int centre = rgb(SIZE / 2);
        moving.x = 0.75f; // three quarters of an icon to the right, with the mesh of the first draw still cached
        clear();
        try (var window = layer.begin(16, 16)) {
            window.canvas().item(item.stack, 0, 0, 1);
        }
        int vacated = rgb(SIZE / 2), arrived = rgb(SIZE - 4);
        System.out.printf("GUI item perspective matrix: centre RGB=%06x, then vacated RGB=%06x and shifted RGB=%06x%n",
                centre, vacated, arrived);
        if (centre != 0xFF0000 || vacated != BLACK || arrived != 0xFF0000) {
            throw new AssertionError("a cached item mesh kept the perspective matrix of an earlier draw");
        }
    }

    /** A color handler may read anything a stack carries; a cached mesh must not freeze the answer it was built from. */
    private static void itemTint(ItemRenderFixture item, GuiLayer layer) {
        Minecraft.getMinecraft().getItemColors().registerItemColorHandler(
                (stack, index) -> stack.getCount() == 1 ? 0xFF0000 : 0x00FF00, Items.STICK);
        BakedQuad tinted = new BakedQuad(item.quad(0, 0.5f, 0xFFFFFFFF).getVertexData(), 0, EnumFacing.SOUTH,
                item.model(false).getParticleTexture(), false, DefaultVertexFormats.ITEM);
        item.register(item.model(false, tinted));
        ItemStack two = item.stack.copy();
        two.setCount(2);
        int[] seen = new int[3];
        for (int draw = 0; draw < seen.length; draw++) {
            clear();
            try (var window = layer.begin(16, 16)) {
                window.canvas().item(draw == 1 ? two : item.stack, 0, 0, 1);
            }
            seen[draw] = rgb(SIZE / 2);
        }
        System.out.printf("GUI item tint by stack count: RGB=%06x, %06x, %06x%n", seen[0], seen[1], seen[2]);
        if (seen[0] != 0xFF0000 || seen[1] != 0x00FF00 || seen[2] != 0xFF0000) {
            throw new AssertionError("a cached item mesh froze the color handler's answer");
        }
    }

    private static void expectIcon(String where, boolean accepted, boolean expected, int color) {
        int actual = rgb(SIZE / 2);
        System.out.printf("GUI item %s: depth=%d accepted=%s RGB=%06x%n",
                where, glGetInteger(GL_DEPTH_BITS), accepted, actual);
        if (accepted != expected || actual != color) {
            throw new AssertionError("%s: expected accepted=%s RGB=%06x, got accepted=%s RGB=%06x"
                    .formatted(where, expected, color, accepted, actual));
        }
    }

    /** One state another renderer can leave on that drops a whole draw without an error. */
    private record Silencer(String label, int bit, boolean clientState, int index, Mesh mesh) {}

    private static void setEnabled(Silencer s, boolean on) {
        if (s.clientState) {
            if (on) glEnableClientState(s.bit); else glDisableClientState(s.bit);
        } else if (on) {
            glEnable(s.bit);
        } else {
            glDisable(s.bit);
        }
    }

    private static boolean isEnabled(Silencer s) {
        return glIsEnabled(s.bit); // LWJGL 3 has no glIsEnabledClientState; Mesa reports the NV enable here
    }

    private static ByteBuffer indices(int... values) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(values.length * 2).order(ByteOrder.nativeOrder());
        for (int value : values) buffer.putShort((short) value);
        return buffer.flip();
    }

    /**
     * Primitive restart and rasterizer discard another renderer left on must not silence an API draw, a clear or a
     * deferred replay - and must still be on, with the same restart index, when the API is done with them.
     */
    private static void silencing(GlRenderApi api, List<String> failures) {
        var gl = GL.getCapabilities();
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION);
        String fragment = "#version 150\nout vec4 fragColor;\nvoid main() { fragColor = vec4(1.0); }";
        String sampled = "#version 150\nuniform sampler2D image;\nout vec4 fragColor;\n"
                + "void main() { fragColor = texture(image, vec2(0.5)); }";
        try (Program program = api.program(new ProgramDesc(Map.of(Stage.VERTEX, PASSTHROUGH, Stage.FRAGMENT, fragment), layout));
             Program reader = api.program(new ProgramDesc(Map.of(Stage.VERTEX, PASSTHROUGH, Stage.FRAGMENT, sampled), layout));
             Mesh restartable = api.mesh(new MeshDesc(layout, IndexType.U16, Topology.TRIANGLES));
             Mesh fixed = api.mesh(new MeshDesc(layout, IndexType.U16, Topology.TRIANGLES));
             Texture color = api.texture(TextureDesc.of(SIZE, SIZE, TextureFormat.RGBA8_UNORM));
             Target target = api.target(TargetDesc.color(color))) {
            ByteBuffer vertices = ByteBuffer.allocateDirect(36).order(ByteOrder.nativeOrder());
            vertices.putFloat(-1).putFloat(-1).putFloat(0).putFloat(1).putFloat(-1).putFloat(0).putFloat(0).putFloat(1).putFloat(0);
            restartable.upload(vertices.flip(), indices(0, 1, 2));
            // A triangle whose last index is 65535: a legal U16 vertex, and the fixed restart index.
            ByteBuffer wide = ByteBuffer.allocateDirect(65536 * 12).order(ByteOrder.nativeOrder());
            wide.putFloat(-1).putFloat(-1).putFloat(0).putFloat(1).putFloat(-1).putFloat(0);
            wide.position(65535 * 12);
            wide.putFloat(0).putFloat(1).putFloat(0);
            fixed.upload(wide.flip(), indices(0, 1, 65535));

            List<Silencer> silencers = new ArrayList<>();
            if (gl.OpenGL31) silencers.add(new Silencer("primitive restart", GL31.GL_PRIMITIVE_RESTART, false,
                    GL31.GL_PRIMITIVE_RESTART_INDEX, restartable));
            if (gl.OpenGL43 || gl.GL_ARB_ES3_compatibility) silencers.add(new Silencer("fixed-index restart",
                    GL43.GL_PRIMITIVE_RESTART_FIXED_INDEX, false, 0, fixed));
            if (gl.GL_NV_primitive_restart) silencers.add(new Silencer("NV primitive restart",
                    NVPrimitiveRestart.GL_PRIMITIVE_RESTART_NV, true, NVPrimitiveRestart.GL_PRIMITIVE_RESTART_INDEX_NV,
                    restartable));
            if (gl.OpenGL30 || gl.GL_EXT_transform_feedback || gl.GL_NV_transform_feedback) silencers.add(
                    new Silencer("rasterizer discard", GL30.GL_RASTERIZER_DISCARD, false, 0, restartable));
            System.out.println("Silencing states on this context: " + silencers.stream().map(Silencer::label).toList());

            for (boolean named : new boolean[] {false, true}) {
                try (Pass pass = api.pass(named ? PassDesc.clearing(target, color, 0, 0, 0, 1, null) : PassDesc.current())) {
                    String where = named ? "named target" : "window";
                    for (Silencer s : silencers) {
                        if (s.index != 0) {
                            if (s.clientState) NVPrimitiveRestart.glPrimitiveRestartIndexNV(1);
                            else GL31.glPrimitiveRestartIndex(1);
                        }
                        setEnabled(s, true);
                        clear();
                        api.draw(pass, new DrawCall(program, null, s.mesh, Blend.REPLACE, Depth.OFF, Cull.NONE, 1, false, null));
                        int pixel = rgb(SIZE / 2);
                        boolean kept = isEnabled(s);
                        int index = s.index == 0 ? 1 : glGetInteger(s.index);
                        if (pixel != WHITE || !kept || index != 1) {
                            failures.add(String.format("%s: %s left on: RGB %06x, still enabled %s, restart index %d",
                                    where, s.label, pixel, kept, index));
                        }
                        // A draw that fails halfway must leave the state as it found it as well.
                        try (Texture unwritten = api.texture(TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM))) {
                            try {
                                api.draw(pass, new DrawCall(reader, api.uniforms().texture("image", unwritten, null),
                                        s.mesh, Blend.REPLACE, Depth.OFF, Cull.NONE, 1, false, null));
                                failures.add(where + ": drew with a texture that was never written");
                            } catch (IllegalStateException expected) {
                                if (!expected.getMessage().contains("mip")) throw expected;
                            }
                        }
                        if (!isEnabled(s)) failures.add(where + ": " + s.label + " was not put back after a failed draw");
                        setEnabled(s, false);
                    }
                }
            }
            for (Silencer s : silencers) {
                try (Pass red = api.pass(PassDesc.clearing(target, color, 1, 0, 0, 1, null))) {
                    // An empty pass: the clear is all it does.
                }
                setEnabled(s, true);
                int pixel;
                try (Pass green = api.pass(PassDesc.clearing(target, color, 0, 1, 0, 1, null))) {
                    pixel = rgb(SIZE / 2);
                }
                boolean kept = isEnabled(s);
                setEnabled(s, false);
                if (pixel != 0x00FF00 || !kept) {
                    failures.add(String.format("a clear was lost with %s on: RGB %06x, still enabled %s", s.label, pixel, kept));
                }
            }
            for (Silencer s : silencers) {
                FrameViews.beginFrame(SIZE, SIZE); // one boundary per replay
                setEnabled(s, true);
                try (Pass anchored = api.pass(PassDesc.current().at("before:present"))) {
                    api.draw(anchored, new DrawCall(program, null, s.mesh, Blend.REPLACE, Depth.OFF, Cull.NONE, 1, false, null));
                }
                clear();
                api.beforePresent();
                int pixel = rgb(SIZE / 2);
                boolean kept = isEnabled(s);
                setEnabled(s, false);
                if (pixel != WHITE || !kept) {
                    failures.add(String.format("deferred replay with %s on: RGB %06x, still enabled %s", s.label, pixel, kept));
                }
            }
        }
    }

    /**
     * Half-transparent red over the black window, drawn directly and through an offscreen image: the two must read
     * back the same, with and without a canvas fade. A straight-alpha blend is the caller's choice and stays wrong.
     */
    private static void offscreenBlend() {
        try (var layer = GuiLayer.create(); GuiOffscreen offscreen = layer.offscreen(SIZE, SIZE)) {
            int[] direct = new int[2], viaImage = new int[2], overridden = new int[2];
            for (int fade = 0; fade < 2; fade++) {
                clear();
                try (var window = layer.begin(16, 16)) {
                    var canvas = window.canvas();
                    if (fade == 1) canvas.setAlpha(0.5f);
                    canvas.setColor(0x80FF0000);
                    canvas.fillRect(0, 0, 16, 16);
                    canvas.flush();
                    direct[fade] = pixel(SIZE / 2);
                }
                try (var frame = offscreen.begin(16, 16)) {
                    var canvas = frame.canvas();
                    canvas.setColor(0x80FF0000);
                    canvas.fillRect(0, 0, 16, 16);
                    canvas.flush();
                }
                clear();
                try (var window = layer.begin(16, 16)) {
                    var canvas = window.canvas();
                    if (fade == 1) canvas.setAlpha(0.5f);
                    canvas.quad(offscreen.image(), 0, 0, 16, 16, 0, 0, 1, 1);
                    canvas.flush();
                    viaImage[fade] = pixel(SIZE / 2);
                }
                clear();
                try (var window = layer.begin(16, 16)) {
                    var canvas = window.canvas();
                    if (fade == 1) canvas.setAlpha(0.5f);
                    canvas.setBlend(Blend.ALPHA);
                    canvas.quad(offscreen.image(), 0, 0, 16, 16, 0, 0, 1, 1);
                    canvas.flush();
                    overridden[fade] = pixel(SIZE / 2);
                }
            }
            System.out.printf("GUI offscreen: direct %08x/%08x, via image %08x/%08x, forced ALPHA %08x/%08x (RRGGBBAA)%n",
                    direct[0], direct[1], viaImage[0], viaImage[1], overridden[0], overridden[1]);
            if (!Arrays.equals(direct, viaImage) || direct[0] != 0x800000FF || direct[1] != 0x400000FF
                    || overridden[0] != 0x400000FF) {
                throw new AssertionError("an offscreen image did not composite like the drawing it holds");
            }
        }
    }

    /** A picture uploaded with a mipmapped sampler has the levels that sampler can read, whatever the draw's scale. */
    private static void imageMips() {
        BufferedImage picture = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) picture.setRGB(x, y, 0xFFFF0000);
        try (var layer = GuiLayer.create(); GuiImage image = GuiImage.fromImage(picture, SamplerDesc.LINEAR_MIPPED)) {
            for (int size : new int[] {16, 2, 1}) { // magnified, about one texel per pixel, minified
                clear();
                try (var window = layer.begin(16, 16)) {
                    window.canvas().quad(image, (16 - size) / 2.0f, (16 - size) / 2.0f, size, size, 0, 0, 1, 1);
                    window.canvas().flush();
                }
                int pixel = rgb(SIZE / 2);
                System.out.printf("GUI image with mips at %dx%d logical: RGB=%06x%n", size, size, pixel);
                if (pixel != 0xFF0000) throw new AssertionError("a mipmapped picture drew as " + Integer.toHexString(pixel));
            }
        }
    }

    private static void winding(RenderApi api, Pass pass, List<String> failures) {
        VertexLayout positions = VertexLayout.of(DefaultVertexFormats.POSITION);
        VertexLayout model = VertexLayout.of(DefaultVertexFormats.OLDMODEL_POSITION_TEX_NORMAL);
        String fragment = "#version 150\nout vec4 fragColor;\nvoid main() { fragColor = vec4(1.0); }";
        try (Program program = api.program(new ProgramDesc(Map.of(Stage.VERTEX, PASSTHROUGH, Stage.FRAGMENT, fragment), positions));
             Mesh unused = api.mesh(new MeshDesc(positions, IndexType.NONE, Topology.TRIANGLES));
             Mesh faces = api.mesh(new MeshDesc(model, IndexType.NONE, Topology.TRIANGLES));
             Texture white = api.texture(TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM))) {
            String where = pass.desc().target() == null ? "window" : "named target";
            clear();
            api.fullscreenPass(pass, DrawCall.of(program, null, unused).noDepth());
            expectPair(where + " fullscreen BACK", WHITE, WHITE, failures);

            // In the model's GL (Y-up) coordinates the left triangle is CCW, the right CW.
            // Use the same GL-to-API clip conversion as a model drawn with the terrain camera.
            ByteBuffer vertices = ByteBuffer.allocateDirect(6 * model.stride()).order(ByteOrder.nativeOrder());
            for (float[] xy : new float[][] {{-1, -1}, {0, -1}, {-.5f, 1}, {0, -1}, {.5f, 1}, {1, -1}}) {
                vertices.putFloat(xy[0]).putFloat(xy[1]).putFloat(0).putFloat(0).putFloat(0)
                        .put((byte) 0).put((byte) 0).put((byte) 127).put((byte) 0);
            }
            faces.upload(vertices.flip(), null);
            white.upload(ByteBuffer.allocateDirect(4).putInt(-1).flip(), 0);
            for (Cull cull : Cull.values()) {
                clear();
                api.modelRender().draw(pass, faces, white, ClipSpaces.GL_TO_API, new Matrix4f(), WHITE,
                        Blend.REPLACE, Depth.OFF, 1, cull);
                expectPair(where + " model " + cull, cull == Cull.FRONT ? BLACK : WHITE,
                        cull == Cull.BACK ? BLACK : WHITE, failures);
            }
        }
    }

    /**
     * With Cull.NONE nothing is dropped, but gl_FrontFacing still has to name the same face on every target: the
     * winding is part of the contract, so a draw sets it rather than inheriting whatever the caller left.
     */
    private static void frontFacing(RenderApi api, Pass pass, List<String> failures) {
        VertexLayout positions = VertexLayout.of(DefaultVertexFormats.POSITION);
        String fragment = "#version 150\nout vec4 fragColor;\n"
                + "void main() { fragColor = gl_FrontFacing ? vec4(1.0, 0.0, 0.0, 1.0) : vec4(0.0, 1.0, 0.0, 1.0); }";
        String where = pass.desc().target() == null ? "window" : "named target";
        try (Program program = api.program(new ProgramDesc(Map.of(Stage.VERTEX, PASSTHROUGH, Stage.FRAGMENT, fragment), positions));
             Mesh triangle = api.mesh(new MeshDesc(positions, IndexType.NONE, Topology.TRIANGLES))) {
            DrawCall call = new DrawCall(program, null, triangle, Blend.REPLACE, Depth.OFF, Cull.NONE, 1, false, null);
            // Top-left, top-right, bottom-centre in the API's y-down clip space: clockwise on screen, a back face.
            ByteBuffer clockwise = ByteBuffer.allocateDirect(36).order(ByteOrder.nativeOrder());
            clockwise.putFloat(-1).putFloat(-1).putFloat(0).putFloat(1).putFloat(-1).putFloat(0).putFloat(0).putFloat(1).putFloat(0);
            ByteBuffer counter = ByteBuffer.allocateDirect(36).order(ByteOrder.nativeOrder());
            counter.putFloat(-1).putFloat(-1).putFloat(0).putFloat(0).putFloat(1).putFloat(0).putFloat(1).putFloat(-1).putFloat(0);
            for (int caller : new int[] {GL_CCW, GL_CW}) {
                glFrontFace(caller);
                triangle.upload(clockwise.rewind(), null);
                clear();
                api.draw(pass, call);
                int back = rgb(SIZE / 2);
                triangle.upload(counter.rewind(), null);
                clear();
                api.draw(pass, call);
                int front = rgb(SIZE / 2);
                glFrontFace(GL_CCW);
                if (back != 0x00FF00 || front != 0xFF0000) {
                    failures.add(String.format("%s: caller glFrontFace=%s gave back RGB %06x and front RGB %06x",
                            where, caller == GL_CCW ? "CCW" : "CW", back, front));
                }
            }
        }
    }

    private static void twoSamplers(RenderApi api, Pass pass, List<String> failures) {
        VertexLayout positions = VertexLayout.of(DefaultVertexFormats.POSITION);
        String fragment = """
                #version 150
                uniform sampler2D a;
                uniform sampler2D b;
                out vec4 fragColor;
                void main() { fragColor = 0.5 * (texture(a, vec2(0.5)) + texture(b, vec2(0.5))); }
                """;
        TextureDesc texel = TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM);
        int entry = glGetInteger(GL_ACTIVE_TEXTURE);
        int[] previous = new int[2], markers = {glGenTextures(), glGenTextures()};
        for (int unit = 0; unit < markers.length; unit++) {
            glActiveTexture(GL_TEXTURE0 + unit);
            previous[unit] = glGetInteger(GL_TEXTURE_BINDING_2D);
            glBindTexture(GL_TEXTURE_2D, markers[unit]);
        }
        try (Program program = api.program(new ProgramDesc(Map.of(Stage.VERTEX, PASSTHROUGH, Stage.FRAGMENT, fragment), positions));
             Mesh unused = api.mesh(new MeshDesc(positions, IndexType.NONE, Topology.TRIANGLES))) {
            for (int start : new int[] {0, 1, 0}) {
                try (Texture a = api.texture(texel); Texture b = api.texture(texel)) {
                    a.upload(rgba(0xFF0000FF), 0);
                    b.upload(rgba(0x00FF00FF), 0);
                    var bindings = api.uniforms().texture("a", a, null).texture("b", b, null);
                    DrawCall draw = DrawCall.of(program, bindings, unused).noDepth();
                    String where = (pass.desc().target() == null ? "window" : "named target") + " entry=" + start;
                    for (boolean update : new boolean[] {false, true}) {
                        if (update) { // IDs already exist; both subimage uploads are still pending at draw time.
                            a.uploadRegion(rgba(0x00FF00FF), 0, 0, 0, 1, 1);
                            b.uploadRegion(rgba(0x0000FFFF), 0, 0, 0, 1, 1);
                        }
                        glActiveTexture(GL_TEXTURE0 + start);
                        clear();
                        api.fullscreenPass(pass, draw);
                        String label = where + (update ? " reupload" : " first upload");
                        expectMix(label, update ? 0x008080 : 0x808000, failures);
                        if (glGetInteger(GL_ACTIVE_TEXTURE) != GL_TEXTURE0 + start) {
                            failures.add(label + ": active unit changed");
                        }
                        for (int unit = 0; unit < markers.length; unit++) {
                            glActiveTexture(GL_TEXTURE0 + unit);
                            if (glGetInteger(GL_TEXTURE_BINDING_2D) != markers[unit]) {
                                failures.add(label + ": binding changed on unit " + unit);
                            }
                        }
                    }
                }
            }
        } finally {
            for (int unit = 0; unit < markers.length; unit++) {
                glActiveTexture(GL_TEXTURE0 + unit);
                glBindTexture(GL_TEXTURE_2D, previous[unit]);
                glDeleteTextures(markers[unit]);
            }
            glActiveTexture(entry);
        }
    }

    private static void samplerIsolation(RenderApi api, Pass pass, boolean supported, List<String> failures) {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION);
        String fragment = """
                #version 150
                uniform sampler2D a;
                uniform sampler2D b;
                out vec4 fragColor;
                void main() {
                    fragColor = gl_FragCoord.x < %d.0 ? texture(a, vec2(0.4, 0.5)) : texture(b, vec2(1.5, 0.5));
                }
                """.formatted(SIZE / 2);
        int entry = glGetInteger(GL_ACTIVE_TEXTURE);
        // Use an untouched entry unit when the driver has more than the two sampled units.
        int entryUnit = Math.min(2, glGetInteger(GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS) - 1);
        int[] external = new int[supported ? entryUnit + 1 : 0], previous = new int[external.length];
        String where = pass.desc().target() == null ? "window" : "named target";
        try (Program program = api.program(new ProgramDesc(Map.of(Stage.VERTEX, PASSTHROUGH, Stage.FRAGMENT, fragment), layout));
             Mesh unused = api.mesh(new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES));
             Texture stripes = api.texture(TextureDesc.of(2, 1, TextureFormat.RGBA8_UNORM))) {
            for (int unit = 0; unit < external.length; unit++) {
                glActiveTexture(GL_TEXTURE0 + unit);
                previous[unit] = glGetInteger(GL_SAMPLER_BINDING);
                external[unit] = glGenSamplers();
                glSamplerParameteri(external[unit], GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                glSamplerParameteri(external[unit], GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glSamplerParameteri(external[unit], GL_TEXTURE_WRAP_S, GL_CLAMP_TO_BORDER);
                glBindSampler(unit, external[unit]);
            }
            glActiveTexture(GL_TEXTURE0 + entryUnit);
            stripes.upload(ByteBuffer.allocateDirect(8).putInt(0xFF0000FF).putInt(0x00FF00FF).flip(), 0);
            for (boolean useWhite : new boolean[] {false, true}) {
                var uniforms = api.uniforms().texture("a", stripes, null);
                if (!useWhite) uniforms.texture("b", stripes, null);
                clear();
                api.fullscreenPass(pass, DrawCall.of(program, uniforms, unused).noDepth());
                String label = where + (useWhite ? " default white" : " texture defaults");
                // NEAREST at u=0.4 is red. CLAMP_TO_EDGE at u=1.5 is green (or the unset sampler's white).
                expectPair(label, 0xFF0000, useWhite ? WHITE : 0x00FF00, failures);
                expectSamplers(label, external, entryUnit, failures);
            }
            // Also start on a sampled unit: its texture is remembered before its sampler is displaced.
            // An unwritten texture fails its mip check after its sampler unit has been selected.
            glActiveTexture(GL_TEXTURE0 + 1);
            try (Texture unwritten = api.texture(TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM))) {
                var invalid = api.uniforms().texture("a", stripes, null).texture("b", unwritten, null);
                try {
                    api.fullscreenPass(pass, DrawCall.of(program, invalid, unused).noDepth());
                    failures.add(where + ": accepted an uninitialized sampled texture");
                } catch (IllegalStateException expected) {
                    if (!expected.getMessage().contains("mip")) throw expected;
                }
            }
            expectSamplers(where + " rejected draw", external, 1, failures);
        } finally {
            for (int unit = 0; unit < external.length; unit++) {
                if (external[unit] != 0) {
                    glBindSampler(unit, previous[unit]);
                    glDeleteSamplers(external[unit]);
                }
            }
            glActiveTexture(entry);
        }
    }

    private static void expectSamplers(String label, int[] external, int entryUnit, List<String> failures) {
        if (glGetInteger(GL_ACTIVE_TEXTURE) != GL_TEXTURE0 + entryUnit) failures.add(label + ": entry unit changed");
        for (int unit = 0; unit < external.length; unit++) {
            glActiveTexture(GL_TEXTURE0 + unit);
            if (glGetInteger(GL_SAMPLER_BINDING) != external[unit]
                    || glGetSamplerParameteri(external[unit], GL_TEXTURE_MAG_FILTER) != GL_LINEAR
                    || glGetSamplerParameteri(external[unit], GL_TEXTURE_WRAP_S) != GL_CLAMP_TO_BORDER) {
                failures.add(label + ": external sampler not preserved on unit " + unit);
            }
        }
        glActiveTexture(GL_TEXTURE0 + entryUnit);
    }

    private static void uniformBindings(GlRenderApi api) {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION);
        String fragment = """
                #version 150
                uniform sampler2D usedImage;
                uniform sampler2D unusedImage;
                uniform sampler2D unusedArray[1];
                uniform vec4 tint;
                uniform float unusedNumber = 1.0;
                uniform sampler2D shadowedLater;
                #if 0
                #define shadowedLater nowhere
                #endif
                #if 0
                uniform sampler2D ghost;
                #endif
                #define DROP(x)
                DROP(uniform sampler2D macroGhost;)
                struct Light { vec4 color; };
                uniform Light lights[1];
                out vec4 fragColor;
                void main() { fragColor = texture(usedImage, vec2(0.5)) * tint + lights[0].color; }
                """;
        try (Mesh unusedMesh = api.mesh(new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES))) {
            for (boolean deferred : new boolean[] {true, false}) {
                clear();
                try (Program p = api.program(new ProgramDesc(Map.of(Stage.VERTEX, PASSTHROUGH, Stage.FRAGMENT, fragment), layout));
                     Texture used = api.texture(TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM));
                     Texture dead = api.texture(TextureDesc.of(1, 1, TextureFormat.RGBA8_UNORM));
                     Pass pass = api.pass(deferred ? PassDesc.current().at("before:present") : PassDesc.current())) {
                    used.upload(rgba(0xFF0000FF), 0);
                    dead.close(); // No access, snapshot or upload is needed for the optimized-out binding.
                    var u = api.uniforms().texture("unusedImage", dead, null).f32("unusedNumber", 1)
                            .texture("shadowedLater", dead, null)
                            .texture("usedImage", used, null).vec4("tint", 1, 1, 1, 1);
                    api.fullscreenPass(pass, DrawCall.of(p, u, unusedMesh).noDepth());
                    u.clear(); // Cannot change an accepted draw.
                    // The same errors must be reported on submit, not while delivering the anchor.
                    for (var bad : List.of(
                            Map.entry("typo", api.uniforms().texture("typo", used, null)),
                            Map.entry("ghost", api.uniforms().texture("ghost", used, null)),
                            Map.entry("macroGhost", api.uniforms().texture("macroGhost", used, null)),
                            Map.entry("uOutlandsApiFlipY", api.uniforms().i32("uOutlandsApiFlipY", 0)),
                            Map.entry("lights[0].color", api.uniforms().vec4("lights[0].color", 1, 1, 1, 1)),
                            Map.entry("tint", api.uniforms().texture("tint", used, null)),
                            Map.entry("tint", api.uniforms().vec3("tint", 1, 1, 1)),
                            Map.entry("unusedNumber", api.uniforms().texture("unusedNumber", used, null)),
                            Map.entry("unusedNumber", api.uniforms().i32("unusedNumber", 1)),
                            Map.entry("usedImage", api.uniforms().i32("usedImage", 0)),
                            Map.entry("unusedImage", api.uniforms().i32("unusedImage", 0)),
                            Map.entry("unusedArray", api.uniforms().texture("unusedArray", used, null)))) {
                        try {
                            api.fullscreenPass(pass, DrawCall.of(p, bad.getValue(), unusedMesh).noDepth());
                            throw new AssertionError("accepted invalid binding " + bad.getKey() + ", deferred=" + deferred);
                        } catch (IllegalArgumentException e) {
                            if (!e.getMessage().contains(bad.getKey())) throw e;
                        }
                    }
                    if (!deferred) {
                        if (rgb(SIZE / 2) != 0xFF0000) throw new AssertionError("ordinary draw did not sample red");
                        api.fullscreenPass(pass, DrawCall.of(p, u, unusedMesh).noDepth());
                        if (rgb(SIZE / 2) != BLACK) throw new AssertionError("unset tint retained the last draw's value");
                    }
                }
                if (deferred) {
                    if (rgb(SIZE / 2) != BLACK) throw new AssertionError("anchored draw ran during submission");
                    api.beforePresent(); // pass sealed and both the live texture and program handle already closed
                    if (rgb(SIZE / 2) != 0xFF0000) throw new AssertionError("replay did not sample red");
                }
            }
        }
    }

    private static void expectMix(String label, int expected, List<String> failures) {
        int actual = rgb(SIZE / 2);
        // Half intensity can round to either 127 or 128 in an 8-bit framebuffer.
        for (int shift = 0; shift < 24; shift += 8) {
            if (Math.abs((actual >> shift & 255) - (expected >> shift & 255)) > 1) {
                failures.add("%s: expected RGB %06x (±1), got %06x".formatted(label, expected, actual));
                return;
            }
        }
    }

    private static ByteBuffer rgba(int rgba) {
        return ByteBuffer.allocateDirect(4).putInt(rgba).flip();
    }

    private static void clear() {
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
    }

    private static void expectPair(String label, int left, int right, List<String> failures) {
        int a = rgb(SIZE / 4), b = rgb(3 * SIZE / 4);
        if (a != left || b != right) {
            failures.add("%s: expected RGB %06x/%06x, got %06x/%06x".formatted(label, left, right, a, b));
        }
    }

    private static int rgb(int x) {
        ByteBuffer pixel = ByteBuffer.allocateDirect(4);
        glReadPixels(x, SIZE / 2, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
        return pixel.getInt(0) >>> 8; // read RGBA bytes, ignore the window's optional alpha channel
    }

    /** One pixel of the read framebuffer as 0xRRGGBBAA. */
    private static int pixel(int x) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(4);
        glReadPixels(x, SIZE / 2, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, buffer);
        return buffer.getInt(0);
    }
}
