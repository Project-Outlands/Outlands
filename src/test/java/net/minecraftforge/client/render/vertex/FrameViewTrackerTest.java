package net.minecraftforge.client.render.vertex;

import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.Rect;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rules of the frame clock and the world camera, none of which needs a device.
 *
 * <p><b>What is worth pinning here.</b> Three things go wrong silently if they go wrong at all: a camera that
 * survives into a frame that has none (a mod then reprojects against a viewpoint from somewhere else), a camera
 * that is not the frame's own (the entity-outline pass and a mod's second view both arrive after the world pass),
 * and a convention that is remapped on the way out (a projection handed over in the backend's convention would put
 * a mod's geometry at the wrong depth against the terrain, which is a wrong picture with nothing to read).</p>
 */
class FrameViewTrackerTest {

    private static final long SECOND = 1_000_000_000L;

    private final FrameViewTracker tracker = new FrameViewTracker();

    /** A camera that looks along -x in world space, with the eye 1.62 above the origin: {@code v = R * (p - eye)}. */
    private static Matrix4f view() {
        return new Matrix4f().rotateY((float) Math.toRadians(90.0)).translate(0.0f, -1.62f, 0.0f);
    }

    /** GL's perspective: y up, clip z in [-w, w]. */
    private static Matrix4f projection() {
        return new Matrix4f().setPerspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1024.0f, false);
    }

    /** The same projection in the API's Vulkan clip space. */
    private static Matrix4f vulkanProjection() {
        return new Matrix4f(
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, -1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 0.5f, 0.0f,
                0.0f, 0.0f, 0.5f, 1.0f).mul(projection());
    }

    private static float[] transform(float[] m, float x, float y, float z) {
        return new float[] {
                m[0] * x + m[4] * y + m[8] * z + m[12],
                m[1] * x + m[5] * y + m[9] * z + m[13],
                m[2] * x + m[6] * y + m[10] * z + m[14],
                m[3] * x + m[7] * y + m[11] * z + m[15],
        };
    }

    @Test
    void nothingHasBegunUntilAFrameBegins() {
        FrameView view = tracker.snapshot(0.0f);

        assertEquals(0, view.frame(), "zero says no frame has begun; a made-up first frame would be a lie");
        assertEquals(0.0, view.time());
        assertEquals(0.0f, view.delta());
        assertEquals(new Rect(0, 0, 0, 0), view.viewport());
        assertNull(view.camera());
        assertNull(view.previousCamera());
    }

    @Test
    void aCameraRecordedBeforeAnyFrameBeganBelongsToNoFrame() {
        tracker.camera(1.0, 2.0, 3.0, view(), projection());

        assertNull(tracker.snapshot(0.0f).camera());

        tracker.beginFrame(SECOND, 1920, 1080);
        FrameView first = tracker.snapshot(0.0f);
        assertNull(first.camera(), "the camera recorded before the frame began is not this frame's");
        assertNull(first.previousCamera(), "and it is not the previous frame's either: there was no previous frame");
    }

    @Test
    void theFirstFrameIsFrameOneAtTimeZeroAndTheNextOnesAreSecondsApart() {
        tracker.beginFrame(10 * SECOND, 1920, 1080);
        FrameView first = tracker.snapshot(0.0f);
        assertEquals(1, first.frame());
        assertEquals(0.0, first.time(), "the clock starts at the first frame, whatever the timestamp says");
        assertEquals(0.0f, first.delta());

        tracker.beginFrame(10 * SECOND + SECOND / 2, 1920, 1080);
        FrameView second = tracker.snapshot(0.0f);
        assertEquals(2, second.frame());
        assertEquals(0.5, second.time(), 1.0e-9);
        assertEquals(0.5f, second.delta(), 1.0e-6f);

        tracker.beginFrame(10 * SECOND + 3 * SECOND / 4, 1920, 1080);
        FrameView third = tracker.snapshot(0.0f);
        assertEquals(3, third.frame());
        assertEquals(0.75, third.time(), 1.0e-9, "time is measured from the first frame, not from the last");
        assertEquals(0.25f, third.delta(), 1.0e-6f, "and the delta is this frame's start from the last one's");
    }

    @Test
    void theViewportIsTheTargetTheFrameWasBegunWith() {
        tracker.beginFrame(SECOND, 1920, 1080);
        assertEquals(new Rect(0, 0, 1920, 1080), tracker.snapshot(0.0f).viewport());

        tracker.beginFrame(2 * SECOND, 2560, 1440);
        assertEquals(new Rect(0, 0, 2560, 1440), tracker.snapshot(0.0f).viewport(),
                "a resize is a new frame's target, and the old size would size every capture texture wrong");

        assertThrows(IllegalArgumentException.class, () -> tracker.beginFrame(3 * SECOND, -1, 1080),
                "a negative extent is refused where the frame begins, not in whichever mod asks next");
    }

    @Test
    void aFrameCannotBeginBeforeTheOneBeforeIt() {
        tracker.beginFrame(5 * SECOND, 1920, 1080);

        assertThrows(IllegalArgumentException.class, () -> tracker.beginFrame(4 * SECOND, 1920, 1080),
                "a clock that runs backwards would make the delta negative, and a mod's animation would step back");
    }

    @Test
    void theCameraAppearsWhenTheWorldPassEstablishesItAndIsThePreviousOneInTheNextFrame() {
        tracker.beginFrame(SECOND, 1920, 1080);
        assertNull(tracker.snapshot(0.0f).camera(), "a frame has no world camera before the world pass says so");

        tracker.camera(100.5, 64.0, -200.25, view(), projection());
        Camera established = tracker.snapshot(0.0f).camera();
        assertEquals(100.5, established.originX());
        assertNull(tracker.snapshot(0.0f).previousCamera(), "there was no frame before this one");

        tracker.beginFrame(2 * SECOND, 1920, 1080);
        FrameView next = tracker.snapshot(0.0f);
        assertNull(next.camera(), "the new frame has not drawn a world yet");
        assertSame(established, next.previousCamera(), "the same object, so what a mod kept is still valid");
    }

    @Test
    void aFrameWithoutACameraLeavesTheNextFrameWithoutOneToReprojectAgainst() {
        tracker.beginFrame(SECOND, 1920, 1080);
        tracker.camera(0.0, 64.0, 0.0, view(), projection());

        tracker.beginFrame(2 * SECOND, 1920, 1080);   // the menu, or anything else that draws no world
        tracker.beginFrame(3 * SECOND, 1920, 1080);

        FrameView view = tracker.snapshot(0.0f);
        assertNull(view.camera());
        assertNull(view.previousCamera(),
                "the frame before this one had no world, so there is nothing to reproject against - a stale camera"
                        + " here would reproject a whole frame to a viewpoint that was never drawn");
    }

    @Test
    void theFirstCameraOfAFrameIsTheFrames() {
        assertFalse(tracker.needsCamera());
        tracker.beginFrame(SECOND, 1920, 1080);
        assertTrue(tracker.needsCamera());
        tracker.camera(1.0, 2.0, 3.0, view(), projection());
        assertFalse(tracker.needsCamera(), "later layers must not query the matrix stacks again");

        // The entity-outline pass, which moves the camera for a spectator, and a mod's second view, which moves it
        // for its own framebuffer: both arrive after the world pass and neither is the frame's world view.
        tracker.camera(900.0, 900.0, 900.0, new Matrix4f().translate(0.0f, 0.0f, -4.0f), projection());

        Camera camera = tracker.snapshot(0.0f).camera();
        assertEquals(1.0, camera.originX());
        assertEquals(2.0, camera.originY());
        assertEquals(3.0, camera.originZ());
        tracker.beginFrame(2 * SECOND, 1920, 1080);
        assertTrue(tracker.needsCamera());
    }

    @Test
    void theMatricesAreConvertedToVulkanClipSpace() {
        tracker.beginFrame(SECOND, 1920, 1080);
        tracker.camera(0.0, 64.0, 0.0, view(), projection());
        Camera camera = tracker.snapshot(0.0f).camera();

        assertArrayEquals(view().get(new float[16]), camera.view(),
                "the view is world-to-view and needs no clip-space conversion");
        assertArrayEquals(vulkanProjection().get(new float[16]), camera.projection(),
                "the projection is converted once, at the API boundary");
        assertArrayEquals(new Matrix4f(vulkanProjection()).mul(view()).get(new float[16]), camera.viewProjection());
        assertEquals(-1.0f, camera.projection()[11], 1.0e-6f,
                "Vulkan's perspective builds w from -z, so the w row's z column is still -1");
        assertTrue(projection().m11() > 0.0f, "GL's y row points up");
        assertTrue(camera.projection()[5] < 0.0f, "the Vulkan y row points down");
    }

    @Test
    void theInverseTakesClipSpaceBackToWhereThePointWas() {
        tracker.beginFrame(SECOND, 1920, 1080);
        tracker.camera(100.5, 64.0, -200.25, view(), projection());
        Camera camera = tracker.snapshot(0.0f).camera();
        float[] p = camera.relative(104.0, 70.0, -190.0);

        float[] clip = transform(camera.viewProjection(), p[0], p[1], p[2]);
        assertTrue(clip[3] > 0.0f, "the point has to be in front of the camera for the divide to mean anything");
        float[] back = transform(camera.inverseViewProjection(), clip[0] / clip[3], clip[1] / clip[3],
                clip[2] / clip[3]);

        assertEquals(p[0], back[0] / back[3], 1.0e-3f);
        assertEquals(p[1], back[1] / back[3], 1.0e-3f);
        assertEquals(p[2], back[2] / back[3], 1.0e-3f);
    }

    @Test
    void theDepthRecipeInTheJavadocReconstructsThePointThatProducedTheDepth() {
        tracker.beginFrame(SECOND, 1920, 1080);
        tracker.camera(100.5, 64.0, -200.25, view(), projection());
        Camera camera = tracker.snapshot(0.0f).camera();
        float[] p = camera.relative(104.0, 70.0, -190.0);

        float[] clip = transform(camera.viewProjection(), p[0], p[1], p[2]);
        float u = (clip[0] / clip[3] + 1.0f) / 2.0f;
        float v = (clip[1] / clip[3] + 1.0f) / 2.0f;
        float d = clip[2] / clip[3];
        assertTrue(d > 0.0f && d < 1.0f, "Vulkan window depth is [0, 1]");

        float[] q = transform(camera.inverseViewProjection(), 2.0f * u - 1.0f, 2.0f * v - 1.0f, d);

        assertEquals(p[0], q[0] / q[3], 1.0e-3f);
        assertEquals(p[1], q[1] / q[3], 1.0e-3f);
        assertEquals(p[2], q[2] / q[3], 1.0e-3f);
    }

    @Test
    void theEyeIsTheOriginPlusWhatTheViewOffsetsItBy() {
        tracker.beginFrame(SECOND, 1920, 1080);

        // First person: the view is a rotation and nothing else, so the eye is the origin.
        tracker.camera(10.0, 64.0, 20.0, new Matrix4f().rotateY(0.7f), projection());
        Camera firstPerson = tracker.snapshot(0.0f).camera();
        assertEquals(10.0, firstPerson.positionX(), 1.0e-5);
        assertEquals(64.0, firstPerson.positionY(), 1.0e-5);
        assertEquals(20.0, firstPerson.positionZ(), 1.0e-5);

        // Third person: the game translates by the eye height and by the distance and then rotates, so the eye is
        // 1.62 above the origin and 4 back along the rotated z - which for a quarter turn about y, looking along +x,
        // is 4 blocks at -x.
        tracker.beginFrame(2 * SECOND, 1920, 1080);
        tracker.camera(10.0, 64.0, 20.0,
                new Matrix4f().translate(0.0f, -1.62f, 0.0f).translate(0.0f, 0.0f, -4.0f)
                        .rotateY((float) Math.toRadians(90.0)),
                projection());
        Camera thirdPerson = tracker.snapshot(0.0f).camera();
        assertEquals(6.0, thirdPerson.positionX(), 1.0e-5);
        assertEquals(65.62, thirdPerson.positionY(), 1.0e-5);
        assertEquals(20.0, thirdPerson.positionZ(), 1.0e-5);
        assertEquals(10.0, thirdPerson.originX(), "the origin stays where the view entity is");
    }

    @Test
    void aCameraThatCannotBeInvertedSaysSoWithZerosRatherThanRefusing() {
        tracker.beginFrame(SECOND, 1920, 1080);
        tracker.camera(10.0, 64.0, 20.0, new Matrix4f(), new Matrix4f().zero());
        Camera camera = tracker.snapshot(0.0f).camera();

        assertArrayEquals(new float[16], camera.inverseViewProjection(),
                "a window of no size is the game's own broken camera; throwing from inside the world pass would be"
                        + " worse than a frame that places nothing, and NaN would stay in a mod's history buffers");
        assertEquals(10.0, camera.positionX(), 1.0e-5, "with a view that says nothing about an offset, the eye is"
                + " the origin");
        assertEquals(64.0, camera.positionY(), 1.0e-5);
        assertEquals(20.0, camera.positionZ(), 1.0e-5);
    }

    @Test
    void aRelativePositionIsSubtractedInDoublePrecision() {
        tracker.beginFrame(SECOND, 1920, 1080);
        tracker.camera(29_999_999.0, 64.0, 0.0, view(), projection());
        Camera camera = tracker.snapshot(0.0f).camera();

        assertArrayEquals(new float[] {1.0f, 0.0f, 0.0f}, camera.relative(30_000_000.0, 64.0, 0.0),
                "at thirty million blocks a float is two blocks apart, so subtracting the two in a shader - which is"
                        + " where they are already floats - would put this point two blocks away");
    }

    @Test
    void aCameraKeepsItsOwnMatrices() {
        Matrix4f view = view();
        Matrix4f projection = projection();
        tracker.beginFrame(SECOND, 1920, 1080);
        tracker.camera(0.0, 64.0, 0.0, view, projection);
        Camera camera = tracker.snapshot(0.0f).camera();
        float[] before = camera.viewProjection();

        // The state these came from reuses its matrices for the next call.
        view.identity();
        projection.identity();

        assertArrayEquals(before, camera.viewProjection(), "the camera outlives the call that made it");
        assertNotSame(before, camera.viewProjection(), "and every read is a copy, so a mod cannot rewrite history");
        camera.viewProjection()[0] = 99.0f;
        assertArrayEquals(before, camera.viewProjection());
    }

    @Test
    void theHolderAnswersBeforeAnyFrameAndReadsTheInterpolationFactorWhenAsked() {
        FrameViews.resetForTests();
        assertEquals(0, FrameViews.current().frame());
        assertEquals(0.0f, FrameViews.current().partialTicks(), "nothing has said where the game's value comes from");

        AtomicReference<Float> ticks = new AtomicReference<>(0.25f);
        FrameViews.partialTicksFrom(ticks::get);
        FrameViews.beginFrame(1920, 1080);
        assertEquals(1, FrameViews.current().frame());
        assertEquals(new Rect(0, 0, 1920, 1080), FrameViews.current().viewport());
        assertEquals(0.25f, FrameViews.current().partialTicks());

        ticks.set(0.5f);
        assertEquals(0.5f, FrameViews.current().partialTicks(),
                "the game computes a frame's factor after the frame begins, so it is read when a mod asks");
        assertEquals(1, FrameViews.current().frame());

        assertThrows(IllegalArgumentException.class, () -> FrameViews.partialTicksFrom(null));
        FrameViews.resetForTests();
    }
}
