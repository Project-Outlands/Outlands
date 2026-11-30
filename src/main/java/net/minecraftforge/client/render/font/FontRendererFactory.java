package net.minecraftforge.client.render.font;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.util.ResourceLocation;

/** Constructs independent renderers for display and preview on the client thread. */
@FunctionalInterface
public interface FontRendererFactory {
    /**
     * Returns a fresh renderer without registering a reload listener. Outlands supplies language flags and
     * reloads resources before use. Implement AutoCloseable on renderers that own textures or native memory;
     * close runs once on the client thread after last use. A failing constructor must release its allocations.
     */
    FontRenderer create(GameSettings settings, ResourceLocation texture, TextureManager textures, boolean unicode);
}
