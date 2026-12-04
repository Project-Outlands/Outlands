package net.minecraftforge.client.render.api;

/**
 * How far a draw's depth is pushed, for geometry that lies on something else.
 *
 * <p><b>A decal is coplanar with what it is drawn on</b>, and coplanar surfaces are a depth test deciding by
 * rounding: half the pixels of a decal disappear from one frame to the next. The bias adds a small amount to every
 * depth the draw writes, proportional to how steeply the surface faces away ({@link #factor()}) plus a constant
 * ({@link #units()}), which is enough to make the decal win the test everywhere without making it visible through
 * things that are really in front of it.</p>
 *
 * <p>Both are GL's {@code glPolygonOffset} arguments with the same meaning and the same sign: a positive bias moves
 * the draw <em>away</em> from the camera, a negative one pulls it toward the camera, and the usual decal is a small
 * negative {@code units} or a small negative {@code factor}.</p>
 *
 * <p><b>There is no clamp</b> (GL's {@code glPolygonOffsetClamp} is an extension this API does not carry) and no
 * separate enable: a draw either has a bias or does not, and the default - no bias at all - is what {@link DrawCall}
 * uses when the field is null.</p>
 *
 * @param factor how much of the surface's depth slope is added: the term that grows where a surface is seen at a
 *               grazing angle, which is where a constant offset stops being enough
 * @param units  a constant offset, in units of the smallest depth difference the target can represent
 */
public record DepthBias(float factor, float units) {

    public DepthBias {
        if (!Float.isFinite(factor) || !Float.isFinite(units)) {
            throw new IllegalArgumentException("a depth bias is an offset, so it is a number: factor " + factor
                    + ", units " + units);
        }
    }
}
