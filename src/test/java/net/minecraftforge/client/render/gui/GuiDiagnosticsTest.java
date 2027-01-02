package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.gui.core.TextLayout;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiDiagnosticsTest {
    private static final class FakeSource implements GuiText.Source {
        @Override
        public TextLayout.Font font() {
            return new TextLayout.Font() {
                @Override
                public int charWidth(char ch) {
                    return ch == ' ' ? 4 : 6;
                }

                @Override
                public int fontHeight() {
                    return 9;
                }

                @Override
                public boolean unicode() {
                    return false;
                }

                @Override
                public int unicodeGlyphSize(char ch) {
                    return 0;
                }
            };
        }

        @Override
        public boolean bidi() {
            return false;
        }

        @Override
        public int stringWidth(String text) {
            return text.length() * 6;
        }

        @Override
        public int fontHeight() {
            return 9;
        }

        @Override
        public long layoutVersion() {
            return 1;
        }

        @Override
        public void requirePortable() {}

        @Override
        public void invalidate() {}
    }

    private static RecordingRenderApi api() {
        return new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES));
    }

    @Test
    void textCountersSeparateHitsFromMissesAndCountEvictions() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        text.runs("A", 0xFFFFFFFF, false);
        text.runs("A", 0xFFFFFFFF, false);
        text.runs("B", 0xFFFFFFFF, false);

        GuiDiagnostics afterTwo = layer.diagnostics();
        assertEquals(1, afterTwo.textHits());
        assertEquals(2, afterTwo.textMisses());
        assertEquals(0, afterTwo.textEvictions());
        assertEquals(2, afterTwo.textEntries());

        for (int index = 0; index < 300; index++) {
            text.runs("s" + index, 0xFFFFFFFF, false);
        }

        GuiDiagnostics afterFlood = layer.diagnostics();
        assertEquals(302, afterFlood.textMisses());
        assertTrue(afterFlood.textEvictions() > 0);
        assertEquals(256, afterFlood.textEntries());

        text.onResourceManagerReload();
        assertEquals(0, layer.diagnostics().textEntries());
    }

    @Test
    void missingGlyphsAreCountedOnce() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        text.runs("\u4e2d", 0xFFFFFFFF, false);
        text.runs("\u4e2d", 0xFFFFFFFF, false);

        assertEquals(1, layer.diagnostics().missingGlyphs());

        text.onResourceManagerReload();
        assertEquals(0, layer.diagnostics().missingGlyphs());
    }

    @Test
    void blockAndOffscreenCountersTrackRebuildsAndOpenObjects() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiQuadBlock block = layer.quadBlock();
        GuiOffscreen offscreen = layer.offscreen(8, 8);

        assertEquals(1, layer.diagnostics().openBlocks());
        assertEquals(1, layer.diagnostics().openOffscreens());

        block.rect(layer.white(), 0, 0, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);
        block.rect(layer.white(), 1, 1, 1, 1, 0, 0, 1, 1, 0xFFFFFFFF);
        block.mesh(0);
        block.mesh(0);

        GuiDiagnostics built = layer.diagnostics();
        assertEquals(1, built.blockBuilds());
        assertEquals(2, built.blockQuads());

        block.invalidate();
        block.mesh(0);
        assertEquals(2, layer.diagnostics().blockBuilds());

        block.close();
        offscreen.close();
        GuiDiagnostics closed = layer.diagnostics();
        assertEquals(0, closed.openBlocks());
        assertEquals(0, closed.openOffscreens());
    }
}
