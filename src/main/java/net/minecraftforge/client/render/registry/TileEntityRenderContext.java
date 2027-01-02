package net.minecraftforge.client.render.registry;

import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import org.joml.Matrix4f;

import java.util.Objects;

/**
 * The explicit state supplied to an {@link ApiTileEntityRenderer}.
 *
 * <p>{@code x}, {@code y} and {@code z} are the tile entity's position relative to the camera origin, in the same
 * space as {@link Camera#viewProjection()}. They are the values the vanilla dispatcher passes to a tile entity
 * renderer, made available without reading the GL model-view matrix.</p>
 *
 * <p>{@link #modelView()} and {@link #modelViewProjection()} return fresh mutable matrices. A renderer may apply its
 * own facing, scale or animation transforms to them without changing the context or another renderer's draw.</p>
 *
 * @param api          the installed render API
 * @param frame        the frame snapshot at the dispatch point
 * @param view         the world view of the current renderer invocation
 * @param pos          the tile entity's block position
 * @param x            camera-relative x
 * @param y            camera-relative y
 * @param z            camera-relative z
 * @param partialTicks the dispatcher's interpolation factor
 * @param destroyStage the block destruction stage, or {@code -1}
 * @param alpha        the dispatcher's alpha value
 * @param renderPass   the Forge render pass currently being drawn
 */
public record TileEntityRenderContext(RenderApi api, FrameView frame, RenderView view, BlockPos pos, double x, double y, double z,
                                      float partialTicks, int destroyStage, float alpha, int renderPass) {

    public TileEntityRenderContext {
        if (view.purpose() != RenderView.Purpose.WORLD || view.camera() == null) {
            throw new IllegalArgumentException("a world render context requires an invocation camera");
        }
        if (api == null) {
            throw new IllegalArgumentException("a tile entity render context always has a render API");
        }
        if (frame == null) {
            throw new IllegalArgumentException("a tile entity render context always has a frame snapshot");
        }
        if (pos == null) {
            throw new IllegalArgumentException("a tile entity render context always has a block position");
        }
    }

    public RenderView.Purpose purpose() {
        return view.purpose();
    }

    /** The world camera of this invocation, which need not be the frame camera. */
    public Camera camera() {
        return view.camera();
    }

    /**
     * The camera view followed by a translation to this tile entity's camera-relative position.
     */
    public Matrix4f modelView() {
        return modelView(new Matrix4f());
    }

    /**
     * Writes the camera-relative model-view matrix into {@code destination}.
     *
     * @return {@code destination}, for chaining
     */
    public Matrix4f modelView(Matrix4f destination) {
        Camera camera = camera();
        Objects.requireNonNull(destination, "destination");
        return destination.set(camera.view()).translate((float) x, (float) y, (float) z);
    }

    /**
     * The camera view-projection followed by a translation to this tile entity's camera-relative position.
     */
    public Matrix4f modelViewProjection() {
        return modelViewProjection(new Matrix4f());
    }

    /**
     * Writes the camera-relative model-view-projection matrix into {@code destination}.
     *
     * @return {@code destination}, for chaining
     */
    public Matrix4f modelViewProjection(Matrix4f destination) {
        Camera camera = camera();
        Objects.requireNonNull(destination, "destination");
        return destination.set(camera.viewProjection()).translate((float) x, (float) y, (float) z);
    }
}
