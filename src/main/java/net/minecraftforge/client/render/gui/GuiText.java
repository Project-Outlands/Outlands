package net.minecraftforge.client.render.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.font.FontRenderers;
import net.minecraftforge.client.render.font.FontRole;
import net.minecraftforge.client.render.gui.core.TextLayout;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Vanilla-font text on the portable GUI layer: one mesh per image a string uses, cached per string.
 *
 * <p>Layout follows vanilla exactly - format codes, shadow, bold, italic, underline, strikethrough, obfuscation and
 * the ascii and unicode atlases - and the meshes are drawn with the GUI program, so text obeys the canvas transform,
 * clip, tint and alpha like every other primitive. The cache is bounded and keyed by the font's layout version, so
 * switching fonts, toggling the unicode flag or reloading resources drops it.</p>
 *
 * <p><b>Bidirectional text follows vanilla.</b> When the font's bidi flag is on, the string is shaped and reordered
 * by the same method vanilla renders with before it is laid out, and the width reported for it is the width of that
 * visual string. The flag is part of what a run is cached for.</p>
 *
 * <p><b>Only the vanilla font is portable.</b> A mod-registered {@code FontRenderer} does not expose its atlas or its
 * layout, so text is refused by name rather than drawn with vanilla glyphs. A mod with its own glyphs builds them
 * itself and pushes them into a {@link GuiQuadBlock}.</p>
 */
public final class GuiText {
    private static final Logger LOGGER = LogManager.getLogger("GuiText");
    private static final int CACHE_SIZE = 256;
    private static final ResourceLocation ASCII_TEXTURE = new ResourceLocation("textures/font/ascii.png");
    private static final ResourceLocation VANILLA_FONT = new ResourceLocation("minecraft", "vanilla");
    private static final ResourceLocation GLYPH_SIZES = new ResourceLocation("font/glyph_sizes.bin");

    /** One image's worth of a laid-out string. The mesh belongs to the cache that handed it out. */
    public record Run(GuiImage image, Mesh mesh) {}

    /** Where the metrics, atlas membership and layout version come from. */
    interface Source {
        TextLayout.Font font();

        int stringWidth(String text);

        int fontHeight();

        /** Whether the font draws text in visual order - vanilla's bidi flag. */
        boolean bidi();

        /** The version of the layout cached meshes were built against; a change invalidates the cache. */
        long layoutVersion();

        /** Refuses by name when the active font cannot be drawn portably. */
        void requirePortable();

        /** Drops what a resource reload invalidated. */
        void invalidate();
    }

    private record Key(String text, int argb, boolean shadow, long version, long seed, boolean bidi) {}

