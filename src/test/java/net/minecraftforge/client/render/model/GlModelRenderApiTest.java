package net.minecraftforge.client.render.model;

import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlModelRenderApiTest {

    private static final int STRIDE = ModelBaker.LAYOUT.stride();

    @Test
    void aPartBakesAsVanillaDrewIt() {
        ModelRenderer part = part(-2.0f, 0.0f, -2.0f, 4, 12, 4);
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.MODEL_EFFECT);

        Mesh mesh = new GlModelRenderApi(api).bake(part, 0.5f);

        assertEquals(24, STRIDE);
        assertEquals(1, api.meshes.size());
        RecordingRenderApi.RecordingMesh recorded = api.meshes.get(0);
        assertSame(mesh, recorded);
        assertSame(ModelBaker.LAYOUT, recorded.desc.layout());
        assertEquals(IndexType.NONE, recorded.desc.indices());
        assertEquals(Topology.TRIANGLES, recorded.desc.topology());
        assertEquals(1, recorded.uploads.size());
        assertEquals(36 * STRIDE, recorded.uploads.get(0).length);

        // The first quad is the +X face, corners (2,0,2) (2,0,-2) (2,12,-2) (2,12,2), halved by the scale.
        ByteBuffer vertices = vertices(recorded);
        assertVertex(vertices, 0, 1.0f, 0.0f, 1.0f, 0.1875f, 0.125f, 127, 0, 0);
        assertVertex(vertices, 1, 1.0f, 0.0f, -1.0f, 0.125f, 0.125f, 127, 0, 0);
        assertVertex(vertices, 2, 1.0f, 6.0f, -1.0f, 0.125f, 0.5f, 127, 0, 0);
        assertVertex(vertices, 3, 1.0f, 0.0f, 1.0f, 0.1875f, 0.125f, 127, 0, 0);
        assertVertex(vertices, 5, 1.0f, 6.0f, 1.0f, 0.1875f, 0.5f, 127, 0, 0);
        assertBounds(vertices, -1.0f, 0.0f, -1.0f, 1.0f, 6.0f, 1.0f);
    }

    @Test
    void anInflatedBoxIsBakedInflated() {
        // The extents a ModelBox keeps are the un-inflated ones; the inflate is only in the quads it built.
        ModelRenderer part = new ModelRenderer(new ModelBase() {}, "part");
        part.addBox(0.0f, 0.0f, 0.0f, 4, 4, 4, 0.5f);
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.MODEL_EFFECT);

        new GlModelRenderApi(api).bake(part, 1.0f);

        assertBounds(vertices(api.meshes.get(0)), -0.5f, -0.5f, -0.5f, 4.5f, 4.5f, 4.5f);
    }

    @Test
    void aMirroredBoxIsBakedMirrored() {
        // A box mirrored on its own, with the renderer not mirrored: its first quad is the -X face, wound the other way.
        ModelRenderer part = new ModelRenderer(new ModelBase() {}, "part");
        part.addBox(0.0f, 0.0f, 0.0f, 4, 4, 4, true);
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.MODEL_EFFECT);

        new GlModelRenderApi(api).bake(part, 1.0f);

        ByteBuffer vertices = vertices(api.meshes.get(0));
        assertVertex(vertices, 0, 0.0f, 4.0f, 4.0f, 0.1875f, 0.25f, -127, 0, 0);
        assertVertex(vertices, 1, 0.0f, 4.0f, 0.0f, 0.125f, 0.25f, -127, 0, 0);
        assertVertex(vertices, 2, 0.0f, 0.0f, 0.0f, 0.125f, 0.125f, -127, 0, 0);
    }

    @Test
    void aHierarchyIsBakedThroughTheMatricesVanillaReachesItWith() {
        ModelBase model = new ModelBase() {};
        model.textureWidth = 64;
        model.textureHeight = 32;
        ModelRenderer root = new ModelRenderer(model, "root");
        root.addBox(0.0f, 0.0f, 0.0f, 2, 2, 2);
        root.offsetX = 10.0f;
        ModelRenderer child = new ModelRenderer(model, "child");
        child.addBox(0.0f, 0.0f, 0.0f, 2, 2, 2);
        child.rotationPointY = 5.0f;
        root.addChild(child);
        ModelRenderer hidden = new ModelRenderer(model, "hidden");
        hidden.addBox(0.0f, 0.0f, 0.0f, 2, 2, 2);
        hidden.isHidden = true;
        root.addChild(hidden);
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.MODEL_EFFECT);
        GlModelRenderApi models = new GlModelRenderApi(api);

        models.bakeHierarchy(root, 1.0f, part -> true);

        // The root's box and the child's; the hidden part is left out as vanilla's render would leave it out.
        ByteBuffer vertices = vertices(api.meshes.get(0));
        assertEquals(72 * STRIDE, vertices.limit());
        assertVertex(vertices, 0, 12.0f, 0.0f, 2.0f, 0.09375f, 0.0625f, 127, 0, 0);
        // A part with a rotation point and no rotation still draws itself translated by that point.
        assertVertex(vertices, 36, 12.0f, 5.0f, 2.0f, 0.09375f, 0.0625f, 127, 0, 0);

        models.bakeHierarchy(root, 1.0f, part -> part == root);

        assertEquals(36 * STRIDE, vertices(api.meshes.get(1)).limit());
    }

    @Test
    void aRotatedPartRotatesItsPositionsAndItsNormals() {
        ModelRenderer part = part(0.0f, 0.0f, 0.0f, 2, 2, 2);
        part.rotateAngleY = (float) (Math.PI / 2.0);
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.MODEL_EFFECT);

        new GlModelRenderApi(api).bakeHierarchy(part, 1.0f, every -> true);

        // The +X face, turned a quarter about Y: its corner (2,0,2) becomes (2,0,-2) and its normal points down -Z.
        ByteBuffer vertices = vertices(api.meshes.get(0));
        assertVertex(vertices, 0, 2.0f, 0.0f, -2.0f, 0.09375f, 0.0625f, 0, 0, -127);
        assertVertex(vertices, 1, 0.0f, 0.0f, -2.0f, 0.0625f, 0.0625f, 0, 0, -127);
    }

    @Test
    void partMatrixIsOffsetThenPivotThenRotation() {
        ModelRenderer part = new ModelRenderer(new ModelBase() {}, "part");
        part.offsetX = 1.0f;
        part.offsetY = 2.0f;
        part.offsetZ = 3.0f;

        assertPoint(ModelRenderApi.partMatrix(part, 0.5f, new Matrix4f()), 1.0f, 0.0f, 0.0f, 2.0f, 2.0f, 3.0f);

        part.rotationPointX = 2.0f;
        part.rotationPointY = 4.0f;
        part.rotationPointZ = 6.0f;

        assertPoint(ModelRenderApi.partMatrix(part, 0.5f, new Matrix4f()), 1.0f, 0.0f, 0.0f, 3.0f, 4.0f, 6.0f);

        part.rotateAngleY = (float) (Math.PI / 2.0);

        // The pivot is scaled by the render scale, and a quarter turn about Y sends +X to -Z.
        assertPoint(ModelRenderApi.partMatrix(part, 0.5f, new Matrix4f()), 1.0f, 0.0f, 0.0f, 2.0f, 4.0f, 5.0f);
    }

    @Test
    void drawRecordsOneCallWithTheCallersState() {
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.MODEL_EFFECT);
        GlModelRenderApi models = new GlModelRenderApi(api);
        assertTrue(models.isAvailable());
        Mesh mesh = models.bake(part(0.0f, 0.0f, 0.0f, 2, 2, 2), 1.0f);
        Texture texture = api.importTexture(new ResourceLocation("test", "model.png"));
        Pass pass = api.pass(PassDesc.current());
        Matrix4f viewProjection = new Matrix4f().translate(1.0f, 2.0f, 3.0f);
        Matrix4f model = new Matrix4f().scale(2.0f);

        models.draw(pass, mesh, texture, viewProjection, model, 0x66DD55, Blend.ADDITIVE_ALPHA, Depth.READ_WRITE,
                1.0f);

        assertEquals(1, api.draws.size());
        RecordingRenderApi.RecordedDraw draw = api.draws.get(0);
        assertSame(pass, draw.pass());
        DrawCall call = draw.call();
        assertSame(mesh, call.mesh());
        assertEquals(Blend.ADDITIVE_ALPHA, call.blend());
        assertEquals(Depth.READ_WRITE, call.depth());
        assertEquals(Cull.BACK, call.cull());
        assertFalse(call.scissor());
        assertArrayEquals(viewProjection.get(new float[16]), (float[]) draw.uniforms().get("uMeshToClip"));
        assertArrayEquals(model.get(new float[16]), (float[]) draw.uniforms().get("uNormalToLight"));
        assertArrayEquals(new float[] {0x66 / 255.0f, 0xDD / 255.0f, 0x55 / 255.0f},
                (float[]) draw.uniforms().get("uTint"));
        assertEquals(1.0f, (float) draw.uniforms().get("uUnlit"));
        assertSame(texture, draw.uniforms().get("image"));
        assertEquals(1, api.programs.size());
        assertSame(api.programs.get(0), call.program());
        assertSame(ModelBaker.LAYOUT, api.programs.get(0).desc.layout());
        assertTrue(api.programs.get(0).desc.source(Stage.FRAGMENT).contains("uUnlit"));

        models.draw(pass, mesh, texture, viewProjection, model, 0xFFFFFF, Blend.REPLACE, Depth.READ, 0.0f,
                Cull.NONE);

        assertEquals(2, api.draws.size());
        assertEquals(Cull.NONE, api.draws.get(1).call().cull());
        assertEquals(0.0f, (float) api.draws.get(1).uniforms().get("uUnlit"));
        assertEquals(1, api.programs.size());
        models.close();
        models.close();
        assertEquals(1, api.programs.getFirst().closes);
        assertEquals(0, api.meshes.getFirst().closes, "caller owns the baked mesh");
        assertEquals(0, api.textures.getFirst().closes, "caller owns the texture handle");
    }

    @Test
    void aBackendWithoutTheEffectRefusesByName() {
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE);

        assertFalse(new GlModelRenderApi(api).isAvailable());
        assertThrows(UnsupportedCapability.class, api::modelRender);
    }

    private static ModelRenderer part(float x, float y, float z, int width, int height, int depth) {
        ModelBase model = new ModelBase() {};
        model.textureWidth = 64;
        model.textureHeight = 32;
        ModelRenderer part = new ModelRenderer(model, "part");
        part.addBox(x, y, z, width, height, depth);
        return part;
    }

    private static ByteBuffer vertices(RecordingRenderApi.RecordingMesh mesh) {
        return ByteBuffer.wrap(mesh.uploads.get(0)).order(ByteOrder.nativeOrder());
    }

    private static void assertVertex(ByteBuffer vertices, int index, float x, float y, float z, float u, float v,
                                     int nx, int ny, int nz) {
        int base = index * STRIDE;
        assertEquals(x, vertices.getFloat(base), 1.0e-6f);
        assertEquals(y, vertices.getFloat(base + 4), 1.0e-6f);
        assertEquals(z, vertices.getFloat(base + 8), 1.0e-6f);
        assertEquals(u, vertices.getFloat(base + 12), 1.0e-6f);
        assertEquals(v, vertices.getFloat(base + 16), 1.0e-6f);
        assertEquals((byte) nx, vertices.get(base + 20));
        assertEquals((byte) ny, vertices.get(base + 21));
        assertEquals((byte) nz, vertices.get(base + 22));
        assertEquals((byte) 0, vertices.get(base + 23));
    }

    private static void assertBounds(ByteBuffer vertices, float minX, float minY, float minZ,
                                     float maxX, float maxY, float maxZ) {
        float[] min = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] max = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int base = 0; base < vertices.limit(); base += STRIDE) {
            for (int axis = 0; axis < 3; axis++) {
                float value = vertices.getFloat(base + axis * 4);
                min[axis] = Math.min(min[axis], value);
                max[axis] = Math.max(max[axis], value);
            }
        }
        assertArrayEquals(new float[] {minX, minY, minZ}, min, 1.0e-6f);
        assertArrayEquals(new float[] {maxX, maxY, maxZ}, max, 1.0e-6f);
    }

    private static void assertPoint(Matrix4f matrix, float x, float y, float z, float expectedX, float expectedY,
                                    float expectedZ) {
        Vector4f point = new Vector4f(x, y, z, 1.0f).mul(matrix);
        assertEquals(expectedX, point.x, 1.0e-6f);
        assertEquals(expectedY, point.y, 1.0e-6f);
        assertEquals(expectedZ, point.z, 1.0e-6f);
        assertEquals(1.0f, point.w, 1.0e-6f);
    }
}
