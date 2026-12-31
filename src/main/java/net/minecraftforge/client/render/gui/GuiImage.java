package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Texture;

/** A texture usable by {@link GuiCanvas}, together with its pixel dimensions. */
public final class GuiImage implements AutoCloseable {
    private final Texture texture;
    private final boolean owned;
    private boolean closed;

    private GuiImage(Texture texture, boolean owned) {
        this.texture = texture;
        this.owned = owned;
    }

    static GuiImage borrowed(Texture texture) {
        return new GuiImage(texture, false);
    }

    /**
     * Wraps a texture the caller already owns, so a mod's own atlas can be drawn by the canvas and pushed into a
     * {@link GuiQuadBlock}. Closing the image leaves the texture alone.
     */
    public static GuiImage of(Texture texture) {
        if (texture == null) throw new NullPointerException("texture");
        return new GuiImage(texture, false);
    }

    static GuiImage owned(Texture texture) {
        return new GuiImage(texture, true);
    }

    static GuiImage shared(Texture texture) {
        return new GuiImage(texture, false);
    }

    public Texture texture() {
        return texture;
    }

    /**
     * The current width in pixels. Read from the texture on every call, because a borrowed vanilla texture can be
     * re-stitched or reloaded behind this wrapper's back and the backend re-derives its description on bind.
     */
    public int width() {
        return texture.desc().width();
    }

    /** The current height in pixels; see {@link #width()}. */
    public int height() {
        return texture.desc().height();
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
