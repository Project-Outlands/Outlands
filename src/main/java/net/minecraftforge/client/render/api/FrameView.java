package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

/**
 * The frame being built, as the API sees it: which frame it is, when it began, what it is drawing into, and the
 * world camera it has established so far.
 *
 * <p><b>A snapshot, and safe to keep.</b> Nothing in a {@code FrameView} or its {@link Camera}s changes afterwards,
 * so a mod may hold one across a frame - which is what temporal work needs, since it compares this frame's camera
 * with {@link #previousCamera()}. Each call to {@link RenderApi#frameView()} answers with a fresh snapshot of the
 * frame as it stands at that moment, so a snapshot taken before the world pass has no camera and one taken after it
 * does.</p>
 *
 * <p><b>The camera is null until the world pass has drawn its first terrain layer</b>, and in every frame that draws
 * no world at all - the main menu, the loading screen. Everything a mod draws in the world is after that point
 * (entities, block entities, particles, weather, the hand, the HUD), so a mod that draws world geometry checks once
 * and draws. What is before it is the sky, which the world pass renders with a projection of its own; a sky effect
 * that wants the world camera has to wait for it or bring its own matrices.</p>
 *
 * <p><b>Reprojection</b> - moving a point seen last frame into this frame's clip space - is the whole reason the
 * previous camera is kept:</p>
 *
 * <pre>{@code
 * Camera now = view.camera(), before = view.previousCamera();
 * if (now == null || before == null) {
 *     return;                                       // nothing to reproject against
 * }
 * // A camera-relative point from last frame, as a world position (doubles), then as this frame wants it:
 * double wx = before.originX() + rel.x, wy = before.originY() + rel.y, wz = before.originZ() + rel.z;
 * vec4 clip = uViewProj * vec4(now.relative(wx, wy, wz), 1.0);
 * }</pre>
 *
 * <p><b>Render thread only</b>, like everything else that reads a frame.</p>
 *
 * @param frame          how many frames have begun, this one included; the first frame is 1, and 0 means no frame
 *                       has begun at all
 * @param time           seconds since the first frame began, fixed for the frame so that every draw in one frame
 *                       animates to the same instant. Real time, not game time: it keeps running while the game is
 *                       paused, which is what a shader's clock wants
 * @param delta          seconds since the previous frame began; 0 on the first frame
 * @param partialTicks   the game's interpolation factor for this frame, as it is at the moment of the call
 * @param viewport       the frame's own target - the window's framebuffer - in pixels, origin top left, like every
 *                       other {@link Rect} in this API. Not the GL viewport in effect when the mod asks, and not a
 *                       target the frame has switched into: it is the rectangle a full-screen pass covers and the one
 *                       {@link RenderApi#captureScene} reads while the frame is drawing into the window
 * @param camera         the world camera of this frame, or null before the world pass has drawn its first terrain
 *                       layer and in frames that draw no world
 * @param previousCamera the camera of the frame immediately before this one, or null when that frame had none.
 *                       It is the previous <em>frame's</em> camera, not the last camera the session saw: after a
 *                       frame without a world there is nothing to reproject against, and saying so is what lets a
 *                       mod skip rather than reproject everything to a stale viewpoint
 */
public record FrameView(long frame, double time, float delta, float partialTicks, Rect viewport,
                        @Nullable Camera camera, @Nullable Camera previousCamera) {

    public FrameView {
        if (frame < 0) {
            throw new IllegalArgumentException("a frame number counts frames begun, so it cannot be " + frame);
        }
        if (!(time >= 0.0)) {
            throw new IllegalArgumentException("a frame's time is seconds since the first frame, so it cannot be "
                    + time);
        }
        if (!(delta >= 0.0f)) {
            throw new IllegalArgumentException("a frame cannot take less than no time at all: " + delta);
        }
        if (viewport == null) {
            throw new IllegalArgumentException("a frame always has a target; without one every full-screen effect"
                    + " would have to guess its size");
        }
    }
}
