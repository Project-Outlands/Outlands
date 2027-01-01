package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

/**
 * One draw: what geometry, with what program, with what state.
 *
 * <p><b>Closed and explicit.</b> Every field is a value from this API, never a GL enum forwarded as an int: forwarding
 * enums is how a "portable" API turns out to mean "whatever GL did", and the other two backends then have to
 * implement GL rather than the intent. There is no "current" state either - a draw says everything it needs, so a
 * draw's result cannot depend on what some earlier code left behind.</p>
 *
 * <p>A scissor is in physical pixels relative to the top left of the pass's {@linkplain Pass#viewport viewport}.
 * The backend accounts for the native viewport origin and orientation.</p>
 *
 * <p><b>No topology, no index type, no vertex count.</b> Those belong to the {@link Mesh}, which is the only place
 * that knows them without being told twice.</p>
 *
 * <p><b>Two states are absent rather than off.</b> {@link #stencil()} is null when the draw has no stencil state and
 * {@link #bias()} is null when it does not push its depth: both are things a draw either does or does not do, and a
 * half-specified version of either - a test with no comparison, an enable with no offset - is what a backend would
 * have to guess about.</p>
 */
public record DrawCall(Program program, Uniforms uniforms, Mesh mesh, Blend blend, Depth depth, Cull cull,
                       int instances, boolean scissor, Rect scissorBox,
                       @Nullable Stencil stencil, @Nullable DepthBias bias, float lineWidth,
                       ColorWriteMask colorWriteMask) {

    public DrawCall {
        if (program == null || mesh == null) {
            throw new IllegalArgumentException("a draw needs a program and a mesh");
        }
        if (blend == null || depth == null || cull == null) {
            throw new IllegalArgumentException("a draw needs a blend mode, a depth mode and a cull mode");
        }
        if (colorWriteMask == null) {
            throw new IllegalArgumentException("a draw needs a color write mask");
        }
        if (instances < 1) {
            throw new IllegalArgumentException("a draw draws at least one instance, got " + instances);
        }
        if (scissor && scissorBox == null) {
            throw new IllegalArgumentException("a draw with scissor enabled needs a box");
        }
        if (!(lineWidth >= 1.0F) || !Float.isFinite(lineWidth)) {
            throw new IllegalArgumentException("a draw's line width must be a finite number at least one, got "
                    + lineWidth);
        }
        scissorBox = scissor ? scissorBox : null;
    }

    /** The same nine values this record had before stencil and depth bias existed: neither. */
    public DrawCall(Program program, Uniforms uniforms, Mesh mesh, Blend blend, Depth depth, Cull cull,
                    int instances, boolean scissor, Rect scissorBox) {
        this(program, uniforms, mesh, blend, depth, cull, instances, scissor, scissorBox, null, null, 1.0F);
    }

    /** The same eleven values this record had before line width existed: one-pixel lines. */
    public DrawCall(Program program, Uniforms uniforms, Mesh mesh, Blend blend, Depth depth, Cull cull,
                    int instances, boolean scissor, Rect scissorBox, @Nullable Stencil stencil,
                    @Nullable DepthBias bias) {
        this(program, uniforms, mesh, blend, depth, cull, instances, scissor, scissorBox, stencil, bias, 1.0F,
                ColorWriteMask.ALL);
    }

    /** The same twelve values this record had before color write masks existed: write every color channel. */
    public DrawCall(Program program, Uniforms uniforms, Mesh mesh, Blend blend, Depth depth, Cull cull,
                    int instances, boolean scissor, Rect scissorBox, @Nullable Stencil stencil,
                    @Nullable DepthBias bias, float lineWidth) {
        this(program, uniforms, mesh, blend, depth, cull, instances, scissor, scissorBox, stencil, bias, lineWidth,
                ColorWriteMask.ALL);
    }

    /**
     * The common case: opaque, depth-tested, back-face culled, one instance, unscissored.
     *
     * @param uniforms the values for this draw, or {@code null} when the program takes none
     */
    public static DrawCall of(Program program, Uniforms uniforms, Mesh mesh) {
        return new DrawCall(program, uniforms, mesh, Blend.REPLACE, Depth.READ_WRITE, Cull.BACK, 1, false, null);
    }

    /** The same, with a blend mode. */
    public DrawCall blending(Blend mode) {
        return new DrawCall(program, uniforms, mesh, mode, depth, cull, instances, scissor, scissorBox, stencil, bias,
                lineWidth, colorWriteMask);
    }

    /** The same, without depth testing, as an overlay or a full-screen effect wants. */
    public DrawCall noDepth() {
        return new DrawCall(program, uniforms, mesh, blend, Depth.OFF, cull, instances, scissor, scissorBox, stencil,
                bias, lineWidth, colorWriteMask);
    }

    /**
     * The same, with a stencil state - or with none, for a draw that had one and should not any more.
     *
     * <p>See {@link Stencil} for the two-step shape every mask effect has, and for which targets have a stencil to
     * test at all.</p>
     */
    public DrawCall withStencil(@Nullable Stencil state) {
        return new DrawCall(program, uniforms, mesh, blend, depth, cull, instances, scissor, scissorBox, state, bias,
                lineWidth, colorWriteMask);
    }

    /** The same, pushing its depth by {@code offset} - or by nothing, for a draw that should stop. */
    public DrawCall withBias(@Nullable DepthBias offset) {
        return new DrawCall(program, uniforms, mesh, blend, depth, cull, instances, scissor, scissorBox, stencil,
                offset, lineWidth, colorWriteMask);
    }

    /**
     * The same draw with a different set of values.
     *
     * <p>For a backend that has to keep a draw past the moment it was issued - a pass anchored to a position in the
     * frame runs there, not here - and therefore cannot keep reading the caller's {@link Uniforms}, which the caller
     * is free to keep writing to. What a backend does with this is take a copy of the values at issue time and hand
     * the copy over; the call itself is unchanged.</p>
     */
    public DrawCall withUniforms(@Nullable Uniforms values) {
        return new DrawCall(program, values, mesh, blend, depth, cull, instances, scissor, scissorBox, stencil, bias,
                lineWidth, colorWriteMask);
    }

    /** The same draw with a different rasterised line width. Values above one require {@link CapabilityGroup#LINE_WIDTH}. */
    public DrawCall withLineWidth(float width) {
        return new DrawCall(program, uniforms, mesh, blend, depth, cull, instances, scissor, scissorBox, stencil, bias,
                width, colorWriteMask);
    }

    /** The same draw with a different color write mask. */
    public DrawCall withColorWriteMask(ColorWriteMask mask) {
        return new DrawCall(program, uniforms, mesh, blend, depth, cull, instances, scissor, scissorBox, stencil, bias,
                lineWidth, mask);
    }
}
