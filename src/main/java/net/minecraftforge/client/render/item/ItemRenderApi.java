package net.minecraftforge.client.render.item;

import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.RenderApi;

import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * The render API's built-in item effect.
 *
 * <p>Mods supply an {@link ItemStack}, a transform and matrices. The backend owns the vertex layout, shader, atlas
 * binding, tint handling, mesh cache and fallback decision. This is deliberately a higher-level entry point than
 * {@link net.minecraftforge.client.render.api.RenderApi#program}: standard item rendering must not require every porting
 * mod to author a shader.</p>
 *
 * <p>The current GL implementation uses an internal compatibility shader. A Vulkan implementation can replace that with
 * a Slang-compiled SPIR-V effect without changing this interface or any caller.</p>
 *
 * <p><b>Obtained through {@link RenderApi#itemRender()}, which refuses by name</b> unless
 * {@link CapabilityGroup#ITEM_EFFECT} is present: a mod that did not check {@code caps()} gets a sentence saying which
 * backend refused, not an object whose every method quietly answers {@code false}.</p>
 */
public interface ItemRenderApi {

    /**
     * Whether this backend offers the effect at all.
     *
     * <p>The same answer as {@code caps().supports(}{@link CapabilityGroup#ITEM_EFFECT}{@code )}, for a caller that
     * already holds the effect rather than the API. Asking {@link RenderApi#caps()} at {@code preInit} is how a mod
     * decides what to register; this is how a call site re-checks.</p>
     */
    boolean isAvailable();

    /**
     * Whether the stack's own model is supported. This does not check the destination of a later draw, and it does
     * not ask the model for a perspective: a draw can still decline the item for its transform or its target.
     */
    boolean canRender(ItemStack stack, @Nullable World world, @Nullable EntityLivingBase entity);

    /** Draws immediately into the current target. Returns false when the caller should use its fallback. */
    default boolean drawWorld(ItemStack stack, Matrix4fc viewProjection, Matrix4fc model,
                              ItemCameraTransforms.TransformType transform, @Nullable World world,
                              @Nullable EntityLivingBase entity) {
        return drawWorld(null, stack, viewProjection, model, transform, world, entity);
    }

    /**
     * Submits the world item to the caller's pass without closing it, or draws immediately if null.
     * Returns false if the effect declines the item.
     */
    boolean drawWorld(@Nullable Pass pass, ItemStack stack, Matrix4fc viewProjection, Matrix4fc model,
                      ItemCameraTransforms.TransformType transform, @Nullable World world,
                      @Nullable EntityLivingBase entity);

    /** Draws a GUI item into the current target. Returns false for unsupported items or a 3D icon without depth. */
    default boolean drawGui(ItemStack stack, int guiWidth, int guiHeight, float x, float y, float scale,
                            @Nullable Rect scissor) {
        return drawGui(null, stack, guiWidth, guiHeight, x, y, scale, scissor);
    }

    /**
     * Submits the GUI item to the caller's pass without closing it, or draws immediately if null. Position and
     * GUI dimensions are logical; the optional scissor is in pixels from the top left of the pass viewport.
     * Returns false without submitting the icon if the effect declines the item or the model the perspective
     * selected is 3D and {@link Pass#hasDepth()} is false. Flat icons do not need a depth attachment.
     */
    boolean drawGui(@Nullable Pass pass, ItemStack stack, int guiWidth, int guiHeight, float x, float y, float scale,
                    @Nullable Rect scissor);
}
