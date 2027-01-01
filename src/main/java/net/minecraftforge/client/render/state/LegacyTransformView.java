package net.minecraftforge.client.render.state;

import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * The transform a legacy renderer is in right now, for hooks that run inside one.
 *
 * <p>An entity layer, a held item or a first-person arm is drawn from inside a renderer that still positions itself
 * with the OpenGL matrix stack. A portable renderer drawn in its place has to follow the same transform, and this is
 * where the backend says what that transform is: the OpenGL backend reads its matrix stack, a backend that emulates
 * the legacy renderers reports what it emulated.</p>
 *
 * <p><b>Threading.</b> Render thread only.</p>
 */
public interface LegacyTransformView {

    /** The default instance, used when no backend has said what the transform is. */
    LegacyTransformView UNAVAILABLE = new LegacyTransformView() {
        @Override
        public Matrix4f modelView(Matrix4f destination) {
            throw unavailable();
        }

        @Override
        public Matrix4f modelViewProjection(Matrix4f destination) {
            throw unavailable();
        }

        private UnsupportedOperationException unavailable() {
            return new UnsupportedOperationException(
                    "the transform of a legacy renderer is not readable on this backend; install a LegacyTransformView first");
        }
    };

    /**
     * The model-view transform legacy code would be drawing in at this point, as the legacy renderer has it.
     *
     * @param destination the matrix to write into
     * @return {@code destination}, for chaining
     */
    Matrix4f modelView(Matrix4f destination);

    /**
     * The same transform carried into the portable API's clip space: the model-view followed by the projection.
     *
     * @param destination the matrix to write into
     * @return {@code destination}, for chaining
     */
    Matrix4f modelViewProjection(Matrix4f destination);

    /**
     * Reads the two raw terrain matrices into caller-owned scratch space (projection in GL clip space).
     * Called at most once per established frame camera. Return false if unavailable or if the backend
     * supplies its camera directly from frame state. This is a read, not a frame advance.
     */
    default boolean readTerrainMatrices(Matrix4f view, Matrix4f projection) { return false; }

    /** Returns whether a view has been installed. */
    static boolean isAvailable(@Nullable LegacyTransformView view) {
        return view != null && view != UNAVAILABLE;
    }
}
