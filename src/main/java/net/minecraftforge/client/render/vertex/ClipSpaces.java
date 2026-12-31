package net.minecraftforge.client.render.vertex;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * The clip space the portable render API works in, and the way into it from OpenGL's.
 *
 * <p>The API's programs are written against one clip space, whichever backend runs them: y down, depth in
 * {@code [0, w]}. OpenGL's own matrices are y up with depth in {@code [-w, w]}, so anything read from OpenGL has to
 * be carried across before a portable draw uses it.</p>
 */
public final class ClipSpaces {

    /** OpenGL clip space (y up, z in [-w, w]) to the API's clip space (y down, z in [0, w]). */
    public static final Matrix4fc GL_TO_API = new Matrix4f(
            1.0f, 0.0f, 0.0f, 0.0f,
            0.0f, -1.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.5f, 0.0f,
            0.0f, 0.0f, 0.5f, 1.0f);

    /**
     * Writes a model-view and a projection, both in OpenGL's clip space, into {@code destination} in the API's.
     *
     * @param glProjection the OpenGL projection matrix
     * @param glModelView  the OpenGL model-view matrix
     * @param destination  the matrix to write into
     * @return {@code destination}, for chaining
     */
    public static Matrix4f fromGl(Matrix4fc glProjection, Matrix4fc glModelView, Matrix4f destination) {
        return destination.set(GL_TO_API).mul(glProjection).mul(glModelView);
    }

    private ClipSpaces() {}
}
