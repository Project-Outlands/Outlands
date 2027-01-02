package net.minecraftforge.client.render.registry;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * The explicit state supplied to an {@link ApiEntityLayer}.
 *
 * <p>A layer is drawn from inside a renderer that positions itself with the OpenGL matrix stack, so the transform
 * comes from the backend: {@link #modelView()} and {@link #modelViewProjection()} are what the legacy renderer was
 * in when it reached this layer. They are snapshots; the context does not expose or emulate the stack.</p>
 *
 * <p>{@code limbSwing}, {@code limbSwingAmount}, {@code ageInTicks}, {@code netHeadYaw}, {@code headPitch} and
 * {@code scale} are the values the renderer passes to every layer, so a model can be posed exactly as the legacy
 * layer would have posed it.</p>
 *
 * @param api                 the installed render API
 * @param frame               the frame snapshot at the dispatch point
 * @param view         the world view of the current renderer invocation
 * @param entity              the entity being drawn
 * @param x                   camera-relative x of the entity
 * @param y                   camera-relative y of the entity
 * @param z                   camera-relative z of the entity
 * @param partialTicks        the renderer's interpolation factor
 * @param limbSwing           the walk animation position
 * @param limbSwingAmount     the walk animation speed
 * @param ageInTicks          the animation counter
 * @param netHeadYaw          the head yaw relative to the body
 * @param headPitch           the head pitch
 * @param scale               the model scale, {@code 0.0625} for a vanilla biped model
 * @param slot                the armor slot this layer replaces, or null for a layer appended to the body
 * @param modelViewSnapshot           the transform the legacy renderer was in, as it has it
 * @param modelViewProjectionSnapshot the same transform in the render API's clip space
 */
public record EntityLayerContext(RenderApi api, FrameView frame, RenderView view, EntityLivingBase entity,
                                 double x, double y, double z, float partialTicks,
                                 float limbSwing, float limbSwingAmount, float ageInTicks,
                                 float netHeadYaw, float headPitch, float scale,
                                 @Nullable EntityEquipmentSlot slot,
                                 Matrix4fc modelViewSnapshot, Matrix4fc modelViewProjectionSnapshot) {

    public EntityLayerContext {
        if (view.purpose() != RenderView.Purpose.WORLD || view.camera() == null) {
            throw new IllegalArgumentException("a world render context requires an invocation camera");
        }
        if (api == null) {
            throw new IllegalArgumentException("an entity layer context always has a render API");
        }
        if (frame == null) {
            throw new IllegalArgumentException("an entity layer context always has a frame snapshot");
        }
        if (entity == null) {
            throw new IllegalArgumentException("an entity layer context always has an entity");
        }
        Objects.requireNonNull(modelViewSnapshot, "modelViewSnapshot");
        Objects.requireNonNull(modelViewProjectionSnapshot, "modelViewProjectionSnapshot");
    }

    public RenderView.Purpose purpose() {
        return view.purpose();
    }

    /** The world camera of this invocation, which need not be the frame camera. */
    public Camera camera() {
        return view.camera();
    }

    /** The transform the legacy renderer was in at this layer, as a fresh mutable matrix. */
    public Matrix4f modelView() {
        return new Matrix4f(modelViewSnapshot);
    }

    /**
     * Writes the transform the legacy renderer was in at this layer into {@code destination}.
     *
     * @return {@code destination}, for chaining
     */
    public Matrix4f modelView(Matrix4f destination) {
        Objects.requireNonNull(destination, "destination");
        return destination.set(modelViewSnapshot);
    }

    /** The transform the legacy renderer was in at this layer, in the render API's clip space, as a fresh matrix. */
    public Matrix4f modelViewProjection() {
        return new Matrix4f(modelViewProjectionSnapshot);
    }

    /**
     * Writes the transform the legacy renderer was in at this layer, in the render API's clip space, into
     * {@code destination}.
     *
     * @return {@code destination}, for chaining
     */
    public Matrix4f modelViewProjection(Matrix4f destination) {
        Objects.requireNonNull(destination, "destination");
        return destination.set(modelViewProjectionSnapshot);
    }
}
