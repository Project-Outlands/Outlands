package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.state.LegacyTransformView;
import net.minecraftforge.client.render.vertex.ClipSpaces;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.FloatBuffer;

/**
 * The OpenGL backend's answer for a hook inside a legacy renderer: whatever the matrix stack holds at that point.
 *
 * <p>The stack is the legacy renderer's own, so this is a read of state the renderer has already set and not
 * something a portable draw has to reproduce. A backend that emulates the legacy renderers rather than running them
 * installs its own view instead.</p>
 */
public final class GlLegacyTransformView implements LegacyTransformView {

    private final FloatBuffer modelView = BufferUtils.createFloatBuffer(16);
    private final FloatBuffer projection = BufferUtils.createFloatBuffer(16);

    @Override
    public boolean readTerrainMatrices(Matrix4f view, Matrix4f glProjection) {
        modelView(view);
        read(GL11.GL_PROJECTION_MATRIX, projection);
        glProjection.set(projection);
        return true;
    }

    @Override
    public Matrix4f modelView(Matrix4f destination) {
        read(GL11.GL_MODELVIEW_MATRIX, modelView);
        return destination.set(modelView);
    }

    @Override
    public Matrix4f modelViewProjection(Matrix4f destination) {
        read(GL11.GL_MODELVIEW_MATRIX, modelView);
        read(GL11.GL_PROJECTION_MATRIX, projection);
        return ClipSpaces.fromGl(new Matrix4f(projection), new Matrix4f(modelView), destination);
    }

    private static void read(int matrix, FloatBuffer into) {
        // LWJGL writes at the current position without advancing it. Flipping would set the limit to zero.
        GL11.glGetFloatv(matrix, into.clear());
    }
}
