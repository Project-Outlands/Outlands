package net.minecraftforge.client.render.font;

import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.input.Keyboard;

/** The client language menu's font chooser. Closing the screen discards its private previews. */
public final class FontSelectionScreen extends GuiScreen {
    private static FontSelectionScreen openScreen;
    private final GuiScreen parent;
    private final EnumMap<FontRole, ResourceLocation> selection = new EnumMap<>(FontRole.class);
    private final EnumMap<FontRole, FontRenderer> previews = new EnumMap<>(FontRole.class);
    private final Object2LongOpenHashMap<FontRole> versions = new Object2LongOpenHashMap<>();

    {
        // No layout version is ever this, so it is what a role that was never previewed reads as.
        versions.defaultReturnValue(Long.MIN_VALUE);
    }
    private final EnumMap<FontRole, String> errors = new EnumMap<>(FontRole.class);
    private CompletableFuture<Void> pending;
    private String applyError;

    /** Opens on the client thread and returns to the supplied screen after apply or cancel. */
    public FontSelectionScreen(GuiScreen parent) {
        this.parent = parent;
    }

    @Override public void initGui() {
        openScreen = this;
        int x = width / 2;
        for (FontRole role : FontRole.values()) {
            selection.putIfAbsent(role, FontRenderers.activeId(role));
            int index = role.ordinal();
            addButton(new GuiButton(index, x - 150, 27 + 23 * index, 300, 20, label(role)));
        }
        addButton(new GuiButton(2, x - 150, height - 26, 148, 20, I18n.format("outlands.font.apply")));
        addButton(new GuiButton(3, x + 2, height - 26, 148, 20, I18n.format("gui.cancel")));
        updatePreviews();
    }

    private final java.util.EnumSet<FontRole> edited = java.util.EnumSet.noneOf(FontRole.class);

    private String label(FontRole role) {
        List<FontRenderers.Option> options = FontRenderers.available(role);
        int index = optionIndex(options, selection.get(role));
        if (index < 0) {
            index = 0;
            selection.put(role, options.getFirst().id());
            versions.remove(role);
        }
        var option = options.get(index);
        String key = role == FontRole.DEFAULT ? "outlands.font.default" : "outlands.font.enchanting";
        return fontRenderer.trimStringToWidth(I18n.format(key, I18n.format(option.translationKey())), 290);
    }

    private static int optionIndex(List<FontRenderers.Option> options, ResourceLocation id) {
        for (int index = 0; index < options.size(); index++) {
            if (options.get(index).id().equals(id)) return index;
        }
        return -1;
    }

    @Override protected void actionPerformed(GuiButton button) {
        if (pending != null) return;
        if (button.id == 3) {
            mc.displayGuiScreen(parent);
        } else if (button.id == 2) {
            if (!errors.isEmpty()) return;
            applyError = null;
            var choices = new EnumMap<>(selection);
            // Applying another role must not overwrite a missing provider with its fallback.
            choices.keySet().removeIf(role -> FontRenderers.missingId(role) != null && !edited.contains(role));
            pending = FontRenderers.select(choices);
        } else {
            FontRole role = FontRole.values()[button.id];
            List<FontRenderers.Option> options = FontRenderers.available(role);
            edited.add(role);
            int index = optionIndex(options, selection.get(role));
            selection.put(role, options.get((index + 1) % options.size()).id());
            button.displayString = label(role);
            applyError = null;
            versions.remove(role);
            updatePreviews();
        }
    }

    @Override public void updateScreen() {
        // updateScreen runs while the game is paused, allowing pending requests to complete here.
        if (pending != null && pending.isDone()) {
            CompletableFuture<Void> completed = pending;
            pending = null;
            try {
                completed.join();
            } catch (CompletionException failure) {
                applyError = failure.getCause().getMessage();
            } catch (CancellationException failure) {
                applyError = failure.toString();
                FontRenderers.LOG.warn("Font selection cancelled", failure);
            }
            if (!completed.isCompletedExceptionally()) {
                mc.displayGuiScreen(parent);
                return;
            }
        }
        updatePreviews();
    }

