package net.minecraftforge.client.render.gui;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiQuadBlockTest {
    private static final ResourceLocation A = new ResourceLocation("test", "a");
    private static final ResourceLocation B = new ResourceLocation("test", "b");

    private static RecordingRenderApi api() {
        return new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES));
    }

    private static RecordingRenderApi.RecordingMesh meshOf(GuiQuadBlock block, int group) {
        return (RecordingRenderApi.RecordingMesh) block.mesh(group);
    }

    @Test
    void runsKeepTheOrderQuadsWerePushedIn() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage a = layer.vanilla(A);
        GuiImage b = layer.vanilla(B);
        GuiQuadBlock block = layer.quadBlock();
        block.rect(a, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);
        block.rect(b, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);
        block.rect(a, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);

        try (GuiFrame frame = layer.begin(320, 240)) {
            frame.canvas().draw(block, 0, 0);
        }

        assertEquals(3, block.quadCount());
        assertEquals(3, api.draws.size());
        assertSame(a.texture(), api.draws.get(0).uniforms().get("image"));
        assertSame(b.texture(), api.draws.get(1).uniforms().get("image"));
        assertSame(a.texture(), api.draws.get(2).uniforms().get("image"));
    }

    @Test
    void anUnchangedBlockIsNotUploadedAgain() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiQuadBlock block = layer.quadBlock();
        block.rect(layer.vanilla(A), 0, 0, 4, 4, 0, 0, 1, 1, 0xFFFFFFFF);

        RecordingRenderApi.RecordingMesh mesh = meshOf(block, 0);
        assertEquals(1, mesh.uploads.size());
        int revision = block.revision();

        try (GuiFrame frame = layer.begin(320, 240)) {
            frame.canvas().draw(block, 0, 0);
        }
        try (GuiFrame frame = layer.begin(320, 240)) {
            frame.canvas().draw(block, 0, 0);
        }

        assertEquals(revision, block.revision());
        assertEquals(1, mesh.uploads.size());
    }

    @Test
    void changedContentIsUploadedAgain() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage a = layer.vanilla(A);
        GuiQuadBlock block = layer.quadBlock();
        block.rect(a, 0, 0, 4, 4, 0, 0, 1, 1, 0xFFFFFFFF);
        RecordingRenderApi.RecordingMesh mesh = meshOf(block, 0);
        assertEquals(1, mesh.uploads.size());

        block.rect(a, 4, 4, 4, 4, 0, 0, 1, 1, 0xFFFFFFFF);
        meshOf(block, 0);
        assertEquals(2, mesh.uploads.size());

        block.invalidate();
        meshOf(block, 0);
        assertEquals(3, mesh.uploads.size());
    }

    @Test
    void clearingAndRefillingReusesTheMeshAndClosesTheRest() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage a = layer.vanilla(A);
        GuiImage b = layer.vanilla(B);
        GuiQuadBlock block = layer.quadBlock();
        block.rect(a, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);
        block.rect(b, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);
        RecordingRenderApi.RecordingMesh first = meshOf(block, 0);
        RecordingRenderApi.RecordingMesh second = meshOf(block, 1);

        block.clear();
        block.rect(a, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);

        assertSame(first, meshOf(block, 0));
        assertEquals(1, second.closes);
        assertEquals(2, first.uploads.size());
        assertEquals(1, block.quadCount());
    }

    @Test
    void anEmptyBlockDrawsNothing() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiQuadBlock block = layer.quadBlock();

        try (GuiFrame frame = layer.begin(320, 240)) {
            frame.canvas().draw(block, 0, 0);
        }

        assertTrue(block.isEmpty());
        assertEquals(0, api.draws.size());
    }

    @Test
    void drawnAtAnOffsetWithTheCanvasTransform() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiQuadBlock block = layer.quadBlock();
        block.rect(layer.vanilla(A), 0, 0, 4, 4, 0, 0, 1, 1, 0xFFFFFFFF);

        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.translate(3, 4);
            canvas.draw(block, 10, 20);
        }

        assertEquals(1, api.draws.size());
        assertArrayEquals(new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 13, 24, 0, 1},
                (float[]) api.draws.get(0).uniforms().get("uModel"));
    }

    @Test
    void closingReleasesTheMeshesAndRefusesFurtherUse() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage a = layer.vanilla(A);
        GuiQuadBlock block = layer.quadBlock();
        block.rect(a, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);
        RecordingRenderApi.RecordingMesh mesh = meshOf(block, 0);

        block.close();

        assertEquals(1, mesh.closes);
        assertThrows(IllegalStateException.class, () -> block.rect(a, 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF));
        assertThrows(IllegalStateException.class, () -> block.quadCount());
    }

    @Test
    void wrappingAnExistingTextureDoesNotCloseIt() {
        RecordingRenderApi api = api();
        Texture texture = api.texture(TextureDesc.of(2, 2, TextureFormat.RGBA8_UNORM));
        GuiImage image = GuiImage.of(texture);

        assertEquals(2, image.width());
        image.close();

        assertEquals(0, ((RecordingRenderApi.RecordingTexture) texture).closes);
    }
}
