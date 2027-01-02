package net.minecraftforge.client.render.gui;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ownership of layer handles, as distinct from Minecraft's underlying images. */
class GuiLayerTest {
    private static final ResourceLocation PANEL = new ResourceLocation("test", "panel");

    private static RecordingRenderApi api() {
        return new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES));
    }

    private static RecordingRenderApi.RecordingTexture textureOf(GuiImage image) {
        return (RecordingRenderApi.RecordingTexture) image.texture();
    }

    @Test
    void closingOneLayerReleasesOnlyItsHandles() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage borrowed = layer.vanilla(PANEL);
        GuiImage white = layer.white();
        RecordingRenderApi.RecordingTexture borrowedTexture = textureOf(borrowed);
        RecordingRenderApi.RecordingTexture whiteTexture = textureOf(white);

        try (GuiLayer other = new GuiLayer(api)) {
            RecordingRenderApi.RecordingTexture otherView = textureOf(other.vanilla(PANEL));
            assertNotSame(borrowedTexture, otherView);
            borrowed.close(); // a caller does not own the layer's handle
            assertEquals(0, borrowedTexture.closes);
            layer.close();
            layer.close();
            assertEquals(1, borrowedTexture.closes);
            assertEquals(1, whiteTexture.closes);
            assertEquals(1, api.programs.getFirst().closes);
            assertEquals(0, otherView.closes);
            assertEquals(0, api.programs.getLast().closes);
        }
        assertEquals(1, api.programs.getLast().closes);
    }

    @Test
    void retainedImagesKeepTheirLiveViewAcrossReload() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage first = layer.vanilla(PANEL);
        RecordingRenderApi.RecordingTexture borrowedTexture = textureOf(first);

        layer.onResourceManagerReload(null);

        assertEquals(0, borrowedTexture.closes);
        GuiImage second = layer.vanilla(PANEL);
        assertSame(first, second);
        assertSame(borrowedTexture, second.texture());
        assertEquals(1, api.textures.size(), "reload needs no new lease");
        layer.close();
        layer.onResourceManagerReload(null);
        assertEquals(1, borrowedTexture.closes);
    }

    @Test
    void ownedImagesStayWithTheCaller() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage owned = layer.owned(4, 4);
        RecordingRenderApi.RecordingTexture ownedTexture = textureOf(owned);

        layer.close();
        assertEquals(0, ownedTexture.closes);

        owned.close();
        assertEquals(1, ownedTexture.closes);
    }

    @Test
    void programMultipliesViewProjectionByModel() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        // The canvas relies on this order: the batch path bakes the transform into its vertices and passes an
        // identity uModel, the retained path passes the transform as uModel, and both pass the bare projection as
        // uViewProj. Folding the transform into uViewProj as well would apply it twice.
        String vertex = layer.program().desc().sources().get(Stage.VERTEX);
        assertTrue(vertex.contains("uViewProj * uModel * vec4(position, 1.0)"), vertex);
    }

    @Test
    void closingTwiceIsHarmless() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiImage white = layer.white();
        RecordingRenderApi.RecordingTexture whiteTexture = textureOf(white);

        layer.close();
        layer.close();

        assertEquals(1, whiteTexture.closes);
    }

    @Test
    void sharedLayerIsReusedUntilItIsClosed() {
        RecordingRenderApi api = api();
        RenderApis.install(api);
        try {
            GuiLayer first = GuiLayer.shared();
            assertSame(first, GuiLayer.shared());

            first.close();
            GuiLayer second = GuiLayer.shared();
            assertNotSame(first, second);
            second.close();
        } finally {
            RenderApis.uninstall();
        }
    }

    @Test
    void sharedLayerFollowsTheInstalledBackend() {
        RecordingRenderApi first = api();
        RecordingRenderApi second = api();
        RenderApis.install(first);
        try {
            GuiLayer layer = GuiLayer.shared();
            RenderApis.install(second);
            GuiLayer replaced = GuiLayer.shared();
            assertNotSame(layer, replaced);
            assertSame(second, replaced.api());
            assertEquals(1, first.programs.getFirst().closes);
            GuiLayer.closeShared(first);
            assertEquals(0, second.programs.getFirst().closes);
            GuiLayer.closeShared(second);
            assertEquals(1, second.programs.getFirst().closes);
        } finally {
            RenderApis.uninstall();
        }
    }
}
