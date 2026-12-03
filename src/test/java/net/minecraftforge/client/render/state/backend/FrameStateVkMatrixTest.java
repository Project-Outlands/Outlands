package net.minecraftforge.client.render.state.backend;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The matrix plumbing a mod's projective mapping depends on: what a readback writes, and what a multiply composes.
 *
 * <p><b>Why this is worth testing off the GPU.</b> Betweenlands' sky rift builds its mapping out of three of these
 * calls - {@code glGetFloatv(GL_PROJECTION_MATRIX)}, {@code glGetFloatv(GL_MODELVIEW_MATRIX)}, and
 * {@code glMultMatrixf} twice on the texture stack - and a transpose or a wrong multiplication order anywhere in that
 * chain produces a matrix that looks plausible and maps every vertex tens of units outside the texture. The picture
 * says "black everywhere", which is also what a dozen unrelated faults look like. The composition is a pure function of
 * these calls, so it is settled here instead.</p>
 *
 * <p><b>What the mod actually does</b>, in its own order: mode TEXTURE, load identity, translate (0.5, 0.5, 0),
 * scale (0.5, 0.5, 1), multiply by the projection, multiply by the modelview. The generated coordinate is
 * {@code (T*S*P*M*(s,t,r,1)) / w}, and a sphere of radius 55 around the camera must land inside {@code [0,1]}.</p>
 */
class FrameStateVkMatrixTest {

    /** A GL-style perspective for a 854x480 window at 70 degrees, column-major, as glGetFloatv reports it. */
    private static float[] projection() {
        float aspect = 854.0F / 480.0F;
        float f = (float) (1.0 / Math.tan(Math.toRadians(70.0) / 2.0));
        return new float[] {
                f / aspect, 0, 0, 0,
                0, f, 0, 0,
                0, 0, -(1000.0F + 0.05F) / (1000.0F - 0.05F), -1,
                0, 0, -2 * 1000.0F * 0.05F / (1000.0F - 0.05F), 0};
    }

    @Test
    void aReadbackWritesColumnMajorAndNothingElse() {
        FrameStateVk state = new FrameStateVk();
        state.matrixMode(5889);                                   // GL_PROJECTION
        state.loadMatrix(buffer(projection()));

        FloatBuffer out = ByteBuffer.allocateDirect(16 * Float.BYTES).order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        state.readMatrix(2983, out);                              // GL_PROJECTION_MATRIX

        float[] written = new float[16];
        out.duplicate().rewind().get(written);
        // The w row of a perspective is (0,0,-1,0) at indices 11 and 15 in column-major order. If the readback
        // transposed, the -1 lands at index 14 instead and every mod that multiplies this matrix by anything gets a
        // rotation-like result whose w row is a rigid transform's - which is exactly the matrix the rift produced.
        assertEquals(-1.0F, written[11], "column 2, row 3: the perspective divide lives here");
        assertEquals(projection()[14], written[14], 1.0e-6F,
                "and the frustum term stays in column 3, which is where a transposed copy would not put it");
        for (int i = 0; i < 16; i++) {
            assertEquals(projection()[i], written[i], 1.0e-6F, "element " + i + " is unchanged");
        }
    }

    @Test
    void theRiftsCompositionMapsItsSphereOntoTheTexture() {
        FrameStateVk state = new FrameStateVk();
        // Half a turn about Y, which is what a modelview does to a sphere authored at +z: GL looks down -z, and a
        // sphere left at +z would be behind the camera - w comes out negative and the divide mirrors every
        // coordinate, which is one of the shapes the rift's wrong picture took.
        float[] view = new float[] {
                -1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, -1, 0,
                0, 0, 0, 1};
        state.matrixMode(5889);
        state.loadMatrix(buffer(projection()));
        state.matrixMode(5888);
        state.loadMatrix(buffer(view));

        // The mod's own sequence, through the same entry points it uses.
        state.matrixMode(5890);                                   // GL_TEXTURE
        state.loadIdentity();
        state.translate(0.5, 0.5, 0.0);
        state.scale(0.5F, 0.5F, 1.0F);
        state.multiply(buffer(projection()));
        state.multiply(buffer(view));

        float[] texture = state.textureMatrix();
        assertTrue(texture != null, "the texture matrix is not the identity, so it is reported");

        // A point on the sphere's surface, straight ahead: 55 units in front of the camera.
        float[] uv = apply(texture, 0.0F, 0.0F, 55.0F);
        assertEquals(0.5F, uv[0], 0.02F, "the centre of the sphere maps to the centre of the texture");
        assertEquals(0.5F, uv[1], 0.02F, "in both axes");
        assertEquals(55.0F, uv[2], 0.5F, "and w is the distance in front of the camera, not a fraction of one");

        // And a point near the edge of the sphere, which must stay inside the texture.
        float[] edge = apply(texture, 20.0F, 0.0F, 51.0F);
        assertTrue(edge[0] >= 0.0F && edge[0] <= 1.0F, "the sphere's edge stays inside the texture: " + edge[0]);
        assertTrue(edge[1] >= 0.0F && edge[1] <= 1.0F, "in both axes: " + edge[1]);
    }

    @Test
    void aMultiplyReadsSixteenFloatsFromTheCallersPosition() {
        // GL reads from the buffer's position and leaves it there: a mod that wraps a slice of a larger array relies
        // on it, and one that reuses a flipped buffer would otherwise multiply by the matrix before the one it means.
        FrameStateVk state = new FrameStateVk();
        state.matrixMode(5890);
        state.loadIdentity();

        FloatBuffer padded = FloatBuffer.allocate(20);
        padded.position(4);
        padded.put(new float[] {
                2, 0, 0, 0,
                0, 2, 0, 0,
                0, 0, 2, 0,
                0, 0, 0, 2});
        padded.position(4);
        state.multiply(padded);

        assertEquals(4, padded.position(), "the caller's position is left alone");
        float[] texture = state.textureMatrix();
        assertEquals(2.0F, texture[0], 1.0e-6F, "the scale of the matrix that was handed over, read from position 4");
        assertEquals(2.0F, texture[5], 1.0e-6F);
    }

    /** {@code (M * (x,y,z,1))} divided by its own w, the way the immediate-mode path uses the texture matrix. */
    private static float[] apply(float[] m, float x, float y, float z) {
        float sx = m[0] * x + m[4] * y + m[8] * z + m[12];
        float sy = m[1] * x + m[5] * y + m[9] * z + m[13];
        float sw = m[3] * x + m[7] * y + m[11] * z + m[15];
        return new float[] {sx / sw, sy / sw, sw};
    }

    private static FloatBuffer buffer(float[] values) {
        FloatBuffer buffer = ByteBuffer.allocateDirect(values.length * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        buffer.put(values).rewind();
        return buffer;
    }

    /** Kept so the test says what it means: JOML's storage is column-major, like GL's. */
    private static String describe(Matrix4f matrix) {
        return matrix.toString();
    }
}
