package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Dimensions;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Picture-in-picture: render API content into an offscreen target, then draw the result as an image on a canvas.
 *
 * <p>The scope returned by {@link #begin(int, int)} draws with the ordinary GUI projection into a pass that clears
 * the offscreen colour and optional depth attachments. Capturing the world is a separate capability
 * ({@code SCENE_INPUTS}); this scope renders only what the API itself draws.</p>
 *
 * <p>The caller owns the offscreen and has to close it; the image it hands out does not own the texture.</p>
 */
public final class GuiOffscreen implements AutoCloseable {
    private final GuiLayer layer;
    private final Texture texture;
    private final @Nullable Texture depth;
    private final Target target;
    private final GuiImage image;
    private boolean closed;

    GuiOffscreen(GuiLayer layer, int width, int height, boolean withDepth) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("offscreen dimensions must be positive");
        }
        this.layer = layer;
        texture = layer.api().texture(TextureDesc.of(width, height, TextureFormat.RGBA8_UNORM));
        try {
            image = GuiImage.of(texture, true);
            depth = withDepth ? layer.api().texture(new TextureDesc(width, height, 1, 1, Dimensions.D2,
                    TextureFormat.DEPTH32, false, SamplerDesc.NEAREST)) : null;
            try {
                target = layer.api().target(new TargetDesc(List.of(texture), depth));
            } catch (RuntimeException | Error failure) {
                if (depth != null) depth.close();
                throw failure;
            }
        } catch (RuntimeException | Error failure) {
            texture.close();
            throw failure;
        }
        layer.counters().openOffscreens++;
    }

    /**
     * The rendered content, as an image any canvas can draw.
     *
     * <p><b>The image is premultiplied.</b> The target was cleared to transparent and drawn into with the ordinary
     * source-over blend, so its colour already carries the coverage. A canvas blends the image as premultiplied
     * unless the caller chooses otherwise. Content written with something else - a replace or an additive blend -
     * says what it is by wrapping this texture in {@link GuiImage#of(Texture, boolean)}.</p>
     */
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

    /** Clears colour to transparent and depth (if present) to 1 at the start of every scope. */
    public GuiFrame begin(int guiWidth, int guiHeight) {
        ensureOpen();
        return new GuiFrame(layer, guiWidth, guiHeight,
                PassDesc.clearing(target, texture, 0.0f, 0.0f, 0.0f, 0.0f, depth));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        layer.counters().openOffscreens--;
        try (texture; depth) {
            target.close(); // The grouping does not own the attachments.
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("GuiOffscreen is closed");
    }
}
