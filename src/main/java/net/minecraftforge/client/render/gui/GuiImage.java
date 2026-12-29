package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Texture;

/** A texture usable by {@link GuiCanvas}, together with its pixel dimensions. */
public final class GuiImage implements AutoCloseable {
    private final Texture texture;
    private final int width;
    private final int height;
    private final boolean owned;
    private boolean closed;

    private GuiImage(Texture texture, int width, int height, boolean owned) {
        this.texture = texture;
        this.width = width;
        this.height = height;
        this.owned = owned;
    }

    static GuiImage borrowed(Texture texture) {
        return new GuiImage(texture, texture.desc().width(), texture.desc().height(), false);
    }

    static GuiImage owned(Texture texture) {
        return new GuiImage(texture, texture.desc().width(), texture.desc().height(), true);
    }

    static GuiImage shared(Texture texture) {
        return new GuiImage(texture, texture.desc().width(), texture.desc().height(), false);
    }

    public Texture texture() {
        return texture;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** Closes an owned image. Borrowed vanilla textures and the layer's shared white image are not closed here. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (owned) texture.close();
    }

    /** Nine-patch insets in image pixels. */
    public record Insets(int top, int left, int bottom, int right) {
        public Insets {
            if (top < 0 || left < 0 || bottom < 0 || right < 0) {
                throw new IllegalArgumentException("Nine-patch insets must be non-negative");
            }
        }
    }
}
