package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Content;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GuiOffscreenTest {
    private static RecordingRenderApi api() {
        return new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES));
    }

    @Test
    void theScopeDrawsIntoAClearingPassOnTheOffscreenTarget() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiOffscreen offscreen = layer.offscreen(64, 32);

        assertEquals(64, offscreen.width());
        assertEquals(32, offscreen.height());

        try (GuiFrame frame = offscreen.begin(64, 32)) {
            frame.canvas().fillRect(0, 0, 4, 4);
        }

        assertEquals(1, api.passes.size());
        PassDesc desc = api.passes.get(0).desc();
        assertSame(api.targets.get(0), desc.target());
        assertNull(desc.target().desc().depth());
        assertEquals(1, desc.ops().size());
        assertEquals(Content.CLEAR, desc.ops().get(0).content());
        assertEquals(1, api.draws.size());
        assertSame(api.passes.get(0), api.draws.get(0).pass());
        // The image wraps the target's colour attachment, so any canvas can draw what was rendered.
        assertSame(api.textures.get(0), offscreen.image().texture());
    }

    @Test
    void depthIsAttachmentOnlyClearedEveryTimeAndReleasedWithTheColourImage() {
        RecordingRenderApi api = api();
        try (GuiLayer layer = new GuiLayer(api)) {
            GuiOffscreen offscreen = layer.offscreenWithDepth(64, 32);
            var attachments = api.targets.getFirst().desc();
            var color = (RecordingRenderApi.RecordingTexture) attachments.colors().getFirst();
            var depth = (RecordingRenderApi.RecordingTexture) attachments.depth();
            try (offscreen) {
                assertEquals(1, layer.diagnostics().openOffscreens());
                assertEquals(2, api.textures.size());
                assertSame(offscreen.image().texture(), color);
                assertEquals(TextureFormat.DEPTH32, depth.desc().format());
                assertEquals(64, depth.desc().width());
                assertEquals(32, depth.desc().height());
                assertFalse(depth.desc().sampled());
                for (int i = 0; i < 2; i++) {
                    try (GuiFrame frame = offscreen.begin(16, 8)) {
                        var ops = frame.pass().desc().ops();
                        assertEquals(2, ops.size());
                        assertSame(depth, ops.getLast().target());
                        assertEquals(Content.CLEAR, ops.getLast().content());
                        assertEquals(1.0f, ops.getLast().clearValue()[0]);
                    }
                }
            }
            offscreen.close();
            assertEquals(0, layer.diagnostics().openOffscreens());
            assertEquals(1, api.targets.getFirst().closes);
            assertEquals(1, color.closes);
            assertEquals(1, depth.closes);
        }
    }

    @Test
    void rejectingTheDepthImageOrTheCombinationReleasesWhatWasAcquired() {
        for (boolean rejectDepth : new boolean[] {true, false}) {
            var api = new RecordingRenderApi(CapabilityGroup.CORE) {
                @Override public Texture texture(TextureDesc desc) {
                    if (rejectDepth && desc.format() == TextureFormat.DEPTH32) throw new UnsupportedOperationException();
                    return super.texture(desc);
                }

                @Override public Target target(TargetDesc desc) { throw new UnsupportedOperationException(); }
            };
            try (var layer = new GuiLayer(api)) {
                assertThrows(UnsupportedOperationException.class, () -> layer.offscreenWithDepth(16, 16));
                assertEquals(0, layer.diagnostics().openOffscreens());
                assertEquals(rejectDepth ? 1 : 2, api.textures.size());
                for (var texture : api.textures) assertEquals(1, texture.closes);
            }
        }
    }

    @Test
    void theRenderedImageCanBeDrawnByAGuiCanvas() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiOffscreen offscreen = layer.offscreen(32, 32);

        try (GuiFrame frame = offscreen.begin(32, 32)) {
            frame.canvas().fillRect(0, 0, 32, 32);
        }
        try (GuiFrame frame = layer.begin(320, 240)) {
            frame.canvas().quad(offscreen.image(), 0, 0, 64, 64, 0, 0, 1, 1);
        }

        assertEquals(2, api.draws.size());
        assertSame(offscreen.image().texture(), api.draws.get(1).uniforms().get("image"));
    }

    @Test
    void closingReleasesTheTargetAndItsTexture() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiOffscreen offscreen = layer.offscreen(16, 16);

        offscreen.close();
        offscreen.close();

        assertEquals(1, api.targets.get(0).closes);
        assertEquals(1, api.textures.size());
        assertEquals(1, api.textures.getFirst().closes);
        assertThrows(IllegalStateException.class, offscreen::image);
        assertThrows(IllegalStateException.class, () -> offscreen.begin(16, 16));
    }

    @Test
    void dimensionsMustBePositive() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        assertThrows(IllegalArgumentException.class, () -> layer.offscreen(0, 8));
        assertThrows(IllegalArgumentException.class, () -> layer.offscreen(8, -1));
    }
}
