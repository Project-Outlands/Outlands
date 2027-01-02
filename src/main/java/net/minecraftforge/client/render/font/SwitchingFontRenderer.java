package net.minecraftforge.client.render.font;

import java.util.List;
import java.util.Objects;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.util.ResourceLocation;

final class SwitchingFontRenderer extends FontRenderer implements AutoCloseable {
    private FontRenderer current;
    volatile long version;

    SwitchingFontRenderer(GameSettings settings, ResourceLocation texture, TextureManager textures, FontRenderer initial) {
        super(settings, texture, textures, false);
        replace(initial);
    }

    FontRenderer replace(FontRenderer next) {
        Objects.requireNonNull(next, "Replacement font");
        FontRenderer old = current;
        next.fontRandom = fontRandom;
        FONT_HEIGHT = next.FONT_HEIGHT;
        current = next;
        version++;
        return old;
    }

    FontRenderer current() {
        current.fontRandom = fontRandom;
        return current;
    }

    @Override public void close() {
        FontRenderer retired = current;
        current = null;
        FontRenderers.release(retired);
    }

    @Override public void onResourceManagerReload(IResourceManager resources) {
        current().onResourceManagerReload(resources);
        FONT_HEIGHT = current.FONT_HEIGHT;
        version++;
        FontRenderers.reloaded(this);
    }

    @Override public int drawStringWithShadow(String text, float x, float y, int color) {
        return current().drawStringWithShadow(text, x, y, color);
    }

    @Override public int drawString(String text, int x, int y, int color) {
        return current().drawString(text, x, y, color);
    }

    @Override public int drawString(String text, float x, float y, int color, boolean shadow) {
        return current().drawString(text, x, y, color, shadow);
    }

    @Override public void drawSplitString(String text, int x, int y, int width, int color) {
        current().drawSplitString(text, x, y, width, color);
    }

    @Override public int getStringWidth(String text) { return current().getStringWidth(text); }
    @Override public int getCharWidth(char ch) { return current().getCharWidth(ch); }
    @Override public int sizeStringToWidth(String text, int width) { return current().sizeStringToWidth(text, width); }
    @Override public String wrapFormattedStringToWidth(String text, int width) { return current().wrapFormattedStringToWidth(text, width); }
    @Override public int getWordWrappedHeight(String text, int width) { return current().getWordWrappedHeight(text, width); }
    @Override public List<String> listFormattedStringToWidth(String text, int width) { return current().listFormattedStringToWidth(text, width); }
    @Override public String trimStringToWidth(String text, int width) { return current().trimStringToWidth(text, width); }
    @Override public String trimStringToWidth(String text, int width, boolean reverse) { return current().trimStringToWidth(text, width, reverse); }
    @Override public int getFormattingColor(int index) { return current().getFormattingColor(index); }
    @Override public int[] copyFormattingColors() { return current().copyFormattingColors(); }
    @Override public void setFormattingColor(int index, int rgb) { current().setFormattingColor(index, rgb); }
    @Override public void setFormattingColors(int[] colors) { current().setFormattingColors(colors); }
    @Override public void resetFormattingColors() { current().resetFormattingColors(); }
    @Override public int getColorCode(char ch) { return current().getColorCode(ch); }
    @Override public boolean getUnicodeFlag() { return current.getUnicodeFlag(); }
    @Override public boolean getBidiFlag() { return current.getBidiFlag(); }

    @Override public void setUnicodeFlag(boolean enabled) {
        if (current.getUnicodeFlag() != enabled) {
            current.setUnicodeFlag(enabled);
            FONT_HEIGHT = current.FONT_HEIGHT;
            version++;
            FontRenderers.reloaded(this);
        }
    }

    @Override public void setBidiFlag(boolean enabled) {
        if (current.getBidiFlag() != enabled) {
            current.setBidiFlag(enabled);
            version++;
            FontRenderers.reloaded(this);
        }
    }
}
