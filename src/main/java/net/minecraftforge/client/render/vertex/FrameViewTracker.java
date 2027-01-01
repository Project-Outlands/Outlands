package net.minecraftforge.client.render.vertex;

import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.Rect;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * The frame clock and the world camera, as {@link FrameViews} hands them to the render API.
 *
 * <p><b>Why this is a separate, instantiable class.</b> Every rule that matters here is a rule about a sequence of
 * frames - when the previous camera is kept, when it is dropped, which camera of a frame wins - and none of them
 * needs a device. Keeping them here, away from the backend that feeds them, is what makes them testable offline;
 * {@link FrameViews} is the session's one instance and adds nothing but the wiring.</p>
 *
 * <p><b>Render thread only.</b> No synchronisation, like the rest of the frame's state.</p>
 */
final class FrameViewTracker {

    private static final double NANOS_PER_SECOND = 1.0e9;

    /** How many frames have begun. Zero means none has, and a snapshot then says so rather than inventing one. */
    private long frame;
    private long firstNanos;
    private long lastNanos;
    private double time;
    private float delta;
    private Rect viewport = new Rect(0, 0, 0, 0);

    /** This frame's world camera, once the world pass has established one. */
    private @Nullable Camera camera;
    /** The camera of the frame before this one - or null when that frame had none. */
    private @Nullable Camera previousCamera;

    /**
     * Starts a frame: the number advances, the previous frame's camera becomes the previous camera, and this
     * frame's is empty until the world pass says otherwise.
     *
     * @param nowNanos a monotonic timestamp; {@code System.nanoTime()} is the one the backend uses
     * @param width    the frame's target in pixels
     * @param height   the frame's target in pixels
     */
    void beginFrame(long nowNanos, int width, int height) {
        // The target is built first: a negative extent is refused here, in the frame that produced it, rather than
        // in whatever mod asks for the view next.
        Rect target = new Rect(0, 0, width, height);
        if (frame > 0 && nowNanos < lastNanos) {
            throw new IllegalArgumentException("a frame cannot begin before the frame before it: " + nowNanos
                    + " < " + lastNanos);
        }
        if (frame == 0) {
            firstNanos = nowNanos;
            time = 0.0;
            delta = 0.0f;
        } else {
            time = (nowNanos - firstNanos) / NANOS_PER_SECOND;
            delta = (float) ((nowNanos - lastNanos) / NANOS_PER_SECOND);
        }
        lastNanos = nowNanos;
        frame++;
        viewport = target;
        previousCamera = camera;
        camera = null;
    }

    /** Checked before a backend reads either matrix; taking a snapshot just to check would allocate. */
    boolean needsCamera() {
        return frame != 0 && camera == null;
    }

    /**
     * Records the world camera the world pass has just established. The first one in a frame is the frame's; a
     * later one - the entity-outline pass, which may move the camera for a spectator, or a second view a mod renders
     * into a texture - is not, because the frame's own world view is what a mod drawing into the frame needs.
     *
     * <p>A camera recorded before any frame has begun belongs to no frame and is ignored: it would otherwise become
     * the first frame's "previous" camera, a viewpoint from a frame that never existed.</p>
     */
    void camera(double originX, double originY, double originZ, Matrix4fc view, Matrix4fc projection) {
        if (!needsCamera()) {
            return;
        }
        camera = cameraFromGl(originX, originY, originZ, view, projection);
    }

    /** Make an immutable camera for one call without setting or advancing the frame camera. */
    static Camera cameraFromGl(double originX, double originY, double originZ, Matrix4fc view, Matrix4fc projection) {
        // Copies, because the state these come from reuses its matrices: the camera outlives the call that made it
        // and is still the previous frame's camera in the next frame.
        Matrix4f viewCopy = new Matrix4f(view);
        Matrix4f projectionCopy = new Matrix4f(ClipSpaces.GL_TO_API).mul(projection);
        Matrix4f viewProjection = new Matrix4f(projectionCopy).mul(viewCopy);

        // An all-zero inverse rather than a refusal: the camera that cannot be inverted is the game's own (a window
        // of no size), and refusing it would throw from inside the world pass. Zero places every reconstructed
        // point at the origin, which is wrong and harmless, instead of NaN, which a mod's history would keep.
        Matrix4f inverse = new Matrix4f();
        if (invertible(viewProjection)) {
            viewProjection.invert(inverse);
        } else {
            inverse.zero();
        }

        // The eye is where the view matrix sends nothing: view space's origin, back in world space. In first
        // person without bobbing that is the origin itself; in third person it is behind it.
        double positionX = originX;
        double positionY = originY;
        double positionZ = originZ;
        if (invertible(viewCopy)) {
            Matrix4f inverseView = new Matrix4f();
            viewCopy.invert(inverseView);
            positionX += inverseView.m30();
            positionY += inverseView.m31();
            positionZ += inverseView.m32();
        }

        return new Camera(viewCopy.get(new float[16]), projectionCopy.get(new float[16]),
                viewProjection.get(new float[16]), inverse.get(new float[16]),
                originX, originY, originZ, positionX, positionY, positionZ);
    }

    /**
     * Whether an inverse of this matrix would be a number at all.
     *
     * <p>JOML's own test is a determinant of exactly zero, and it leaves the destination alone when it fails. A
     * determinant that is NaN or infinite - a projection built from a window of no size - passes that test and
     * produces NaN, so it is refused here as well.</p>
     */
    private static boolean invertible(Matrix4fc matrix) {
        float determinant = matrix.determinant();
        return determinant != 0.0f && Float.isFinite(determinant);
    }

    /** The frame as it stands, with the interpolation factor its caller read from the game. */
    FrameView snapshot(float partialTicks) {
        return new FrameView(frame, time, delta, partialTicks, viewport, camera, previousCamera);
    }

    /** Render-thread frame identity; unlike a snapshot, it does not need interpolation or camera data. */
    long frame() {
        return frame;
    }

    /** Puts the tracker back to "nothing has begun". Tests only. */
    void reset() {
        frame = 0;
        firstNanos = 0;
        lastNanos = 0;
        time = 0.0;
        delta = 0.0f;
        viewport = new Rect(0, 0, 0, 0);
        camera = null;
        previousCamera = null;
    }
}
