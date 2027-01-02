package net.minecraftforge.client.render.gui.core;

import java.util.Random;

/**
 * Vanilla-format text layout: format codes, shadow, bold, italic, underline, strikethrough and obfuscation turned
 * into textured quads.
 *
 * <p>It knows vanilla's atlas arithmetic - the 16x16 cell grid of the ascii page and the half-scale glyph cells of
 * the unicode pages - and nothing about Minecraft or GL, so it is offline testable. Metrics, the unicode flag and the
 * glyph sizes come from a {@link Font}.</p>
 *
 * <p>Quads reach the {@link Sink} in draw order, with corners top-left, top-right, bottom-right, bottom-left and UVs
 * running from the glyph cell's top-left corner to its bottom-right one - the layout {@link QuadBatch} writes.</p>
 */
public final class TextLayout {
    /** Vanilla's ascii page, as one cell per character: the index is the cell in the page's 16x16 grid. */
    private static final String ASCII_CHARS = "\u00c0\u00c1\u00c2\u00c8\u00ca\u00cb\u00cd\u00d3\u00d4\u00d5\u00da\u00df"
            + "\u00e3\u00f5\u011f\u0130\u0131\u0152\u0153\u015e\u015f\u0174\u0175\u017e\u0207\u0000\u0000\u0000\u0000\u0000\u0000\u0000"
            + " !\"#$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_`abcdefghijklmnopqrstuvwxyz{|}~\u0000"
            + "\u00c7\u00fc\u00e9\u00e2\u00e4\u00e0\u00e5\u00e7\u00ea\u00eb\u00e8\u00ef\u00ee\u00ec\u00c4\u00c5\u00c9\u00e6\u00c6"
            + "\u00f4\u00f6\u00f2\u00fb\u00f9\u00ff\u00d6\u00dc\u00f8\u00a3\u00d8\u00d7\u0192\u00e1\u00ed\u00f3\u00fa\u00f1\u00d1"
            + "\u00aa\u00ba\u00bf\u00ae\u00ac\u00bd\u00bc\u00a1\u00ab\u00bb\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555"
            + "\u2563\u2551\u2557\u255d\u255c\u255b\u2510\u2514\u2534\u252c\u251c\u2500\u253c\u255e\u255f\u255a\u2554\u2569\u2566"
            + "\u2560\u2550\u256c\u2567\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256b\u256a\u2518\u250c\u2588\u2584\u258c\u2590"
            + "\u2580\u03b1\u03b2\u0393\u03c0\u03a3\u03c3\u03bc\u03c4\u03a6\u0398\u03a9\u03b4\u221e\u2205\u2208\u2229\u2261\u00b1"
            + "\u2265\u2264\u2320\u2321\u00f7\u2248\u00b0\u2219\u00b7\u221a\u207f\u00b2\u25a0\u0000";
    private static final String FORMAT_CODES = "0123456789abcdefklmnor";
    private static final char SECTION = '\u00a7';
    private static final char NBSP = 160;

    /** The ascii page: 16x16 cells of 8x8 texels in a 128x128 texture, indexed by {@link #asciiIndex(char)}. */
    public static final int ASCII = 0;
    /** The 1x1 white image, used by underline and strikethrough. */
    public static final int WHITE = 1;
    /** The first unicode page; page {@code p} is {@link #unicodePage(int)}. */
    public static final int UNICODE_PAGE_0 = 2;

    private TextLayout() {}

    /** The texture id of unicode page {@code page}, for a {@link Sink}. */
    public static int unicodePage(int page) {
        return UNICODE_PAGE_0 + page;
    }

    /** The cell of the ascii page that holds {@code ch}, or -1 when the glyph is not on it. */
    public static int asciiIndex(char ch) {
        return ASCII_CHARS.indexOf(ch);
    }

    /** What the layout needs to know about the active font. */
    public interface Font {
        /** The advance vanilla would use, in logical pixels - {@code FontRenderer.getCharWidth}. */
        int charWidth(char ch);

        /** {@code FontRenderer.FONT_HEIGHT}. */
        int fontHeight();

