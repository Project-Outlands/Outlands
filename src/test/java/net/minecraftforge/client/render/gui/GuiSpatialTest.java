package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DepthBias;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GuiSpatialTest {
    private static final float[] IDENTITY = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

    private static RecordingRenderApi api() {
        return new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES));
    }

    @Test
    void aWorldScopeDrawsWithTheCallersMatrixDepthAndBias() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        Matrix4f viewProjection = new Matrix4f().translate(1, 2, 3).scale(2, 2, 2);

        try (GuiFrame frame = layer.spatial().begin(viewProjection, Depth.READ, null)) {
            GuiCanvas canvas = frame.canvas();
            canvas.setDepthBias(new DepthBias(-1.0f, -10.0f));
            canvas.translate(4, 5);
            canvas.fillRect(0, 0, 10, 10);
        }

        assertEquals(1, api.draws.size());
        assertArrayEquals(viewProjection.get(new float[16]), (float[]) api.draws.get(0).uniforms().get("uViewProj"));
        // The canvas transform is baked into the vertices, so uModel stays the identity.
        assertArrayEquals(IDENTITY, (float[]) api.draws.get(0).uniforms().get("uModel"));
        DrawCall call = api.draws.get(0).call();
        assertEquals(Depth.READ, call.depth());
        assertEquals(new DepthBias(-1.0f, -10.0f), call.bias());

        ByteBuffer vertices = ByteBuffer.wrap(api.meshes.get(0).uploads.get(0)).order(ByteOrder.nativeOrder());
        assertEquals(4.0f, vertices.getFloat(0));
        assertEquals(5.0f, vertices.getFloat(4));
    }

    @Test
    void anAnchoredWorldScopeNamesItsStage() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);

        try (GuiFrame frame = layer.spatial().begin(new Matrix4f(), Depth.READ, "after:terrain_translucent")) {
            frame.canvas().fillRect(0, 0, 1, 1);
        }

        assertEquals(1, api.passes.size());
        assertEquals("after:terrain_translucent", api.passes.get(0).desc().anchor());
        assertEquals(null, api.passes.get(0).desc().target());
    }

    @Test
    void aWorldScopeReportsNoLogicalSize() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);

        try (GuiFrame frame = layer.spatial().begin(new Matrix4f(), Depth.READ, null)) {
            assertEquals(0, frame.guiWidth());
            assertEquals(0, frame.guiHeight());
            assertEquals(0, frame.canvas().quads());
        }
    }

    @Test
    void aWorldCanvasRefusesClipStacksAndItemIconsByName() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);

        try (GuiFrame frame = layer.spatial().begin(new Matrix4f(), Depth.READ, null)) {
            GuiCanvas canvas = frame.canvas();
            assertThrows(UnsupportedOperationException.class, () -> canvas.pushClip(0, 0, 10, 10));
            assertThrows(UnsupportedOperationException.class, () -> canvas.popClip());
            assertThrows(UnsupportedOperationException.class, () -> canvas.item(null, 0, 0, 1));
        }

        assertEquals(0, api.draws.size());
        assertEquals(0, api.itemRender.draws);
    }

    @Test
    void aWorldCanvasStillDrawsTextAndRetainedBlocks() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiQuadBlock block = layer.quadBlock();
        block.rect(layer.white(), 0, 0, 4, 4, 0, 0, 1, 1, 0xFFFFFFFF);

        try (GuiFrame frame = layer.spatial().begin(new Matrix4f(), Depth.OFF, null)) {
            GuiCanvas canvas = frame.canvas();
            canvas.draw(block, 1, 2);
            canvas.drawMesh(block.mesh(0), layer.white());
        }

        assertEquals(2, api.draws.size());
        assertSame(layer.white().texture(), api.draws.get(0).uniforms().get("image"));
        assertSame(layer.white().texture(), api.draws.get(1).uniforms().get("image"));
    }
}
