package net.minecraftforge.client.render.registry;

import net.minecraft.entity.Entity;

/**
 * An entity renderer that draws through the portable {@link net.minecraftforge.client.render.api.RenderApi}.
 *
 * <p>API renderers registered in {@link EntityRenderRegistry} take precedence over the legacy {@code Render#doRender}
 * call while a render API is installed. The legacy shadow, fire and debug passes still run afterwards. With no API
 * installed, the registry is invisible and the vanilla/Forge dispatcher keeps using the legacy renderer.</p>
 *
 * @param <T> the entity class handled by this renderer
 */
@FunctionalInterface
public interface ApiEntityRenderer<T extends Entity> {

    /**
     * Draws one entity.
     *
     * @param context the explicit render context for this dispatch
     * @param entity  the entity being drawn
     */
    void render(EntityRenderContext context, T entity);
}