        /** Whether every glyph comes from a unicode page, as vanilla's unicode flag does. */
        boolean unicode();

        /**
         * The packed size of a unicode glyph, as {@code font/glyph_sizes.bin} stores it: the high nibble is the
         * first column, the low nibble the last one. Zero means the glyph is on no page at all.
         */
        int unicodeGlyphSize(char ch);
    }

    /** Receives the quads in draw order, and the glyphs that could not be drawn. */
    public interface Sink {
        /**
         * One quad: corners top-left, top-right, bottom-right, bottom-left, UVs from the cell's top-left corner to
         * its bottom-right one.
         */
        void quad(int texture, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                  float u0, float v0, float u1, float v1, int argb);

        /** A glyph that is on neither the ascii page nor a unicode page. It is skipped, never drawn. */
        void missing(char ch);
    }

    /**
     * Lays out {@code text} the way vanilla draws it: the string is emitted left to right from the origin, with the
     * shadow copy one pixel down and to the right, and a bold copy one step further right.
     *
     * @param argb   the base color; an {@code 0xRRGGBB} value is treated as opaque, as vanilla does
     * @param shadow whether to emit the darkened shadow copy as well
     * @param random the source of obfuscated glyphs; pass a per-frame instance so they keep changing
     */
    public static void layout(String text, int argb, boolean shadow, Font font, Random random, Sink sink) {
        if (text == null) throw new NullPointerException("text");
        if (font == null) throw new NullPointerException("font");
        if (random == null) throw new NullPointerException("random");
        if (sink == null) throw new NullPointerException("sink");

        int opaqueBase = (argb & 0xFF000000) == 0 ? argb | 0xFF000000 : argb;
        int alpha = opaqueBase >>> 24;
        int currentColor = opaqueBase;
        float posX = 0.0f;
        boolean bold = false;
        boolean italic = false;
        boolean underline = false;
        boolean strikethrough = false;
        boolean obfuscated = false;

        int index = 0;
        while (index < text.length()) {
            char ch = text.charAt(index);
            if (ch == SECTION) {
                if (index + 1 >= text.length()) {
                    // A trailing section sign has no code to read, and vanilla advances past it without drawing.
                    index++;
                    continue;
                }
                int code = FORMAT_CODES.indexOf(Character.toLowerCase(text.charAt(index + 1)));
                if (code < 16) {
                    // Vanilla resets the styles for every color code, and reads an unknown code as the last color.
                    bold = false;
                    italic = false;
                    underline = false;
                    strikethrough = false;
                    obfuscated = false;
                    currentColor = GuiColor.withAlpha(colorCode(code < 0 ? 15 : code), alpha);
                } else if (code == 16) {
                    obfuscated = true;
                } else if (code == 17) {
                    bold = true;
                } else if (code == 18) {
                    strikethrough = true;
                } else if (code == 19) {
                    underline = true;
                } else if (code == 20) {
                    italic = true;
                } else if (code == 21) {
                    bold = false;
                    italic = false;
                    underline = false;
                    strikethrough = false;
                    obfuscated = false;
                    currentColor = opaqueBase;
                }
                index += 2;
                continue;
            }

            int width = font.charWidth(ch);
            char glyph = ch;
            if (obfuscated && asciiIndex(ch) >= 0) {
                glyph = randomAsciiChar(font, random, width);
            }
            boolean unicode = font.unicode() || asciiIndex(glyph) < 0;
            // Vanilla steps a unicode glyph by half a pixel, both for the bold copy and inside the shadow copy.
            float boldStep = unicode ? 0.5f : 1.0f;
            float shadowNudge = unicode ? -0.5f : 0.0f;
            float boldShadowX = unicode ? 1.0f : 2.0f;
            float italicOffset = italic ? 1.0f : 0.0f;
            int shadowColor = darken(currentColor);

            if (shadow) {
                emitGlyph(sink, font, glyph, posX + 1.0f + shadowNudge, 1.0f + shadowNudge, italicOffset, shadowColor);
            }
            emitGlyph(sink, font, glyph, posX, 0.0f, italicOffset, currentColor);
            if (bold) {
                if (shadow) {
                    emitGlyph(sink, font, glyph, posX + boldShadowX, 1.0f + shadowNudge, italicOffset, shadowColor);
                }
                emitGlyph(sink, font, glyph, posX + boldStep, 0.0f, italicOffset, currentColor);
            }

            float advance = width + (bold ? 1 : 0);
            if (shadow) {
                emitDecorations(sink, font, posX + 1.0f, 1.0f, advance, underline, strikethrough, shadowColor);
            }
            emitDecorations(sink, font, posX, 0.0f, advance, underline, strikethrough, currentColor);
            posX += advance;
            index++;
        }
    }

