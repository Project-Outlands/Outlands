package net.minecraftforge.client.render.api;

/**
 * The shape of a texture: how many axes it is addressed by, and whether it is one of a set.
 *
 * <p>{@link #D2} with {@code layers > 1} is an array of 2D images, not a 3D texture: the distinction matters because
 * a layered target is how cube shadows and reflection volumes are written in one pass, while a 3D texture is sampled
 * with an interpolated third coordinate.</p>
 */
public enum Dimensions {
    /** Width and height. */
    D2,
    /** Width, height and depth, sampled with a third coordinate. */
    D3,
    /** Six faces of width and height. */
    CUBE,
    /** {@code layers} independent 2D images, addressed by layer index. */
    ARRAY_2D
}
