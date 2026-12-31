package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;

/**
 * Picture-in-picture: render API content into an offscreen target, then draw the result as an image on a canvas.
 *
 * <p>The scope returned by {@link #begin(int, int)} draws with the ordinary GUI projection into a pass that clears
 * the offscreen colour attachment first. Capturing the real world is a different capability ({@code SCENE_INPUTS}),
 * so what can be rendered here is whatever the API itself can draw.</p>
 *
 * <p>The caller owns the offscreen and has to close it; the image it hands out does not own the texture.</p>
 */
public final class GuiOffscreen implements AutoCloseable {
    private final GuiLayer layer;
    private final Texture texture;
    private final Target target;
    private final GuiImage image;
    private boolean closed;

    GuiOffscreen(GuiLayer layer, int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("offscreen dimensions must be positive");
        }
        this.layer = layer;
        this.texture = layer.api().texture(TextureDesc.of(width, height, TextureFormat.RGBA8_UNORM));
        this.target = layer.api().target(TargetDesc.color(texture));
        this.image = GuiImage.of(texture);
        layer.counters().openOffscreens++;
    }

    /** The rendered content, as an image any canvas can draw. */
    public GuiImage image() {
        ensureOpen();
        return image;
    }

    public int width() {
        ensureOpen();
        return texture.desc().width();
    }

    public int height() {
        ensureOpen();
        return texture.desc().height();
    }

    /** One scope that renders into the offscreen target, clearing it to transparent first. */
    public GuiFrame begin(int guiWidth, int guiHeight) {
        ensureOpen();
        return new GuiFrame(layer, guiWidth, guiHeight,
                PassDesc.clearing(target, texture, 0.0f, 0.0f, 0.0f, 0.0f, null));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        layer.counters().openOffscreens--;
        try {
            target.close();
        } finally {
            texture.close();
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("GuiOffscreen is closed");
    }
}
