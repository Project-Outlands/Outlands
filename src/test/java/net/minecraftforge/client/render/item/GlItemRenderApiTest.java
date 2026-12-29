package net.minecraftforge.client.render.item;

import net.minecraft.client.renderer.block.model.ItemTransformVec3f;
import net.minecraftforge.common.model.TRSRTransformation;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector3f;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlItemRenderApiTest {

    @Test
    void guiProjectionMapsTopLeftToMinusOneAndBottomRightToPlusOne() {
        Matrix4f projection = GlItemRenderApi.guiProjection(800, 600, new Matrix4f());

        assertPoint(projection, 0.0f, 0.0f, -1000.0f, -1.0f, -1.0f, 0.0f);
        assertPoint(projection, 800.0f, 600.0f, -3000.0f, 1.0f, 1.0f, 1.0f);
        assertPoint(projection, 0.0f, 600.0f, -1000.0f, -1.0f, 1.0f, 0.0f);
        assertPoint(projection, 800.0f, 0.0f, -1000.0f, 1.0f, -1.0f, 0.0f);
        assertPoint(projection, 400.0f, 300.0f, -1900.0f, 0.0f, 0.0f, 0.45f);
    }

    @Test
    void guiTransformMatchesVanillaClipSpaceIncludingDepthOrder() {
        float width = 427.0f;
        float height = 240.0f;
        float x = 194.0f;
        float y = 150.0f;
        float scale = 1.0f;
        ItemTransformVec3f transform = new ItemTransformVec3f(
                new Vector3f(30.0f, 225.0f, 0.0f), new Vector3f(),
                new Vector3f(0.625f, 0.625f, 0.625f));
        Matrix4f perspective = GlItemRenderApi.toJoml(TRSRTransformation.from(transform).getMatrix());

        Matrix4f vanillaProjection = new Matrix4f().setOrtho(0.0f, width, height, 0.0f, 1000.0f, 3000.0f, false);
        Matrix4f vanillaModel = new Matrix4f().translate(0.0f, 0.0f, -2000.0f)
                .translate(x, y, 100.0f).scale(scale, scale, 1.0f)
                .translate(8.0f, 8.0f, 0.0f).scale(1.0f, -1.0f, 1.0f).scale(16.0f, 16.0f, 16.0f)
                .mul(perspective).translate(-0.5f, -0.5f, -0.5f);

        Matrix4f apiProjection = GlItemRenderApi.guiProjection((int) width, (int) height, new Matrix4f());
        Matrix4f apiModel = new Matrix4f().translate(x, y, -1900.0f).scale(scale, scale, 1.0f)
                .translate(8.0f, 8.0f, 0.0f).scale(1.0f, -1.0f, 1.0f).scale(16.0f, 16.0f, 16.0f)
                .mul(perspective).translate(-0.5f, -0.5f, -0.5f);

        for (float cornerX : new float[] {0.0f, 1.0f}) {
            for (float cornerY : new float[] {0.0f, 1.0f}) {
                for (float cornerZ : new float[] {0.0f, 1.0f}) {
                    Vector4f vanilla = new Vector4f(cornerX, cornerY, cornerZ, 1.0f)
                            .mul(vanillaModel).mul(vanillaProjection);
                    Vector4f api = new Vector4f(cornerX, cornerY, cornerZ, 1.0f)
                            .mul(apiModel).mul(apiProjection);
                    api.y = -api.y;
                    api.z = 2.0f * api.z - api.w;
                    assertEquals(vanilla.x, api.x, 0.0001f);
                    assertEquals(vanilla.y, api.y, 0.0001f);
                    assertEquals(vanilla.z, api.z, 0.0001f);
                }
            }
        }
    }

    private static void assertPoint(Matrix4f matrix, float x, float y, float z,
                                    float expectedX, float expectedY, float expectedZ) {
        Vector4f point = new Vector4f(x, y, z, 1.0f).mul(matrix);
        assertEquals(expectedX, point.x, 0.0001f);
        assertEquals(expectedY, point.y, 0.0001f);
        assertEquals(expectedZ, point.z, 0.0001f);
        assertEquals(1.0f, point.w, 0.0001f);
    }
}