    private final GuiLayer layer;
    private final Source source;
    private final Map<Key, List<Run>> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, List<Run>> eldest) {
            if (size() <= CACHE_SIZE) return false;
            closeRuns(eldest.getValue());
            layer.counters().textEvictions++;
            return true;
        }
    };
    private final Set<Character> missing = new LinkedHashSet<>();
    private long layoutVersion = Long.MIN_VALUE;
    private boolean closed;

    GuiText(GuiLayer layer) {
        this(layer, new VanillaSource());
    }

    GuiText(GuiLayer layer, Source source) {
        this.layer = layer;
        this.source = source;
    }

    /** The width of {@code text} in the current font, in logical pixels. */
    public int width(String text) {
        ensureOpen();
        return source.stringWidth(visual(text));
    }

    /** The text in the order it is drawn: shaped and reordered when the font's bidi flag is on, as vanilla does it. */
    private String visual(String text) {
        return source.bidi() ? FontRenderer.bidiReorderText(text) : text;
    }

    /** The height of a line in the current font, in logical pixels. */
    public int fontHeight() {
        ensureOpen();
        return source.fontHeight();
    }

    /**
     * The meshes of {@code text}, one per image it uses, in draw order.
     *
     * <p>The list is cached per string, color and shadow. The meshes belong to the cache: draw them, do not close
     * them. A string with obfuscated glyphs is rebuilt every frame, because that is what vanilla shows.</p>
     */
    public List<Run> runs(String text, int argb, boolean shadow) {
        ensureOpen();
        if (text == null) throw new NullPointerException("text");
        long version = source.layoutVersion();
        if (version != layoutVersion) {
            // Refuse before touching the cache: a refused call has to keep refusing until the font changes.
            source.requirePortable();
            clearCache();
            layoutVersion = version;
        }
        long seed = obfuscated(text) ? layer.api().frameView().frame() : 0L;
        Key key = new Key(text, argb, shadow, version, seed, source.bidi());
        List<Run> cached = cache.get(key);
        if (cached != null) {
            layer.counters().textHits++;
            return cached;
        }
        List<Run> built = build(text, argb, shadow, seed);
        cache.put(key, built);
        GuiCounters counters = layer.counters();
        counters.textMisses++;
        counters.textEntries = cache.size();
        return built;
    }

    /** Draws {@code text} with its top-left corner at {@code (x, y)} in the canvas' current transform. */
    public void draw(GuiCanvas canvas, String text, float x, float y, int argb, boolean shadow) {
        if (canvas == null) throw new NullPointerException("canvas");
        List<Run> runs = runs(text, argb, shadow);
        if (runs.isEmpty()) return;
        canvas.save();
        canvas.translate(x, y);
        for (Run run : runs) {
            canvas.drawMesh(run.mesh(), run.image());
        }
        canvas.restore();
    }

    void onResourceManagerReload() {
        clearCache();
        missing.clear();
        layer.counters().missingGlyphs = 0;
        source.invalidate();
    }

    void close() {
        if (closed) return;
        closed = true;
        clearCache();
    }

    /** The glyphs reported as missing so far. Cleared by a resource reload. */
    Set<Character> missingGlyphs() {
        return missing;
    }

    private List<Run> build(String text, int argb, boolean shadow, long seed) {
        QuadRunBuffer buffer = new QuadRunBuffer();
        TextLayout.layout(visual(text), argb, shadow, source.font(), new Random(seed), new TextLayout.Sink() {
            @Override
            public void quad(int texture, float x0, float y0, float x1, float y1, float x2, float y2,
                             float x3, float y3, float u0, float v0, float u1, float v1, int color) {
                buffer.quad(image(texture), x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1, color);
            }

            @Override
            public void missing(char ch) {
                if (missing.add(ch)) {
                    layer.counters().missingGlyphs = missing.size();
                    LOGGER.warn("GUI text: glyph U+{} is on neither the ascii page nor a unicode page; it is skipped",
                            Integer.toHexString(ch));
                }
            }
        });
        List<Run> runs = new ArrayList<>(buffer.groupCount());
        for (int index = 0; index < buffer.groupCount(); index++) {
            QuadRunBuffer.Group group = buffer.group(index);
            Mesh mesh = layer.api().mesh(layer.meshDesc());
            mesh.upload(group.batch.data(), null);
            runs.add(new Run(group.image, mesh));
        }
        return List.copyOf(runs);
    }

    private GuiImage image(int texture) {
        if (texture == TextLayout.WHITE) return layer.white();
        if (texture == TextLayout.ASCII) return layer.vanilla(ASCII_TEXTURE);
        int page = texture - TextLayout.UNICODE_PAGE_0;
        return layer.vanilla(new ResourceLocation(String.format("textures/font/unicode_page_%02x.png", page)));
    }

    private void clearCache() {
        for (List<Run> runs : cache.values()) closeRuns(runs);
        cache.clear();
        layer.counters().textEntries = 0;
    }

    private static void closeRuns(List<Run> runs) {
        for (Run run : runs) run.mesh().close();
    }

    private static boolean obfuscated(String text) {
        for (int index = text.indexOf('\u00a7'); index >= 0; index = text.indexOf('\u00a7', index + 1)) {
            if (index + 1 < text.length() && Character.toLowerCase(text.charAt(index + 1)) == 'k') return true;
        }
        return false;
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("GuiText is closed");
    }

    /** The live client: the current font, its layout version and the vanilla atlases. */
    private static final class VanillaSource implements Source {
        private byte[] glyphSizes;

        @Override
        public TextLayout.Font font() {
            FontRenderer font = fontRenderer();
            byte[] sizes = glyphSizes();
            return new TextLayout.Font() {
                @Override
                public int charWidth(char ch) {
                    return font.getCharWidth(ch);
                }

                @Override
                public int fontHeight() {
                    return font.FONT_HEIGHT;
                }

                @Override
                public boolean unicode() {
                    return font.getUnicodeFlag();
                }

                @Override
                public int unicodeGlyphSize(char ch) {
                    return sizes[ch] & 0xFF;
                }
            };
        }

        @Override
        public int stringWidth(String text) {
            return fontRenderer().getStringWidth(text);
        }

        @Override
        public boolean bidi() {
            return fontRenderer().getBidiFlag();
        }

        @Override
        public int fontHeight() {
            return fontRenderer().FONT_HEIGHT;
        }

        @Override
        public long layoutVersion() {
            return FontRenderers.layoutVersion(fontRenderer());
        }

        @Override
        public void requirePortable() {
            ResourceLocation active = FontRenderers.activeId(FontRole.DEFAULT);
            if (!VANILLA_FONT.equals(active)) {
                throw UnsupportedCapability.of(CapabilityGroup.VANILLA_TEXTURES, RenderApi.get().caps().backendId(),
                        "GUI text with font " + active + ": only " + VANILLA_FONT + " has a portable atlas");
            }
        }

        @Override
        public void invalidate() {
            glyphSizes = null;
        }

        private static FontRenderer fontRenderer() {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) throw new IllegalStateException("GUI text needs a running client");
            return mc.fontRenderer;
        }

        private byte[] glyphSizes() {
            if (glyphSizes == null) {
                byte[] sizes = new byte[65536];
                try (InputStream stream = Minecraft.getMinecraft().getResourceManager()
                        .getResource(GLYPH_SIZES).getInputStream()) {
                    int offset = 0;
                    while (offset < sizes.length) {
                        int read = stream.read(sizes, offset, sizes.length - offset);
                        if (read < 0) throw new IllegalStateException("font/glyph_sizes.bin is truncated");
                        offset += read;
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("font/glyph_sizes.bin could not be read", e);
                }
                glyphSizes = sizes;
            }
            return glyphSizes;
        }
    }
}
