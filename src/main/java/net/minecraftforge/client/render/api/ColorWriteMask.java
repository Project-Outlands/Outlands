package net.minecraftforge.client.render.api;

/**
 * Which color channels a draw may write.
 *
 * <p>This is raster state, not part of the fragment shader: a shader may produce a color, but a masked channel leaves
 * the previous target value untouched. The usual depth-only prepass uses {@link #NONE}; ordinary draws use
 * {@link #ALL}.</p>
 */
public record ColorWriteMask(boolean red, boolean green, boolean blue, boolean alpha) {

    /** Write every color channel, the default for a draw. */
    public static final ColorWriteMask ALL = new ColorWriteMask(true, true, true, true);

    /** Write no color channels, for a depth-only prepass. */
    public static final ColorWriteMask NONE = new ColorWriteMask(false, false, false, false);
}
