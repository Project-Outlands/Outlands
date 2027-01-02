package net.minecraftforge.client.render.gui;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.gui.core.TextLayout;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiTextTest {
    private static final ResourceLocation ASCII = new ResourceLocation("textures/font/ascii.png");

    private static final class FakeSource implements GuiText.Source {
        final Map<Character, Integer> glyphSizes = new HashMap<>();
        final List<Character> nonAscii = new ArrayList<>();
        long version = 1;
        boolean portable = true;
        boolean bidi;
        String measured;
        int invalidations;

        @Override
        public TextLayout.Font font() {
            return new TextLayout.Font() {
                @Override
                public int charWidth(char ch) {
                    if (ch >= 0x80 && !nonAscii.contains(ch)) nonAscii.add(ch);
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
                    return glyphSizes.getOrDefault(ch, 0);
                }
            };
        }

        @Override
        public int stringWidth(String text) {
            measured = text;
            return text.length() * 6;
        }

        @Override
        public boolean bidi() {
            return bidi;
        }

        /** The non-ASCII characters layout asked for, in the order it first met them. */
        String laidOut() {
            StringBuilder order = new StringBuilder();
            for (char ch : nonAscii) order.append(ch);
            return order.toString();
        }

        @Override
        public int fontHeight() {
            return 9;
        }

        @Override
        public long layoutVersion() {
            return version;
        }

        @Override
        public void requirePortable() {
            if (!portable) throw new UnsupportedOperationException("GUI text with font test:modded");
        }

        @Override
        public void invalidate() {
            invalidations++;
        }
    }

    private static RecordingRenderApi api() {
        return new RecordingRenderApi(EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES));
    }

    @Test
    void runsAreCachedPerStringColorAndShadow() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        List<GuiText.Run> first = text.runs("AB", 0xFFFFFFFF, false);
        assertSame(first, text.runs("AB", 0xFFFFFFFF, false));
        assertNotSame(first, text.runs("AB", 0xFF00FF00, false));
        assertNotSame(first, text.runs("AB", 0xFFFFFFFF, true));

        // Both glyphs are on the ascii page, so the string is one run sampling one borrowed vanilla texture.
        assertEquals(1, first.size());
        assertSame(api.imported.get(ASCII), first.get(0).image().texture());
        assertEquals(12, text.width("AB"));
        assertEquals(9, text.fontHeight());
    }

    @Test
    void bidiTextIsMeasuredAndLaidOutInTheOrderVanillaDrawsIt() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        FakeSource source = new FakeSource();
        GuiText text = new GuiText(layer, source);
        String hebrew = "\u05d0\u05d1\u05d2";
        String mixed = hebrew + " 123";
        String arabic = "\u0633\u0644\u0627\u0645";

        assertEquals("123 \u05d2\u05d1\u05d0", FontRenderer.bidiReorderText(mixed), "digits first, Hebrew reversed");
        assertEquals(3, FontRenderer.bidiReorderText(arabic).length(), "four letters shape into three forms");
        assertEquals("plain", FontRenderer.bidiReorderText("plain"));

        text.runs(hebrew, 0xFFFFFFFF, false);
        assertEquals(hebrew, source.laidOut());
        text.width(mixed);
        assertEquals(mixed, source.measured);
        long misses = layer.diagnostics().textMisses();
        text.runs(hebrew, 0xFFFFFFFF, false);
        assertEquals(misses, layer.diagnostics().textMisses(), "the same flag reuses the run");

        source.nonAscii.clear();
        source.bidi = true;
        text.runs(hebrew, 0xFFFFFFFF, false);
        assertEquals(misses + 1, layer.diagnostics().textMisses(), "the flag is part of what a run is cached for");
        assertEquals(FontRenderer.bidiReorderText(hebrew), source.laidOut());
        text.width(mixed);
        assertEquals("123 \u05d2\u05d1\u05d0", source.measured);

        source.nonAscii.clear();
        text.runs("\u00a7a" + hebrew, 0xFFFFFFFF, false);
        assertEquals("\u00a7a\u05d2\u05d1\u05d0", FontRenderer.bidiReorderText("\u00a7a" + hebrew),
                "the code stays in front and the letters are reversed");
        assertEquals("\u05d2\u05d1\u05d0", source.laidOut(), "layout measures the letters in that order");

        source.nonAscii.clear();
        text.runs(arabic, 0xFFFFFFFF, false);
        assertEquals(FontRenderer.bidiReorderText(arabic), source.laidOut());
    }

    @Test
    void decorationsSampleTheLayersWhiteImage() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        List<GuiText.Run> runs = text.runs("\u00a7nA", 0xFFFFFFFF, false);
        assertEquals(2, runs.size());
        assertSame(api.imported.get(ASCII), runs.get(0).image().texture());
        assertSame(layer.white().texture(), runs.get(1).image().texture());
    }

    @Test
    void evictionClosesTheOldestMeshes() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        RecordingRenderApi.RecordingMesh oldest =
                (RecordingRenderApi.RecordingMesh) text.runs("s0", 0xFFFFFFFF, false).get(0).mesh();
        for (int index = 1; index <= 256; index++) {
            text.runs("s" + index, 0xFFFFFFFF, false);
        }

        assertEquals(1, oldest.closes);
        assertEquals(1, text.runs("later", 0xFFFFFFFF, false).size());
    }

    @Test
    void aLayoutVersionChangeDropsTheCache() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        FakeSource source = new FakeSource();
        GuiText text = new GuiText(layer, source);

        List<GuiText.Run> first = text.runs("A", 0xFFFFFFFF, false);
        RecordingRenderApi.RecordingMesh mesh = (RecordingRenderApi.RecordingMesh) first.get(0).mesh();

        source.version = 2;
        List<GuiText.Run> second = text.runs("A", 0xFFFFFFFF, false);

        assertNotSame(first, second);
        assertEquals(1, mesh.closes);
    }

    @Test
    void aNonPortableFontIsRefusedUntilItChanges() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        FakeSource source = new FakeSource();
        source.portable = false;
        GuiText text = new GuiText(layer, source);

        assertThrows(UnsupportedOperationException.class, () -> text.runs("A", 0xFFFFFFFF, false));

        source.portable = true;
        assertEquals(1, text.runs("A", 0xFFFFFFFF, false).size());
    }

    @Test
    void missingGlyphsAreDiagnosedOnce() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        assertTrue(text.runs("\u4e2d", 0xFFFFFFFF, false).isEmpty());
        assertTrue(text.runs("\u4e2d", 0xFFFFFFFF, false).isEmpty());

        assertEquals(Set.of('\u4e2d'), text.missingGlyphs());
    }

    @Test
    void aReloadDropsTheCacheAndTheDiagnostics() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        FakeSource source = new FakeSource();
        GuiText text = new GuiText(layer, source);

        RecordingRenderApi.RecordingMesh mesh =
                (RecordingRenderApi.RecordingMesh) text.runs("\u4e2dA", 0xFFFFFFFF, false).get(0).mesh();
        text.onResourceManagerReload();

        assertEquals(1, mesh.closes);
        assertEquals(1, source.invalidations);
        assertTrue(text.missingGlyphs().isEmpty());
    }

    @Test
    void obfuscatedStringsAreRebuiltEveryFrame() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        List<GuiText.Run> first = text.runs("\u00a7kA", 0xFFFFFFFF, false);
        assertSame(first, text.runs("\u00a7kA", 0xFFFFFFFF, false));

        api.frameView = new FrameView(2, 0.0, 0.0f, 0.0f, new Rect(0, 0, 1920, 1080), null, null);
        assertNotSame(first, text.runs("\u00a7kA", 0xFFFFFFFF, false));
    }

    @Test
    void drawingUsesTheCanvasTransform() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = new GuiText(layer, new FakeSource());

        try (GuiFrame frame = layer.begin(320, 240)) {
            GuiCanvas canvas = frame.canvas();
            canvas.translate(10, 20);
            text.draw(canvas, "A", 5.0f, 6.0f, 0xFFFFFFFF, false);
        }

        assertEquals(1, api.draws.size());
        assertArrayEquals(new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 15, 26, 0, 1},
                (float[]) api.draws.get(0).uniforms().get("uModel"));
    }

    @Test
    void closingTheLayerClosesTheTextCache() {
        RecordingRenderApi api = api();
        GuiLayer layer = new GuiLayer(api);
        GuiText text = layer.text();
        assertSame(text, layer.text());

        layer.close();
        assertThrows(IllegalStateException.class, () -> text.runs("A", 0xFFFFFFFF, false));
    }
}
