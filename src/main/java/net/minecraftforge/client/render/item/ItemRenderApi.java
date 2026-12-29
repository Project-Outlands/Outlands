package net.minecraftforge.client.render.item;

import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.client.render.api.CapabilityGroup;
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

    /** Whether this stack can use the portable effect rather than a legacy built-in renderer or glint pass. */
    boolean canRender(ItemStack stack, @Nullable World world, @Nullable EntityLivingBase entity);

    /** Draws into the current target. Returns false when the caller should use its legacy fallback. */
    boolean drawWorld(ItemStack stack, Matrix4fc viewProjection, Matrix4fc model,
                      ItemCameraTransforms.TransformType transform, @Nullable World world,
                      @Nullable EntityLivingBase entity);

    /** Draws a GUI item in GUI coordinates. Returns false when the caller should use its legacy fallback. */
    boolean drawGui(ItemStack stack, int guiWidth, int guiHeight, float x, float y, float scale,
                    @Nullable Rect scissor);
}
