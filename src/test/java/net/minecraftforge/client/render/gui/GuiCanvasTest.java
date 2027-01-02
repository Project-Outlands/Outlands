package net.minecraftforge.client.render.gui;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.gui.core.GuiTransform;
import net.minecraftforge.client.render.gui.core.QuadBatch;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiCanvasTest {
    private static final ResourceLocation IMAGE = new ResourceLocation("test", "image");

    @Test
    void batchesSameStateAndFlushesOnClose() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        GuiFrame frame = layer.begin(320, 240);
        GuiCanvas canvas = frame.canvas();
        canvas.fillRect(0, 0, 10, 10);
        canvas.fillRect(20, 0, 10, 10);
        assertTrue(api.draws.isEmpty());
        assertEquals(2, canvas.quads());

        frame.close();
        assertEquals(1, api.draws.size());
        assertEquals(1, api.meshes.getFirst().uploads.size());
        assertEquals(1, api.passes.getFirst().closes);
        assertEquals(1, api.meshes.getFirst().closes);
        assertEquals(2 * QuadBatch.BYTES_PER_QUAD, api.meshes.getFirst().uploads.getFirst().length);
        frame.close();
        assertEquals(1, api.passes.getFirst().closes);
    }

    @Test
    void cpuTransformIsBakedIntoBatchVertices() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.translate(10, 20);
            canvas.scale(2, 3);
            canvas.fillRect(1, 1, 2, 3);
        }
        byte[] bytes = api.meshes.getFirst().uploads.getFirst();
        ByteBuffer vertices = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        assertEquals(12.0f, vertices.getFloat(0));
        assertEquals(23.0f, vertices.getFloat(4));
        assertArrayEquals(identity(), (float[]) api.draws.getFirst().uniforms().get("uModel"));
    }

    @Test
    void imageBlendDepthAndClipChangesFlushInOrder() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE,
                CapabilityGroup.VANILLA_TEXTURES));
        GuiLayer layer = new GuiLayer(api);
        try (GuiFrame frame = layer.begin(160, 120)) {
            GuiCanvas canvas = frame.canvas();
            canvas.fillRect(0, 0, 10, 10);
            canvas.quad(layer.vanilla(IMAGE), 0, 0, 10, 10, 0, 0, 1, 1);
            canvas.setBlend(Blend.REPLACE);
            canvas.setDepth(Depth.READ);
            canvas.pushClip(10, 10, 20, 20);
            canvas.fillRect(0, 0, 5, 5);
            assertEquals(3, frame.quads());
            canvas.popClip();
        }
        assertEquals(3, api.draws.size());
        assertEquals(Blend.ALPHA, api.draws.get(0).call().blend());
        assertEquals(Blend.ALPHA, api.draws.get(1).call().blend());
        assertEquals(Blend.REPLACE, api.draws.get(2).call().blend());
        assertEquals(Depth.READ, api.draws.get(2).call().depth());
        assertEquals(new Rect(120, 90, 240, 180), api.draws.get(2).call().scissorBox());
    }

    @Test
    void theImageDecidesTheBlendUntilTheCallerChooses() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        try (GuiOffscreen offscreen = layer.offscreen(8, 8); GuiFrame frame = layer.begin(160, 120)) {
            GuiCanvas canvas = frame.canvas();
            canvas.quad(layer.white(), 0, 0, 10, 10, 0, 0, 1, 1);
            canvas.quad(offscreen.image(), 0, 0, 10, 10, 0, 0, 1, 1);
            canvas.setBlend(Blend.ALPHA);
            canvas.quad(offscreen.image(), 0, 0, 10, 10, 0, 0, 1, 1);
            canvas.setBlend(null);
            canvas.quad(layer.white(), 0, 0, 10, 10, 0, 0, 1, 1);
        }
        assertEquals(4, api.draws.size());
        assertEquals(Blend.ALPHA, api.draws.get(0).call().blend());
        assertEquals(Blend.PREMULTIPLIED, api.draws.get(1).call().blend());
        assertEquals(Blend.ALPHA, api.draws.get(2).call().blend());
        assertEquals(Blend.ALPHA, api.draws.get(3).call().blend());
        assertEquals(0, api.draws.get(0).uniforms().get("uPremultiplied"));
        assertEquals(1, api.draws.get(1).uniforms().get("uPremultiplied"));
        assertEquals(1, api.draws.get(2).uniforms().get("uPremultiplied"));
        assertEquals(0, api.draws.get(3).uniforms().get("uPremultiplied"));
    }

    @Test
    void aRetainedMeshFollowsTheAlphaOfItsOwnImage() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        Mesh retained = api.mesh(new MeshDesc(layer.layout(), IndexType.NONE, Topology.TRIANGLES));
        retained.upload(ByteBuffer.allocateDirect(QuadBatch.BYTES_PER_QUAD).order(ByteOrder.nativeOrder()), null);
        try (GuiOffscreen offscreen = layer.offscreen(8, 8); GuiFrame frame = layer.begin(160, 120)) {
            GuiCanvas canvas = frame.canvas();
            canvas.drawMesh(retained, offscreen.image());
            canvas.drawMesh(retained, layer.white());
        }
        assertEquals(Blend.PREMULTIPLIED, api.draws.get(0).call().blend());
        assertEquals(1, api.draws.get(0).uniforms().get("uPremultiplied"));
        assertEquals(Blend.ALPHA, api.draws.get(1).call().blend());
        assertEquals(0, api.draws.get(1).uniforms().get("uPremultiplied"));
    }

    @Test
    void nonEmptyClipAllowsDrawing() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        try (GuiFrame frame = layer.begin(160, 120)) {
            frame.canvas().pushClip(10, 10, 20, 20);
            frame.canvas().fillRect(0, 0, 5, 5);
            assertEquals(1, frame.quads());
        }
        assertEquals(1, api.draws.size());
    }

    @Test
    void physicallyEmptyClipDropsDrawing() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        try (GuiFrame frame = layer.begin(160, 120)) {
            GuiCanvas canvas = frame.canvas();
            canvas.pushClip(200, 200, 10, 10);
            canvas.fillRect(0, 0, 10, 10);
            assertEquals(0, frame.quads());
        }
        assertTrue(api.draws.isEmpty());
    }

    @Test
    void retainedMeshUsesCanvasTransformAndPreservesOrder() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        GuiImage white = layer.white();
        QuadBatch quads = new QuadBatch(1);
        quads.addRect(0, 0, 1, 1, 0xFFFFFFFF);
        var retained = api.mesh(new MeshDesc(layer.layout(), IndexType.NONE, Topology.TRIANGLES));
        retained.upload(quads.data(), null);

        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.fillRect(0, 0, 10, 10);
            canvas.translate(30, 40);
            canvas.drawMesh(retained, white);
        }
        assertEquals(2, api.draws.size());
        float[] model = (float[]) api.draws.get(1).uniforms().get("uModel");
        assertEquals(30.0f, model[12]);
        assertEquals(40.0f, model[13]);
        assertSame(retained, api.draws.get(1).call().mesh());
        assertEquals(Cull.NONE, api.draws.get(1).call().cull());
    }

    @Test
    void retainedMeshAppliesTheCanvasTransformOnce() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        GuiImage white = layer.white();
        QuadBatch quads = new QuadBatch(1);
        quads.addRect(0, 0, 1, 1, 0xFFFFFFFF);
        var retained = api.mesh(new MeshDesc(layer.layout(), IndexType.NONE, Topology.TRIANGLES));
        retained.upload(quads.data(), null);

        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.fillRect(0, 0, 10, 10);
            canvas.translate(30, 40);
            canvas.scale(2, 3);
            canvas.drawMesh(retained, white);
        }
        assertEquals(2, api.draws.size());
        // The program multiplies uViewProj * uModel, so uViewProj must stay the bare projection.
        assertArrayEquals((float[]) api.draws.get(0).uniforms().get("uViewProj"),
                (float[]) api.draws.get(1).uniforms().get("uViewProj"));
        assertArrayEquals(new float[]{2, 0, 0, 0, 0, 3, 0, 0, 0, 0, 1, 0, 30, 40, 0, 1},
                (float[]) api.draws.get(1).uniforms().get("uModel"));
        // The batch path bakes the transform into its vertices, so its uModel is the identity.
        assertArrayEquals(new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1},
                (float[]) api.draws.get(0).uniforms().get("uModel"));
    }

    @Test
    void itemFlushesIntoTheSameOffscreenPassWithItsTransformAndClip() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE,
                CapabilityGroup.ITEM_EFFECT));
        GuiLayer layer = new GuiLayer(api);
        try (GuiOffscreen off = layer.offscreen(80, 60); GuiFrame frame = off.begin(160, 120)) {
            GuiCanvas canvas = frame.canvas();
            canvas.pushClip(12, 24, 32, 40);
            canvas.fillRect(12, 24, 10, 10);
            canvas.translate(10, 20);
            canvas.scale(2, 2);
            assertTrue(canvas.item(null, 1, 2, 3));
            assertEquals(1, api.draws.size(), "the queued quad was flushed before the item");
            assertSame(frame.pass(), api.draws.getFirst().pass());
            assertSame(frame.pass(), api.itemRender.lastPass);
            assertEquals(new Rect(6, 12, 16, 20), api.draws.getFirst().call().scissorBox());
            assertEquals(api.draws.getFirst().call().scissorBox(), api.itemRender.lastScissor);
        }
        assertEquals(1, api.itemRender.draws);
        assertEquals(12.0f, api.itemRender.lastX);
        assertEquals(24.0f, api.itemRender.lastY);
        assertEquals(6.0f, api.itemRender.lastScale);
    }

    @Test
    void itemWithoutCapabilityFailsByNameAfterFlushing() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.fillRect(0, 0, 10, 10);
            assertThrows(UnsupportedCapability.class, () -> canvas.item(null, 0, 0, 1));
        }
        assertEquals(1, api.draws.size());
    }

    @Test
    void transformSnapshotMirrorsNestedCanvasTransforms() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);

        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.translate(30, 40);
            canvas.save();
            canvas.scale(2, 3);
            GuiTransform.Snapshot inner = canvas.transform();
            canvas.restore();
            GuiTransform.Snapshot outer = canvas.transform();

            float[] out = new float[2];
            inner.transform(1.0f, 1.0f, out, 0);
            assertArrayEquals(new float[]{32.0f, 43.0f}, out);
            outer.transform(1.0f, 1.0f, out, 0);
            assertArrayEquals(new float[]{31.0f, 41.0f}, out);

            float[] matrix = new float[16];
            inner.writeMatrix(matrix, 0);
            assertArrayEquals(new float[]{2, 0, 0, 0, 0, 3, 0, 0, 0, 0, 1, 0, 30, 40, 0, 1}, matrix);
        }
    }

    @Test
    void retainedMeshUsesNestedCanvasTransforms() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        GuiImage white = layer.white();
        QuadBatch quads = new QuadBatch(1);
        quads.addRect(0, 0, 1, 1, 0xFFFFFFFF);
        var retained = api.mesh(new MeshDesc(layer.layout(), IndexType.NONE, Topology.TRIANGLES));
        retained.upload(quads.data(), null);

        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.translate(30, 40);
            canvas.scale(2, 3);
            canvas.save();
            canvas.translate(5, 6);
            canvas.scale(4, 5);
            canvas.drawMesh(retained, white);
            canvas.restore();
            canvas.drawMesh(retained, white);
        }
        float[] nested = (float[]) api.draws.get(0).uniforms().get("uModel");
        float[] restored = (float[]) api.draws.get(1).uniforms().get("uModel");
        assertArrayEquals(new float[]{8, 0, 0, 0, 0, 15, 0, 0, 0, 0, 1, 0, 40, 58, 0, 1}, nested);
        assertArrayEquals(new float[]{2, 0, 0, 0, 0, 3, 0, 0, 0, 0, 1, 0, 30, 40, 0, 1}, restored);
    }

    @Test
    void tintAndAlphaChangesFlushAndReachTheShader() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.fillRect(0, 0, 10, 10);
            canvas.setTint(0x8080FF);
            canvas.setAlpha(0.5f);
            canvas.fillRect(20, 0, 10, 10);
        }
        assertEquals(2, api.draws.size());
        assertArrayEquals(new float[]{128.0f / 255.0f, 128.0f / 255.0f, 1.0f},
                (float[]) api.draws.get(1).uniforms().get("uTint"));
        assertEquals(0.5f, (float) api.draws.get(1).uniforms().get("uAlpha"));
    }

    @Test
    void ninePatchEmitsNineQuadsInOneBatch() {
        RecordingRenderApi api = new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE));
        GuiLayer layer = new GuiLayer(api);
        GuiImage image = layer.owned(16, 16);
        try (GuiFrame frame = layer.begin(320, 240)) {
            frame.canvas().ninePatch(image, new GuiImage.Insets(2, 3, 4, 5), 10, 20, 30, 40);
            assertEquals(9, frame.quads());
        }
        assertEquals(1, api.draws.size());
    }

    private static float[] identity() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }
}
