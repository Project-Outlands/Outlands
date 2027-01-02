package net.minecraftforge.client.render.vertex;

import net.minecraft.entity.Entity;
import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.state.RenderState;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * The session's frame clock and world camera: what the render API's {@code frameView()} answers with.
 *
 * <p>The game loop starts each frame, terrain rendering establishes its camera, and the backend supplies the
 * current render interpolation. {@link FrameViewTracker} tracks the snapshots without depending on a device.</p>
 *
 * <p><b>Render thread only.</b></p>
 */
public final class FrameViews {

    private static final FrameViewTracker TRACKER = new FrameViewTracker();
    private static final Matrix4f TERRAIN_VIEW = new Matrix4f();
    private static final Matrix4f TERRAIN_PROJECTION = new Matrix4f();

    /** Where the game's interpolation factor comes from; 0 until a backend says. */
    private static volatile Supplier<Float> partialTicks = () -> 0.0F;

    private FrameViews() {}

    /**
     * Starts a frame at game-loop entry, before the timer update, with the size of the frame's own target.
     */
    public static void beginFrame(int width, int height) {
        TRACKER.beginFrame(System.nanoTime(), width, height);
    }

    /** Called at terrain-layer entry. Do not query the matrix stacks again for later layers or secondary views. */
    public static void captureTerrainCamera(Entity viewer, double partialTicks) {
        if (TRACKER.needsCamera() && RenderState.legacyTransform().readViewMatrices(TERRAIN_VIEW, TERRAIN_PROJECTION)) {
            camera(viewer.lastTickPosX + (viewer.posX - viewer.lastTickPosX) * partialTicks,
                    viewer.lastTickPosY + (viewer.posY - viewer.lastTickPosY) * partialTicks,
                    viewer.lastTickPosZ + (viewer.posZ - viewer.lastTickPosZ) * partialTicks,
                    TERRAIN_VIEW, TERRAIN_PROJECTION);
        }
    }

    /** Samples the actual entry matrices of a known world draw. Separate from the first terrain camera:
     * this never updates the frame clock or its current/previous camera. Render thread only. */
    public static @Nullable Camera captureWorldCamera(double originX, double originY, double originZ) {
        if (!RenderState.legacyTransform().readViewMatrices(TERRAIN_VIEW, TERRAIN_PROJECTION)) return null;
        return FrameViewTracker.cameraFromGl(originX, originY, originZ, TERRAIN_VIEW, TERRAIN_PROJECTION);
    }

    /**
     * Records the world camera the world pass has established. Called by the frame state at the point where the
     * game's model-view, the game's projection and the viewpoint are all in hand at once - the first terrain layer
     * of the frame - and the first camera of a frame is the one kept.
     *
     * <p>The game's matrices arrive in GL's convention. This method converts their projection to the API's Vulkan
     * clip space once, so every backend and every mod receives the same y-down, zero-to-one matrix.</p>
     */
    public static void camera(double originX, double originY, double originZ, Matrix4fc view, Matrix4fc projection) {
        TRACKER.camera(originX, originY, originZ, view, projection);
    }

    /**
     * Supplies the same interpolation factor the game uses for rendering, including its frozen value while
     * paused. The timer advances after {@link #beginFrame}, so read the source when a snapshot is requested.
     */
    /**
     * The interpolation the renderer is to use: the frozen one while the game is paused, the live timer otherwise.
     * The game's own getter is the only caller that has the real fields; a test calls this with its own.
     */
    public static float interpolation(boolean paused, float frozen, float live) {
        return paused ? frozen : live;
    }

    public static void partialTicksFrom(Supplier<Float> source) {
        if (source == null) {
            throw new IllegalArgumentException("the source of the frame's partial ticks must not be null");
        }
        partialTicks = source;
    }

    /** Render-thread frame identity for pass lifetimes; does not allocate a view or query interpolation. */
    public static long frame() {
        return TRACKER.frame();
    }

    /** The frame as it stands. A fresh snapshot each call; nothing in one changes afterwards. */
    public static FrameView current() {
        return TRACKER.snapshot(partialTicks.get());
    }

    /** Puts the holder back to "nothing has begun". Tests only. */
    static void resetForTests() {
        TRACKER.reset();
        partialTicks = () -> 0.0F;
    }
}
