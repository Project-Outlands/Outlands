package net.minecraftforge.client.render.vertex;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.render.NonGlTestBackend;
import net.minecraftforge.client.render.shim.ShimGl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Texture-coordinate generation, the call that stopped the Betweenlands from loading at all.
 *
 * <p>{@code RiftRenderer} turns on object-linear generation of s and t with the planes {@code (1,0,0,0)} and
 * {@code (0,1,0,0)}, which is "the texture is the position". Two failures came out of it before this worked: the mode
 * and plane calls threw as unimplemented, and then the enable call threw because {@code GL_TEXTURE_GEN_S} was not in the
 * capability table vanilla's {@code BooleanState} goes through. Both are covered here by driving the same calls a mod
 * does, in the same order, and reading what the vertices got.</p>
 */
class TexGenTest {

    private static final int GL_QUADS = 7;
    /** The capability: what glEnable takes. */
    private static final int GL_TEXTURE_GEN_S = 3168;
    private static final int GL_TEXTURE_GEN_T = 3169;
    /** The coordinate: what glTexGen takes, and a different constant for the same letter. */
    private static final int GL_S = 8192;
    private static final int GL_T = 8193;
    private static final int GL_TEXTURE_GEN_MODE = 9472;
    private static final int GL_OBJECT_LINEAR = 9216;
    private static final int GL_OBJECT_PLANE = 9474;

    @BeforeEach
    void selectANonGlBackend() {
        NonGlTestBackend.select();
        FrameDraws.beginCollecting();
        ShimGl.setImpl(new net.minecraftforge.client.render.shim.FrameShim());
    }

    @AfterEach
    void restore() {
        FrameDraws.drain();
        ShimGl.setImpl(null);
        NonGlTestBackend.restore();
    }

    private static void plane(int coord, float x, float y, float z, float w) {
        ShimGl.glTexGeni(coord, GL_TEXTURE_GEN_MODE, GL_OBJECT_LINEAR);
        ShimGl.glTexGen(coord, GL_OBJECT_PLANE, FloatBuffer.wrap(new float[] {x, y, z, w}));
    }

    @Test
    void theGeneratedCoordinateIsThePositionTheRiftAsksFor() {
        plane(GL_S, 1.0F, 0.0F, 0.0F, 0.0F);
        plane(GL_T, 0.0F, 1.0F, 0.0F, 0.0F);
        ShimGl.glEnable(GL_TEXTURE_GEN_S);
        ShimGl.glEnable(GL_TEXTURE_GEN_T);

        ShimGl.glBegin(GL_QUADS);
        // The texture coordinate a caller also sets is what generation replaces - here deliberately not the position,
        // so a vertex that kept it would be obvious.
        ShimGl.glTexCoord2f(0.9F, 0.9F);
        ShimGl.glVertex3f(0.25F, 0.5F, 0.0F);
        ShimGl.glTexCoord2f(1.0F, 0.0F);
        ShimGl.glVertex3f(0.75F, 0.5F, 0.0F);
        ShimGl.glEnd();

        FrameDraws.Draw draw = (FrameDraws.Draw) FrameDraws.drain().get(0);
        ByteBuffer vertices = ByteBuffer.wrap(draw.vertices()).order(ByteOrder.nativeOrder());
        int stride = DefaultVertexFormats.BLOCK.getSize();
        assertEquals(0.25F, vertices.getFloat(0 * stride + 16), 0.0001F, "s came from x, not from glTexCoord");
        assertEquals(0.5F, vertices.getFloat(0 * stride + 20), 0.0001F, "t came from y");
        assertEquals(0.75F, vertices.getFloat(1 * stride + 16), 0.0001F);
        assertEquals(0.5F, vertices.getFloat(1 * stride + 20), 0.0001F);
    }

    @Test
    void theTextureMatrixIsProjectiveLikeTheRiftNeeds() {
        // Exactly what RiftRenderer sets up: generation of s, t and r from the position, then a texture matrix of
        // translate(0.5, 0.5) * scale(0.5, 0.5) preceded by a perspective. The divide by q is the point - without it
        // the sample lands at a coordinate in the hundreds and there is no rift to see.
        plane(GL_S, 1.0F, 0.0F, 0.0F, 0.0F);
        plane(GL_T, 0.0F, 1.0F, 0.0F, 0.0F);
        plane(8194, 0.0F, 0.0F, 1.0F, 0.0F);
        ShimGl.glEnable(GL_TEXTURE_GEN_S);
        ShimGl.glEnable(GL_TEXTURE_GEN_T);
        ShimGl.glEnable(3170);

        // A texture matrix whose w row is the identity's, so q comes out as the vertex's own 1: coordinates become
        // 0.5 * s + 0.5 and stay readable. This is the arithmetic of the divide, isolated.
        ShimGl.glMatrixMode(5890);
        ShimGl.glLoadIdentity();
        ShimGl.glTranslatef(0.5F, 0.5F, 0.0F);
        ShimGl.glScalef(0.5F, 0.5F, 1.0F);
        ShimGl.glMatrixMode(5888);

        ShimGl.glBegin(GL_QUADS);
        ShimGl.glTexCoord2f(0.9F, 0.9F);
        ShimGl.glVertex3f(0.25F, 0.5F, 0.0F);
        ShimGl.glEnd();

        FrameDraws.Draw draw = (FrameDraws.Draw) FrameDraws.drain().get(0);
        ByteBuffer vertices = ByteBuffer.wrap(draw.vertices()).order(ByteOrder.nativeOrder());
        assertEquals(0.625F, vertices.getFloat(16), 0.0001F, "0.5 * x + 0.5");
        assertEquals(0.75F, vertices.getFloat(20), 0.0001F, "0.5 * y + 0.5");
    }

    @Test
    void withGenerationOffTheTextureCoordinateIsTheCallers() {
        plane(GL_S, 1.0F, 0.0F, 0.0F, 0.0F);
        plane(GL_T, 0.0F, 1.0F, 0.0F, 0.0F);

        ShimGl.glBegin(GL_QUADS);
        ShimGl.glTexCoord2f(0.3F, 0.6F);
        ShimGl.glVertex3f(0.25F, 0.5F, 0.0F);
        ShimGl.glEnd();

        FrameDraws.Draw draw = (FrameDraws.Draw) FrameDraws.drain().get(0);
        ByteBuffer vertices = ByteBuffer.wrap(draw.vertices()).order(ByteOrder.nativeOrder());
        int stride = DefaultVertexFormats.BLOCK.getSize();
        assertEquals(0.3F, vertices.getFloat(16), 0.0001F, "state without the enable bit changes nothing");
        assertEquals(0.6F, vertices.getFloat(20), 0.0001F);
    }
}
