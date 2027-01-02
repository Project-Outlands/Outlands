package net.minecraftforge.client.render.testing;

import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.Compute;
import net.minecraftforge.client.render.api.ComputeDesc;
import net.minecraftforge.client.render.api.Depth;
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
import net.minecraftforge.client.render.api.Storage;
import net.minecraftforge.client.render.api.StorageDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.Uniforms;
import net.minecraftforge.client.render.item.ItemRenderApi;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Minimal recording backend used to test API-level code without a GL context. */
public class RecordingRenderApi implements RenderApi {
    public final Caps caps;
    public FrameView frameView;
    public final List<RecordedDraw> draws = new ArrayList<>();
    public final List<RecordingMesh> meshes = new ArrayList<>();
    public final List<RecordingPass> passes = new ArrayList<>();
    public final List<RecordingTexture> textures = new ArrayList<>();
    public final List<RecordingTarget> targets = new ArrayList<>();
    public final List<RecordingProgram> programs = new ArrayList<>();
    public final Map<ResourceLocation, RecordingTexture> imported = new LinkedHashMap<>();
    public final RecordingItemRenderApi itemRender;

    public RecordingRenderApi(Set<CapabilityGroup> groups) {
        caps = Caps.of("recording", groups, 1, 4096, 0);
        frameView = new FrameView(1, 0.0, 0.0f, 0.0f, new Rect(0, 0, 1920, 1080), (Camera) null, (Camera) null);
        itemRender = new RecordingItemRenderApi(caps.supports(CapabilityGroup.ITEM_EFFECT));
    }

    public RecordingRenderApi(CapabilityGroup... groups) {
        this(groups.length == 0 ? EnumSet.noneOf(CapabilityGroup.class) : EnumSet.of(groups[0], groups));
    }

    @Override public Caps caps() { return caps; }
    @Override public FrameView frameView() { return frameView; }

    @Override
    public Texture texture(TextureDesc desc) {
        RecordingTexture texture = new RecordingTexture(desc);
        textures.add(texture);
        return texture;
    }

    @Override
    public Texture importTexture(ResourceLocation location) {
        RecordingTexture view = new RecordingTexture(TextureDesc.of(256, 256, TextureFormat.RGBA8_UNORM));
        imported.put(location, view); // last acquisition, for assertions on the recorded draws
        textures.add(view);
        return view;
    }

    @Override public Sampler sampler(SamplerDesc desc) { throw new UnsupportedOperationException(); }

    @Override
    public Target target(TargetDesc desc) {
        RecordingTarget target = new RecordingTarget(desc);
        targets.add(target);
        return target;
    }

    @Override
    public Program program(ProgramDesc desc) {
        RecordingProgram program = new RecordingProgram(desc);
        programs.add(program);
        return program;
    }

    @Override public Compute compute(ComputeDesc desc) { throw new UnsupportedOperationException(); }

    @Override
    public Mesh mesh(MeshDesc desc) {
        RecordingMesh mesh = new RecordingMesh(desc);
        meshes.add(mesh);
        return mesh;
    }

    @Override public Storage storage(StorageDesc desc) { throw new UnsupportedOperationException(); }

    @Override
    public Pass pass(PassDesc desc) {
        Rect viewport = frameView.viewport();
        boolean depth = desc.anchor() == null; // the simulated window has depth, an unknown future target may not
        if (desc.target() != null) {
            TargetDesc target = desc.target().desc();
            depth = target.depth() != null;
            TextureDesc image = (target.colors().isEmpty() ? target.depth() : target.colors().getFirst()).desc();
            viewport = new Rect(0, 0, image.width(), image.height());
        } else if (desc.anchor() == null) {
            for (RecordingPass outer : passes.reversed()) {
                if (outer.closes == 0 && outer.desc.anchor() == null) {
                    viewport = outer.viewport();
                    depth = outer.hasDepth();
                    break;
                }
            }
        }
        RecordingPass pass = new RecordingPass(desc, viewport, depth);
        passes.add(pass);
        return pass;
    }

    @Override public Uniforms uniforms() { return new RecordingUniforms(); }
    @Override public ItemRenderApi itemRender() { return itemRender; }
    @Override public void captureScene(SceneSource source, Texture into) { throw new UnsupportedOperationException(); }
    @Override public void captureScene(Pass pass, SceneSource source, Texture into) { throw new UnsupportedOperationException(); }

    @Override
    public void draw(Pass pass, DrawCall call) {
        draws.add(new RecordedDraw(pass, call, ((RecordingUniforms) call.uniforms()).snapshot()));
    }

