package net.minecraftforge.client.render.item;

import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.client.render.api.Rect;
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
 */
public interface ItemRenderApi {

    /** The answer when no backend offers the built-in item effect. */
    ItemRenderApi NONE = new ItemRenderApi() {
        @Override
        public boolean isAvailable() {
            return false;
        }

        @Override
        public boolean canRender(ItemStack stack, @Nullable World world, @Nullable EntityLivingBase entity) {
            return false;
        }

        @Override
        public boolean drawWorld(ItemStack stack, Matrix4fc viewProjection, Matrix4fc model,
                                 ItemCameraTransforms.TransformType transform, @Nullable World world,
                                 @Nullable EntityLivingBase entity) {
            return false;
        }

        @Override
        public boolean drawGui(ItemStack stack, int guiWidth, int guiHeight, float x, float y, float scale,
                               @Nullable Rect scissor) {
            return false;
        }
    };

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