    @Override protected void keyTyped(char ch, int key) {
        if (key == Keyboard.KEY_ESCAPE && pending == null) mc.displayGuiScreen(parent);
    }

    @Override public void onGuiClosed() {
        if (openScreen == this) openScreen = null;
        releasePreviews();
    }

    static void releaseOpenPreviews() {
        FontSelectionScreen screen = openScreen;
        openScreen = null;
        if (screen != null) screen.releasePreviews();
    }

    private void releasePreviews() {
        if (pending != null) pending.cancel(false);
        pending = null;
        previews.values().forEach(FontRenderers::release);
        previews.clear();
        versions.clear();
    }

    private FontRenderer activeFont(FontRole role) {
        return role == FontRole.DEFAULT ? mc.fontRenderer : mc.standardGalacticFontRenderer;
    }

    private void updatePreviews() {
        for (FontRole role : FontRole.values()) {
            try {
                updatePreview(role);
            } catch (RuntimeException | LinkageError failure) {
                previewFailed(role, failure);
            }
        }
    }

    private void updatePreview(FontRole role) {
        FontRenderer active = activeFont(role);
        long version = FontRenderers.layoutVersion(active);
        if (versions.put(role, version) != version) {
            FontRenderers.release(previews.remove(role));
            errors.remove(role);
            if (!selection.get(role).equals(FontRenderers.activeId(role)))
                previews.put(role, FontRenderers.prepare(role, selection.get(role)));
        }
    }

    private void previewFailed(FontRole role, Throwable failure) {
        FontRenderers.release(previews.remove(role));
        errors.put(role, selection.get(role) + ": " + failure.getMessage());
        FontRenderers.LOG.error("Preview failed for {}: {}", role, selection.get(role), failure);
    }

    static int previewLineHeight(FontRenderer font) {
        return Math.max(1, Math.round(FontRenderers.lineHeight(font)));
    }

    @Override public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        int x = width / 2;
        drawCenteredString(fontRenderer, I18n.format("outlands.font.title"), x, 10, 0xffffff);
        int y = 78;
        for (FontRole role : FontRole.values()) {
            try {
                FontRenderer active = activeFont(role);
                if (!errors.containsKey(role)) {
                    FontRenderer sample = FontRenderers.layoutVersion(active) == versions.getLong(role)
                            ? previews.getOrDefault(role, active) : active;
                    String text = I18n.format(role == FontRole.DEFAULT ? "outlands.font.sample" : "outlands.font.glyphs");
                    int lineHeight = previewLineHeight(sample);
                    for (String line : sample.listFormattedStringToWidth(text, 288)) {
                        if (y + lineHeight > height - 64) break;
                        sample.drawString(line, x - 144, y, 0xffffff);
                        y += lineHeight + 1;
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                previewFailed(role, failure);
            }
            ResourceLocation missing = FontRenderers.missingId(role);
            if (missing != null) {
                String warning = I18n.format("outlands.font.missing", missing);
                drawString(fontRenderer, fontRenderer.trimStringToWidth(warning, 288), x - 144, y, 0xffbb66);
                y += fontRenderer.FONT_HEIGHT + 1;
            }
            y += 4;
        }
        String message = errors.values().stream().findFirst().orElse(applyError);
        if (message != null) {
            drawString(fontRenderer, fontRenderer.trimStringToWidth(message, 296), x - 148, height - 58, 0xff7777);
        }
        drawCenteredString(fontRenderer, I18n.format("outlands.font.reopen"), x, height - 41, 0xaaaaaa);
        for (GuiButton button : buttonList) {
            button.enabled = pending == null && (button.id != 2 || errors.isEmpty());
            if (button.id < 2) button.enabled &= FontRenderers.available(FontRole.values()[button.id]).size() > 1;
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
    }
}
