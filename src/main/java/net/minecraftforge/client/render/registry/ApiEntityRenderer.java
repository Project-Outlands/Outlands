package net.minecraftforge.client.render.registry;

import net.minecraft.entity.Entity;

/**
 * An entity renderer that draws through the portable {@link net.minecraftforge.client.render.api.RenderApi}.
 *
 * <p>In a known world view with an installed API, {@link EntityRenderRegistry} asks this renderer whether to
 * replace the legacy {@code Render#doRender} call. The legacy shadow, fire and debug passes still run afterwards. With no API
 * installed, the registry is invisible and the vanilla/Forge dispatcher keeps using the legacy renderer.</p>
 *
 * @param <T> the entity class handled by this renderer
 */
@FunctionalInterface
public interface ApiEntityRenderer<T extends Entity> {

    /**
     * Selects this invocation before drawing. Do not submit draw commands here; only {@code render} draws.
     * Exceptions propagate; they do not request a legacy retry.
     */
    default RenderDecision select(EntityRenderContext context, T entity) {
        return RenderDecision.DRAW;
    }

    /**
     * Draws one entity.
     *
     * @param context the explicit render context for this dispatch
     * @param entity  the entity being drawn
     */
    void render(EntityRenderContext context, T entity);
}
