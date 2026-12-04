package net.minecraftforge.client.render.api;

/**
 * One draw: what geometry, with what program, with what state.
 *
 * <p><b>Closed and explicit.</b> Every field is a value from this API, never a GL enum forwarded as an int: forwarding
 * enums is how a "portable" API turns out to mean "whatever GL did", and the other two backends then have to
 * implement GL rather than the intent. There is no "current" state either - a draw says everything it needs, so a
 * draw's result cannot depend on what some earlier code left behind.</p>
 *
 * <p><b>No topology, no index type, no vertex count.</b> Those belong to the {@link Mesh}, which is the only place
 * that knows them without being told twice.</p>
 */
public record DrawCall(Program program, Uniforms uniforms, Mesh mesh, Blend blend, Depth depth, Cull cull,
                       int instances, boolean scissor, Rect scissorBox) {

    public DrawCall {
        if (program == null || mesh == null) {
            throw new IllegalArgumentException("a draw needs a program and a mesh");
        }
        if (blend == null || depth == null || cull == null) {
            throw new IllegalArgumentException("a draw needs a blend mode, a depth mode and a cull mode");
        }
        if (instances < 1) {
            throw new IllegalArgumentException("a draw draws at least one instance, got " + instances);
        }
        if (scissor && scissorBox == null) {
            throw new IllegalArgumentException("a draw with scissor enabled needs a box");
        }
        scissorBox = scissor ? scissorBox : null;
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
        return new DrawCall(program, uniforms, mesh, mode, depth, cull, instances, scissor, scissorBox);
    }

    /** The same, without depth testing, as an overlay or a full-screen effect wants. */
    public DrawCall noDepth() {
        return new DrawCall(program, uniforms, mesh, blend, Depth.OFF, cull, instances, scissor, scissorBox);
    }

    /**
     * The same draw with a different set of values.
     *
     * <p>For a backend that has to keep a draw past the moment it was issued - a pass anchored to a position in the
     * frame runs there, not here - and therefore cannot keep reading the caller's {@link Uniforms}, which the caller
     * is free to keep writing to. What a backend does with this is take a copy of the values at issue time and hand
     * the copy over; the call itself is unchanged.</p>
     */
    public DrawCall withUniforms(@org.jspecify.annotations.Nullable Uniforms values) {
        return new DrawCall(program, values, mesh, blend, depth, cull, instances, scissor, scissorBox);
    }
}
