package net.minecraftforge.client.render.api;

/**
 * A pixel rectangle, with the origin at the top left.
 *
 * <p>This is Vulkan's framebuffer convention and the same order image uploads use. A backend whose native target is
 * bottom-up converts internally, as it already does for viewports.</p>
 */
public record Rect(int x, int y, int width, int height) {

    public Rect {
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("a rectangle cannot have a negative extent: " + width + "x" + height);
        }
    }
}
