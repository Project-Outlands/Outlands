package net.minecraftforge.client.render.api;

import java.util.Arrays;

/**
 * The world camera of one frame: where the eye is, and the four matrices that take world geometry to the screen.
 *
 * <p><b>Camera-relative, because that is the space every backend computes in.</b> None of the matrices carries the
 * camera's world position: a float matrix that did would lose centimetres a few hundred thousand blocks from spawn,
 * and the jitter it produced would be in the mod's effect rather than anywhere a reader could see it. What a mod
 * subtracts in double precision first - {@link #relative(double, double, double)} - and what the matrices then take
 * is a position measured from {@link #originX() the origin}:</p>
 *
 * <pre>{@code
 * Camera cam = api.frameView().camera();
 * if (cam == null) {
 *     return;                      // this frame has not drawn a world yet
 * }
 * uniforms.mat4("uViewProj", cam.viewProjection());
 * uniforms.vec3("uRel", cam.relative(x, y, z));   // a world position, as the shader wants it
 * }</pre>
 *
 * <p><b>The convention is GL's, in every matrix.</b> Sixteen floats, column-major - the same order
 * {@link Uniforms#mat4(String, float[])} takes - and clip space with y up and z in {@code [-w, w]}. That is what an
 * API draw's {@code gl_Position} is in as well: the backend turns it into its own convention (y through the
 * viewport, z in the shader it compiles for the mod), so a mod writes one shader for every backend and never flips or
 * remaps anything itself.</p>
 *
 * <p><b>Reading a position back out of a depth capture.</b> A {@link SceneSource#DEPTH} capture holds window depth in
 * {@code [0, 1]}, and a capture into an API texture has GL's orientation ({@code v = 0} is the bottom row). So for a
 * texel at {@code (u, v)} with depth {@code d}:</p>
 *
 * <pre>{@code
 * vec4 p = uInvViewProj * vec4(2.0 * u - 1.0, 2.0 * v - 1.0, 2.0 * d - 1.0, 1.0);
 * vec3 relative = p.xyz / p.w;     // from the origin; add it in doubles for a world position
 * }</pre>
 *
 * <p><b>Nothing here changes after it is made.</b> A camera is one frame's, and the same instance is the previous
 * frame's camera in the next frame's {@link FrameView#previousCamera()} - which is why the accessors hand out
 * copies. A mod that wrote into one would be rewriting history, and a reprojection would then be wrong in a way that
 * only shows on the frames where something moved.</p>
 *
 * @param view                  camera-relative world to view space: the game's own model-view, which carries the
 *                              rotation and the eye's offset from the origin (eye height, third-person distance,
 *                              view bobbing) and no world position
 * @param projection            view space to clip space, as the world pass drew the terrain with it
 * @param viewProjection        {@code projection * view}: camera-relative world to clip space
 * @param inverseViewProjection clip space back to camera-relative world; all zeros when the camera cannot be
 *                              inverted at all, which puts every reconstructed point at the origin rather than
 *                              scattering NaNs through a mod's history buffers
 * @param originX               the world x of the point camera-relative coordinates are measured from: the view
 *                              entity's interpolated position
 * @param originY               the world y of that point
 * @param originZ               the world z of that point
 * @param positionX             the world x of the eye itself: the origin plus what {@code view} offsets it by, so
 *                              equal to the origin in first person and behind it in third
 * @param positionY             the world y of the eye
 * @param positionZ             the world z of the eye
 */
public record Camera(float[] view, float[] projection, float[] viewProjection, float[] inverseViewProjection,
                     double originX, double originY, double originZ,
                     double positionX, double positionY, double positionZ) {

    public Camera {
        view = matrix("view", view);
        projection = matrix("projection", projection);
        viewProjection = matrix("viewProjection", viewProjection);
        inverseViewProjection = matrix("inverseViewProjection", inverseViewProjection);
    }

    private static float[] matrix(String name, float[] values) {
        if (values == null) {
            throw new IllegalArgumentException(name + " is null: a camera without it cannot place anything");
        }
        if (values.length != 16) {
            throw new IllegalArgumentException(name + " is " + values.length + " floats, and a 4x4 matrix is 16");
        }
        return values.clone();
    }

    @Override
    public float[] view() {
        return view.clone();
    }

    @Override
    public float[] projection() {
        return projection.clone();
    }

    @Override
    public float[] viewProjection() {
        return viewProjection.clone();
    }

    @Override
    public float[] inverseViewProjection() {
        return inverseViewProjection.clone();
    }

    /**
     * A world position as the matrices here want it: measured from the origin, in single precision.
     *
     * <p>The subtraction is what has to be done in double precision, and this is where it is done. A mod that
     * subtracts the origin in a shader has already lost the precision by then - the two world coordinates are
     * floats before the shader ever sees them.</p>
     */
    public float[] relative(double worldX, double worldY, double worldZ) {
        return new float[] {(float) (worldX - originX), (float) (worldY - originY), (float) (worldZ - originZ)};
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Camera camera)) {
            return false;
        }
        return Arrays.equals(view, camera.view)
                && Arrays.equals(projection, camera.projection)
                && Arrays.equals(viewProjection, camera.viewProjection)
                && Arrays.equals(inverseViewProjection, camera.inverseViewProjection)
                && Double.compare(originX, camera.originX) == 0
                && Double.compare(originY, camera.originY) == 0
                && Double.compare(originZ, camera.originZ) == 0
                && Double.compare(positionX, camera.positionX) == 0
                && Double.compare(positionY, camera.positionY) == 0
                && Double.compare(positionZ, camera.positionZ) == 0;
    }

    @Override
    public int hashCode() {
        int result = Arrays.hashCode(view);
        result = 31 * result + Arrays.hashCode(projection);
        result = 31 * result + Arrays.hashCode(viewProjection);
        result = 31 * result + Arrays.hashCode(inverseViewProjection);
        result = 31 * result + Double.hashCode(originX);
        result = 31 * result + Double.hashCode(originY);
        result = 31 * result + Double.hashCode(originZ);
        result = 31 * result + Double.hashCode(positionX);
        result = 31 * result + Double.hashCode(positionY);
        result = 31 * result + Double.hashCode(positionZ);
        return result;
    }

    @Override
    public String toString() {
        return "Camera[origin=(" + originX + ", " + originY + ", " + originZ + "), position=("
                + positionX + ", " + positionY + ", " + positionZ + "), view=" + Arrays.toString(view)
                + ", projection=" + Arrays.toString(projection)
                + ", viewProjection=" + Arrays.toString(viewProjection)
                + ", inverseViewProjection=" + Arrays.toString(inverseViewProjection) + ']';
    }
}
