package net.minecraftforge.client.render.registry;

import net.minecraft.tileentity.TileEntity;

/**
 * A tile entity renderer that draws through the portable {@link net.minecraftforge.client.render.api.RenderApi}.
 *
 * <p>API renderers registered in {@link TileEntityRenderRegistry} take precedence over legacy
 * {@code TileEntitySpecialRenderer}s while a render API is installed. If no API is installed, the registry is
 * invisible and the vanilla/Forge dispatcher keeps using the legacy renderer.</p>
 *
 * <p>The callback runs on the render thread, inside the dispatcher call for one visible tile entity. The context
 * carries the camera-relative block position and the frame camera; it does not expose or emulate the GL matrix
 * stack.</p>
 *
 * @param <T> the tile entity class handled by this renderer
 */
@FunctionalInterface
public interface ApiTileEntityRenderer<T extends TileEntity> {

    /**
     * Draws one tile entity.
     *
     * @param context    the explicit render context for this dispatch
     * @param tileEntity the tile entity being drawn
     */
    void render(TileEntityRenderContext context, T tileEntity);
}