    private static char randomAsciiChar(Font font, Random random, int width) {
        char candidate = ASCII_CHARS.charAt(random.nextInt(ASCII_CHARS.length()));
        for (int attempt = 1; attempt < ASCII_CHARS.length() && font.charWidth(candidate) != width; attempt++) {
            candidate = ASCII_CHARS.charAt(random.nextInt(ASCII_CHARS.length()));
        }
        return candidate;
    }

    private static void emitGlyph(Sink sink, Font font, char ch, float x, float y, float italicOffset, int argb) {
        if (ch == ' ' || ch == NBSP) return; // vanilla draws nothing for these and only advances
        int index = asciiIndex(ch);
        if (index >= 0 && !font.unicode()) {
            float u = (index % 16) * 8.0f;
            float v = (index / 16) * 8.0f;
            float glyphWidth = font.charWidth(ch) - 1.01f;
            sink.quad(ASCII,
                    x + italicOffset, y, x + glyphWidth + italicOffset, y,
                    x + glyphWidth - italicOffset, y + 7.99f, x - italicOffset, y + 7.99f,
                    u / 128.0f, v / 128.0f, (u + glyphWidth) / 128.0f, (v + 7.99f) / 128.0f, argb);
            return;
        }
        int size = font.unicodeGlyphSize(ch) & 0xFF;
        if (size == 0) {
            sink.missing(ch);
            return;
        }
        int start = size >>> 4;
        int end = (size & 15) + 1;
        float u = (ch % 16) * 16.0f + start;
        float v = ((ch & 255) / 16) * 16.0f;
        float glyphWidth = end - start - 0.02f;
        sink.quad(unicodePage(ch / 256),
                x + italicOffset, y, x + glyphWidth / 2.0f + italicOffset, y,
                x + glyphWidth / 2.0f - italicOffset, y + 7.99f, x - italicOffset, y + 7.99f,
                u / 256.0f, v / 256.0f, (u + glyphWidth) / 256.0f, (v + 15.98f) / 256.0f, argb);
    }

    private static void emitDecorations(Sink sink, Font font, float x, float y, float width,
                                        boolean underline, boolean strikethrough, int argb) {
        float height = font.fontHeight();
        if (underline) {
            sink.quad(WHITE, x, y + height - 1.0f, x + width, y + height - 1.0f,
                    x + width, y + height, x, y + height, 0.0f, 0.0f, 1.0f, 1.0f, argb);
        }
        if (strikethrough) {
            float middle = y + height / 2.0f;
            sink.quad(WHITE, x, middle - 1.0f, x + width, middle - 1.0f,
                    x + width, middle, x, middle, 0.0f, 0.0f, 1.0f, 1.0f, argb);
        }
    }

    /** Vanilla's shadow color: a quarter of the brightness, keeping the alpha. */
    public static int darken(int argb) {
        return (argb & 0xFCFCFC) >> 2 | argb & 0xFF000000;
    }

    /** Vanilla's palette entry, as {@code 0xRRGGBB}. */
    public static int colorCode(int index) {
        int j = (index >> 3 & 1) * 85;
        int k = (index >> 2 & 1) * 170 + j;
        int l = (index >> 1 & 1) * 170 + j;
        int i = (index & 1) * 170 + j;
        if (index == 6) k += 85;
        int r = index >= 16 ? k / 4 : k;
        int g = index >= 16 ? l / 4 : l;
        int b = index >= 16 ? i / 4 : i;
        return (r & 0xFF) << 16 | (g & 0xFF) << 8 | (b & 0xFF);
    }
}
