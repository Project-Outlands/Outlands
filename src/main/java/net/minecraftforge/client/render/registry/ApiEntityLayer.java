package net.minecraftforge.client.render.registry;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;

/**
 * A layer drawn on a living entity through the portable {@link net.minecraftforge.client.render.api.RenderApi}.
 *
 * <p>Two kinds of layer reach this interface. An <em>armor</em> layer replaces what the item in an armor slot would
 * have drawn, the way {@code Item#getArmorModel} and the armor layer's own draw do in OpenGL. An <em>appended</em>
 * layer is drawn after every layer the renderer has, on entities of the registered class and its subclasses.</p>
 *
 * <p>The callback runs on the render thread, inside the dispatch for one visible entity. The context carries the
 * transform the legacy renderer was in when it reached the layer; it does not expose or emulate the GL matrix
 * stack.</p>
 */
@FunctionalInterface
public interface ApiEntityLayer {

    /**
     * Selects this invocation before drawing. Do not submit draw commands here; only {@code render} draws.
     * On an appended layer, both HIDE and PASS skip only this layer.
     * Exceptions propagate; they do not request a legacy retry.
     */
    default RenderDecision select(EntityLayerContext context, EntityLivingBase entity, ItemStack stack) {
        return RenderDecision.DRAW;
    }

    /**
     * Draws one layer for one entity.
     *
     * @param context the explicit render context for this dispatch
     * @param entity  the entity being drawn
     * @param stack   the item in the armor slot this layer replaces, or an empty stack for an appended layer
     */
    void render(EntityLayerContext context, EntityLivingBase entity, ItemStack stack);
}
