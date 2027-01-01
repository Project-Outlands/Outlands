package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextLayoutTest {
    private static final float EPSILON = 1e-5f;

    private static final class FakeFont implements TextLayout.Font {
        final Map<Character, Integer> widths = new HashMap<>();
        final Map<Character, Integer> glyphSizes = new HashMap<>();
        boolean unicode;
        int fontHeight = 9;

        @Override
        public int charWidth(char ch) {
            if (ch == ' ' || ch == 160) return 4;
            if (ch == '\u00a7') return -1;
            return widths.getOrDefault(ch, 6);
        }

        @Override
        public int fontHeight() {
            return fontHeight;
        }

        @Override
        public boolean unicode() {
            return unicode;
        }

        @Override
        public int unicodeGlyphSize(char ch) {
            return glyphSizes.getOrDefault(ch, 0);
        }
    }

    private record Quad(int texture, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                        float u0, float v0, float u1, float v1, int argb) {}

    private static final class Recorder implements TextLayout.Sink {
        final List<Quad> quads = new ArrayList<>();
        final List<Character> missing = new ArrayList<>();

        @Override
        public void quad(int texture, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                         float u0, float v0, float u1, float v1, int argb) {
            quads.add(new Quad(texture, x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1, argb));
        }

        @Override
        public void missing(char ch) {
            missing.add(ch);
        }
    }

    private static Recorder layout(String text, int argb, boolean shadow, FakeFont font, long seed) {
        Recorder recorder = new Recorder();
        TextLayout.layout(text, argb, shadow, font, new Random(seed), recorder);
        return recorder;
    }

    private static Recorder layout(String text, FakeFont font) {
        return layout(text, 0xFFFFFFFF, false, font, 0L);
    }

    @Test
    void asciiGlyphsUseTheirPageCellAndAdvanceByTheirWidth() {
        Recorder recorder = layout("AB", new FakeFont());
        assertEquals(2, recorder.quads.size());

        Quad a = recorder.quads.get(0);
        assertEquals(TextLayout.ASCII, a.texture());
        assertEquals(0.0f, a.x0(), EPSILON);
        assertEquals(0.0f, a.y0(), EPSILON);
        assertEquals(4.99f, a.x1(), EPSILON);
        assertEquals(7.99f, a.y2(), EPSILON);
        // 'A' is cell 65 of the 16x16 grid: column 1, row 4.
        assertEquals(8.0f / 128.0f, a.u0(), EPSILON);
        assertEquals(32.0f / 128.0f, a.v0(), EPSILON);
        assertEquals((8.0f + 4.99f) / 128.0f, a.u1(), EPSILON);
        assertEquals((32.0f + 7.99f) / 128.0f, a.v1(), EPSILON);

        Quad b = recorder.quads.get(1);
        assertEquals(6.0f, b.x0(), EPSILON);
        assertEquals(16.0f / 128.0f, b.u0(), EPSILON);
    }

    @Test
    void spaceAndNbspAdvanceWithoutDrawing() {
        Recorder recorder = layout("A B\u00a0C", new FakeFont());
        assertEquals(3, recorder.quads.size());
        assertEquals(0.0f, recorder.quads.get(0).x0(), EPSILON);
        // 'B' follows 'A' and a space; 'C' follows 'B' and a no-break space.
        assertEquals(6.0f + 4.0f, recorder.quads.get(1).x0(), EPSILON);
        assertEquals(6.0f + 4.0f + 6.0f + 4.0f, recorder.quads.get(2).x0(), EPSILON);
        assertTrue(recorder.missing.isEmpty());
    }

    @Test
    void colorCodesEmitOpaqueGreenBlackAndWhite() {
        Recorder colored = layout("\u00a7aA\u00a70B\u00a7fC", new FakeFont());
        assertEquals(List.of(0xFF55FF55, 0xFF000000, 0xFFFFFFFF),
                colored.quads.stream().map(Quad::argb).toList());
    }

    @Test
    void formattedGlyphsAndShadowsKeepBaseAlphaAndResetRestoresBaseRgb() {
        Recorder recorder = layout("\u00a7cA\u00a7rB", 0x80123456, true, new FakeFont(), 0L);
        // Shadow then face for each glyph: first the red palette entry, then the caller's own color.
        assertEquals(List.of(0x803F1515, 0x80FF5555, 0x80040D15, 0x80123456),
                recorder.quads.stream().map(Quad::argb).toList());
    }

    @Test
    void anUnknownCodeReadsAsTheLastColorAndResetsTheStyles() {
        Recorder recorder = layout("\u00a7l\u00a7zA", 0x80123456, false, new FakeFont(), 0L);
        assertEquals(1, recorder.quads.size());
        assertEquals(0x80FFFFFF, recorder.quads.get(0).argb());
    }

    @Test
    void rgbOnlyBaseColorsBecomeOpaque() {
        Recorder recorder = layout("A\u00a70B\u00a7rC", 0x123456, false, new FakeFont(), 0L);
        assertEquals(List.of(0xFF123456, 0xFF000000, 0xFF123456),
                recorder.quads.stream().map(Quad::argb).toList());
    }

    @Test
    void shadowDrawsADarkenedCopyOnePixelDownAndRight() {
        Recorder recorder = layout("A", 0xFFFFFFFF, true, new FakeFont(), 0L);
        assertEquals(2, recorder.quads.size());

        Quad shadow = recorder.quads.get(0);
        assertEquals(1.0f, shadow.x0(), EPSILON);
        assertEquals(1.0f, shadow.y0(), EPSILON);
        assertEquals(0xFF3F3F3F, shadow.argb());

        Quad glyph = recorder.quads.get(1);
        assertEquals(0.0f, glyph.x0(), EPSILON);
        assertEquals(0.0f, glyph.y0(), EPSILON);
        assertEquals(0xFFFFFFFF, glyph.argb());
    }

    @Test
    void boldAddsACopyOneStepRightAndOnePixelOfAdvance() {
        Recorder recorder = layout("\u00a7lAB", new FakeFont());
        assertEquals(4, recorder.quads.size());
        assertEquals(0.0f, recorder.quads.get(0).x0(), EPSILON);
        assertEquals(1.0f, recorder.quads.get(1).x0(), EPSILON);
        // 'A' advances by its width plus the bold pixel.
        assertEquals(7.0f, recorder.quads.get(2).x0(), EPSILON);
        assertEquals(8.0f, recorder.quads.get(3).x0(), EPSILON);
    }

    @Test
    void unicodeGlyphsStepByHalfAPixelForBoldAndInsideTheShadow() {
        FakeFont font = new FakeFont();
        font.unicode = true;
        font.glyphSizes.put('A', 0x35);

        Recorder recorder = layout("\u00a7lA", 0xFFFFFFFF, true, font, 0L);
        assertEquals(4, recorder.quads.size());
        // Shadow copy, nudged half a pixel back; the glyph itself; the bold shadow; the bold copy.
        assertEquals(0.5f, recorder.quads.get(0).x0(), EPSILON);
        assertEquals(0.5f, recorder.quads.get(0).y0(), EPSILON);
        assertEquals(0.0f, recorder.quads.get(1).x0(), EPSILON);
        assertEquals(1.0f, recorder.quads.get(2).x0(), EPSILON);
        assertEquals(0.5f, recorder.quads.get(2).y0(), EPSILON);
        assertEquals(0.5f, recorder.quads.get(3).x0(), EPSILON);
        assertEquals(0.0f, recorder.quads.get(3).y0(), EPSILON);
    }

    @Test
    void italicSkewsTheTopEdgeToTheRight() {
        Recorder recorder = layout("\u00a7oA", new FakeFont());
        Quad quad = recorder.quads.get(0);
        assertEquals(1.0f, quad.x0(), EPSILON);
        assertEquals(5.99f, quad.x1(), EPSILON);
        assertEquals(-1.0f, quad.x3(), EPSILON);
        assertEquals(3.99f, quad.x2(), EPSILON);
    }

    @Test
    void underlineAndStrikethroughUseTheWhiteImage() {
        Recorder underline = layout("\u00a7nA", new FakeFont());
        assertEquals(2, underline.quads.size());
        Quad line = underline.quads.get(1);
        assertEquals(TextLayout.WHITE, line.texture());
        assertEquals(0.0f, line.x0(), EPSILON);
        assertEquals(8.0f, line.y0(), EPSILON);
        assertEquals(6.0f, line.x1(), EPSILON);
        assertEquals(9.0f, line.y2(), EPSILON);

        Recorder strike = layout("\u00a7mA", new FakeFont());
        Quad middle = strike.quads.get(1);
        assertEquals(TextLayout.WHITE, middle.texture());
        assertEquals(3.5f, middle.y0(), EPSILON);
        assertEquals(4.5f, middle.y2(), EPSILON);
    }

    @Test
    void obfuscatedTextIsDeterministicPerSeedAndKeepsTheAdvance() {
        FakeFont font = new FakeFont();
        Recorder first = layout("\u00a7kAB", font);
        Recorder second = layout("\u00a7kAB", font);
        Recorder other = layout("\u00a7kAB", 0xFFFFFFFF, false, font, 1234L);

        assertEquals(2, first.quads.size());
        assertEquals(first.quads, second.quads);
        assertEquals(6.0f, first.quads.get(1).x0(), EPSILON);
        assertNotEquals(first.quads.get(0).u0(), other.quads.get(0).u0());
    }

    @Test
    void unicodeGlyphsUseHalfScaleCellsOfTheirPage() {
        FakeFont font = new FakeFont();
        font.glyphSizes.put('\u4e2d', 0x35);
        font.widths.put('\u4e2d', 2);

        Recorder recorder = layout("\u4e2d", font);
        assertEquals(1, recorder.quads.size());
        Quad quad = recorder.quads.get(0);
        assertEquals(TextLayout.unicodePage(78), quad.texture());
        // Start column 3, last column 5: 2.98 texels wide, drawn at half scale.
        assertEquals(1.49f, quad.x1(), EPSILON);
        assertEquals(211.0f / 256.0f, quad.u0(), EPSILON);
        assertEquals(32.0f / 256.0f, quad.v0(), EPSILON);
        assertEquals((211.0f + 2.98f) / 256.0f, quad.u1(), EPSILON);
        assertEquals((32.0f + 15.98f) / 256.0f, quad.v1(), EPSILON);
        assertTrue(recorder.missing.isEmpty());
    }

    @Test
    void glyphsOnNoPageAreReportedAndSkipped() {
        Recorder recorder = layout("\u4e2dA", new FakeFont());
        assertEquals(1, recorder.quads.size());
        assertEquals(List.of('\u4e2d'), recorder.missing);
    }

    @Test
    void aTrailingSectionSignIsSkipped() {
        Recorder recorder = layout("A\u00a7", new FakeFont());
        assertEquals(1, recorder.quads.size());
        assertTrue(recorder.missing.isEmpty());
    }
}