    @Override public void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands) { throw new UnsupportedOperationException(); }
    @Override public void dispatch(Pass pass, Compute compute, DispatchSize groups) { throw new UnsupportedOperationException(); }
    @Override public void fullscreenPass(Pass pass, DrawCall call) { throw new UnsupportedOperationException(); }

    public record RecordedDraw(Pass pass, DrawCall call, Map<String, Object> uniforms) {}

    public record Upload(int level, Rect region, byte[] bytes) {}

    public static final class RecordingProgram implements Program {
        public final ProgramDesc desc;
        public int closes;
        public RecordingProgram(ProgramDesc desc) { this.desc = desc; }
        @Override public ProgramDesc desc() { return desc; }
        @Override public void close() { closes++; }
    }

    public static final class RecordingMesh implements Mesh {
        public final MeshDesc desc;
        public final List<byte[]> uploads = new ArrayList<>();
        public int closes;
        public RecordingMesh(MeshDesc desc) { this.desc = desc; }
        @Override public MeshDesc desc() { return desc; }
        @Override public void upload(ByteBuffer vertices, ByteBuffer indices) {
            byte[] copy = new byte[vertices.remaining()];
            vertices.duplicate().get(copy);
            uploads.add(copy);
        }
        @Override public void close() { closes++; }
    }

    public static final class RecordingTexture implements Texture {
        public final TextureDesc desc;
        public final List<Upload> uploads = new ArrayList<>();
        public int closes;
        public boolean closed;
        public RecordingTexture(TextureDesc desc) { this.desc = desc; }
        @Override public TextureDesc desc() { return desc; }
        @Override public void upload(ByteBuffer pixels, int level) {
            recordUpload(pixels, level, null);
        }
        @Override public void uploadRegion(ByteBuffer pixels, int level, int x, int y, int width, int height) {
            recordUpload(pixels, level, new Rect(x, y, width, height));
        }
        private void recordUpload(ByteBuffer pixels, int level, Rect region) {
            byte[] copy = new byte[pixels.remaining()];
            pixels.duplicate().get(copy);
            uploads.add(new Upload(level, region, copy));
        }
        public List<Integer> levels() { return uploads.stream().map(Upload::level).toList(); }
        @Override public void close() { closes++; closed = true; }
    }

    public static final class RecordingTarget implements Target {
        public final TargetDesc desc;
        public int closes;
        public RecordingTarget(TargetDesc desc) { this.desc = desc; }
        @Override public TargetDesc desc() { return desc; }
        @Override public void close() { closes++; }
    }

    public static final class RecordingPass implements Pass {
        public final PassDesc desc;
        private final Rect viewport;
        private final boolean depth;
        public int closes;
        private RecordingPass(PassDesc desc, Rect viewport, boolean depth) {
            this.desc = desc;
            this.depth = depth;
            this.viewport = new Rect(0, 0, viewport.width(), viewport.height());
        }
        @Override public PassDesc desc() { return desc; }
        @Override public boolean hasDepth() {
            if (closes != 0) throw new IllegalStateException("the pass is closed");
            return depth;
        }
        @Override public Rect viewport() {
            if (closes != 0 || desc.target() == null && desc.anchor() != null) {
                throw new IllegalStateException("the pass has no current viewport");
            }
            return viewport;
        }
        @Override public void close() { closes++; }
    }

    public static final class RecordingUniforms implements Uniforms {
        private final Map<String, Object> values = new LinkedHashMap<>();
        public Map<String, Object> snapshot() { return Map.copyOf(values); }
        @Override public Uniforms texture(String name, Texture texture, Sampler sampler) { values.put(name, texture); return this; }
        @Override public Uniforms mat4(String name, float[] value) { values.put(name, value.clone()); return this; }
        @Override public Uniforms mat4(String name, Matrix4fc value) { return mat4(name, value.get(new float[16])); }
        @Override public Uniforms vec4(String name, float x, float y, float z, float w) { values.put(name, new float[]{x, y, z, w}); return this; }
        @Override public Uniforms vec3(String name, float x, float y, float z) { values.put(name, new float[]{x, y, z}); return this; }
        @Override public Uniforms vec2(String name, float x, float y) { values.put(name, new float[]{x, y}); return this; }
        @Override public Uniforms f32(String name, float value) { values.put(name, value); return this; }
        @Override public Uniforms i32(String name, int value) { values.put(name, value); return this; }
        @Override public Uniforms clear() { values.clear(); return this; }
    }

    public static final class RecordingItemRenderApi implements ItemRenderApi {
        public final boolean available;
        public boolean result = true;
        public int draws;
        public Pass lastPass;
        public ItemStack lastStack;
        public float lastX;
        public float lastY;
        public float lastScale;
        public Rect lastScissor;
        public RecordingItemRenderApi(boolean available) { this.available = available; }
        @Override public boolean isAvailable() { return available; }
        @Override public boolean canRender(ItemStack stack, World world, EntityLivingBase entity) { return available; }
        @Override public boolean drawWorld(Pass pass, ItemStack stack, Matrix4fc viewProjection, Matrix4fc model,
                                           ItemCameraTransforms.TransformType transform, World world, EntityLivingBase entity) {
            return false;
        }
        @Override public boolean drawGui(Pass pass, ItemStack stack, int guiWidth, int guiHeight, float x, float y,
                                         float scale, Rect scissor) {
            draws++;
            lastPass = pass;
            lastStack = stack;
            lastX = x;
            lastY = y;
            lastScale = scale;
            lastScissor = scissor;
            return result;
        }
    }
}
