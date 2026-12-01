package net.minecraftforge.client.render.api;

/**
 * A pixel rectangle, with the origin at the bottom left.
 *
 * <p>Bottom left because that is GL's convention and 1.12 mods' mental model, and because a scissor box that changed
 * its origin with the backend would silently cut the wrong half of the picture. A backend whose target is top-down
 * converts internally, as it already does for viewports.</p>
 */
public record Rect(int x, int y, int width, int height) {

    public Rect {
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("a rectangle cannot have a negative extent: " + width + "x" + height);
        }
    }
}
