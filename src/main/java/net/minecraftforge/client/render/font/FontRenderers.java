package net.minecraftforge.client.render.font;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.ResourceLocation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Client-thread registration and selection of Minecraft's shared fonts. */
public final class FontRenderers {
    private static final Logger LOG = LogManager.getLogger("Outlands Fonts");
    private static final ResourceLocation VANILLA = new ResourceLocation("minecraft", "vanilla");
    private static final Map<FontRole, Map<ResourceLocation, Entry>> OPTIONS = new EnumMap<>(FontRole.class);
    private static final EnumMap<FontRole, SwitchingFontRenderer> FONTS = new EnumMap<>(FontRole.class);
    private static final EnumMap<FontRole, ResourceLocation> ACTIVE = new EnumMap<>(FontRole.class);
    private static final EnumMap<FontRole, ResourceLocation> SAVED = new EnumMap<>(FontRole.class);
    private static final ArrayDeque<Request> REQUESTS = new ArrayDeque<>();
    private static boolean frozen;

    static {
        for (FontRole role : FontRole.values()) {
            var entries = new LinkedHashMap<ResourceLocation, Entry>();
            entries.put(VANILLA, new Entry(new Option(VANILLA, "outlands.font.vanilla"), FontRenderer::new));
            OPTIONS.put(role, entries);
        }
    }

    private FontRenderers() {}

    /** Stable configuration ID and translation key for the selection menu. */
    public record Option(ResourceLocation id, String translationKey) {}
    private record Entry(Option option, FontRendererFactory factory) {}
    private record Request(Map<FontRole, ResourceLocation> choices, CompletableFuture<Void> result) {}

    /** Registers a unique ID during client preInit. Duplicate or late registration throws. */
    public static void register(FontRole role, ResourceLocation id, String translationKey, FontRendererFactory factory) {
        client();
        if (frozen) throw new IllegalStateException("Font registration has ended");
        var option = new Option(Objects.requireNonNull(id), Objects.requireNonNull(translationKey));
        if (OPTIONS.get(role).putIfAbsent(id, new Entry(option, Objects.requireNonNull(factory))) != null)
            throw new IllegalArgumentException("Duplicate font " + role + ": " + id);
    }

    /** Returns a read-only snapshot in registration order on the client thread. */
    public static List<Option> available(FontRole role) {
        client();
        return OPTIONS.get(role).values().stream().map(Entry::option).toList();
    }

    /** Returns the active ID on the client thread after Minecraft creates this role. */
    public static ResourceLocation activeId(FontRole role) {
        client();
        return Objects.requireNonNull(ACTIVE.get(role), "Font not initialized: " + role);
    }

    /** Queues a frame-boundary change on the client thread. Observe the future for initialization or save failures. */
    public static CompletableFuture<Void> select(FontRole role, ResourceLocation id) {
        return select(Map.of(role, id));
    }

    static CompletableFuture<Void> select(Map<FontRole, ResourceLocation> choices) {
        client();
        var future = new CompletableFuture<Void>();
        REQUESTS.addLast(new Request(Map.copyOf(choices), future));
        return future;
    }

    static ResourceLocation missingId(FontRole role) {
        ResourceLocation saved = SAVED.get(role);
        return OPTIONS.get(role).containsKey(saved) ? null : saved;
    }

    /** Called by Minecraft during initialization before registering the returned reload listener. */
    public static FontRenderer initialize(FontRole role) {
        Minecraft mc = client();
        if (!frozen) {
            frozen = true;
            try {
                SAVED.putAll(FontPreferences.load(config(mc)));
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read font selections", e);
            }
        }
        ResourceLocation id = SAVED.getOrDefault(role, VANILLA);
        if (!OPTIONS.get(role).containsKey(id)) {
            LOG.warn("Saved font {} for {} is unavailable", id, role);
            id = VANILLA;
        }
        FontRenderer initial = create(role, id, false);
        SwitchingFontRenderer font;
        try {
            font = new SwitchingFontRenderer(mc.gameSettings, new ResourceLocation(role.texture), mc.getTextureManager(), initial);
        } catch (RuntimeException | Error e) {
            release(initial);
            throw e;
        }
        FONTS.put(role, font);
        ACTIVE.put(role, id);
        return font;
    }

    private static FontRenderer create(FontRole role, ResourceLocation id, boolean unicode) {
        Minecraft mc = client();
        Entry entry = OPTIONS.get(role).get(id);
        if (entry == null) throw new IllegalArgumentException("Unknown font " + role + ": " + id);
        return Objects.requireNonNull(entry.factory.create(mc.gameSettings, new ResourceLocation(role.texture), mc.getTextureManager(), unicode), "Null font: " + id);
    }

    static FontRenderer prepare(FontRole role, ResourceLocation id) {
        FontRenderer font = null;
        try {
            SwitchingFontRenderer active = FONTS.get(role);
            font = create(role, id, active.getUnicodeFlag());
            font.setUnicodeFlag(active.getUnicodeFlag());
            font.setBidiFlag(active.getBidiFlag());
            font.onResourceManagerReload(client().getResourceManager());
            return font;
        } catch (RuntimeException | LinkageError e) {
            release(font);
            throw new IllegalStateException("Cannot initialize " + role + " font " + id, e);
        }
    }

    static void release(FontRenderer font) {
        if (font instanceof AutoCloseable owned) {
            try {
                owned.close();
            } catch (Exception | LinkageError e) {
                LOG.error("Could not release font {}", font.getClass().getName(), e);
            }
        }
    }

    /** Processes requests made before this frame. Called by Minecraft on its client thread. */
    public static void beginFrame() {
        for (int count = REQUESTS.size(); count > 0; count--) {
            Request request = REQUESTS.removeFirst();
            if (request.result.isCancelled()) continue;
            try {
                apply(request.choices);
                request.result.complete(null);
            } catch (IOException | RuntimeException | LinkageError e) {
                LOG.error("Font selection failed: {}", request.choices, e);
                request.result.completeExceptionally(e);
            }
        }
    }

    private static void apply(Map<FontRole, ResourceLocation> choices) throws IOException {
        var staged = FontChange.prepare(choices, ACTIVE, SAVED, config(client()), FontRenderers::prepare, FontRenderers::release);
        var old = new EnumMap<FontRole, FontRenderer>(FontRole.class);
        staged.forEach((role, font) -> old.put(role, FONTS.get(role).replace(font)));
        ACTIVE.putAll(choices);
        old.values().forEach(FontRenderers::release);
        if (staged.containsKey(FontRole.DEFAULT)) refreshChat();
    }

    static void reloaded(SwitchingFontRenderer font) {
        if (font == FONTS.get(FontRole.DEFAULT)) refreshChat();
    }

    private static void refreshChat() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.ingameGUI != null) mc.ingameGUI.getChatGUI().refreshChat();
    }

    /** Returns the revision for cached widget measurements, or zero for a privately owned font. */
    public static long layoutVersion(FontRenderer font) {
        return font instanceof SwitchingFontRenderer shared ? shared.version : 0;
    }

    /** Releases active resources before Minecraft destroys the client graphics context. */
    public static void shutdown() {
        FONTS.values().forEach(font -> release(font.current()));
        FONTS.clear();
        while (!REQUESTS.isEmpty()) REQUESTS.removeFirst().result.cancel(false);
    }

    private static Path config(Minecraft mc) {
        return mc.gameDir.toPath().resolve("config").resolve("outlands-fonts.properties");
    }

    private static Minecraft client() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || !mc.isCallingFromMinecraftThread()) throw new IllegalStateException("Font selection requires the client thread");
        return mc;
    }
}
