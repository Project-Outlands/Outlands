/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.client.registry;

import com.google.common.collect.Maps;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.Item;
import net.minecraft.util.ResourceLocation;
import org.apache.commons.lang3.ArrayUtils;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.client.render.registry.ApiEntityLayer;
import net.minecraftforge.client.render.registry.ApiEntityRenderer;
import net.minecraftforge.client.render.registry.ApiTileEntityRenderer;
import net.minecraftforge.client.render.registry.EntityLayerRegistry;
import net.minecraftforge.client.render.registry.EntityRenderRegistry;
import net.minecraftforge.client.render.registry.TileEntityRenderRegistry;
import net.minecraftforge.fml.common.registry.GameRegistry;

import java.util.Map;

public class ClientRegistry
{
    private static Map<Class<? extends Entity>, ResourceLocation> entityShaderMap = Maps.newHashMap();

    /**
     *
     * Utility method for registering a tile entity and it's renderer at once - generally you should register them separately
     *
     * @param tileEntityClass
     * @param id
     * @param specialRenderer
     */
    public static <T extends TileEntity> void registerTileEntity(Class<T> tileEntityClass, String id, TileEntitySpecialRenderer<? super T> specialRenderer)
    {
        GameRegistry.registerTileEntity(tileEntityClass, id);
        bindTileEntitySpecialRenderer(tileEntityClass, specialRenderer);
    }

    public static <T extends TileEntity> void bindTileEntitySpecialRenderer(Class<T> tileEntityClass, TileEntitySpecialRenderer<? super T> specialRenderer)
    {
        TileEntityRendererDispatcher.instance.renderers.put(tileEntityClass, specialRenderer);
        specialRenderer.setRendererDispatcher(TileEntityRendererDispatcher.instance);
    }

    /**
     * Registers a tile entity renderer that draws through the portable render API.
     *
     * <p>In a known world view, an installed API renderer can draw, hide or pass to a legacy special renderer. Registering
     * while no API is installed is refused by name rather than accepted and quietly ignored; a mod that wants the
     * legacy renderer to keep running there asks {@code RenderApi.get().caps()} first.</p>
     *
     * <p>Which list a tile entity is drawn from is decided when its chunk is compiled, so a registration made after
     * that reaches the tile entities of chunks compiled later. Register during client setup.</p>
     *
     * @param tileEntityClass the exact tile entity class to register
     * @param renderer        the API renderer
     * @throws net.minecraftforge.client.render.api.UnsupportedCapability if no render API is installed
     * @throws IllegalArgumentException if the class already has an API renderer
     */
    public static <T extends TileEntity> void bindTileEntityRenderer(Class<T> tileEntityClass, ApiTileEntityRenderer<? super T> renderer)
    {
        TileEntityRenderRegistry.register(tileEntityClass, renderer);
    }

    /**
     * Registers an entity renderer that draws through the portable render API.
     *
     * <p>In a known world view, an installed API renderer can draw, hide or pass the body to the legacy renderer. The legacy
     * shadow, fire and debug passes still run. Registering while no API is installed is refused by name rather than
     * accepted and quietly ignored. An entity class with no legacy renderer is dispatched here too, so an API
     * renderer can be the only renderer an entity has.</p>
     *
     * @param entityClass the exact entity class to register
     * @param renderer    the API renderer
     * @throws net.minecraftforge.client.render.api.UnsupportedCapability if no render API is installed
     * @throws IllegalArgumentException if the class already has an API renderer
     */
    public static <T extends Entity> void bindEntityRenderer(Class<T> entityClass, ApiEntityRenderer<? super T> renderer)
    {
        EntityRenderRegistry.register(entityClass, renderer);
    }

    /**
     * Registers an API tile entity renderer and selects whether it uses the global tile entity list.
     *
     * @param tileEntityClass the exact tile entity class to register
     * @param global          true for the global list, false for the compiled chunk list
     * @param renderer        the API renderer
     * @throws net.minecraftforge.client.render.api.UnsupportedCapability if no render API is installed
     * @throws IllegalArgumentException if the class already has an API renderer
     */
    public static <T extends TileEntity> void bindTileEntityRenderer(Class<T> tileEntityClass, boolean global, ApiTileEntityRenderer<? super T> renderer)
    {
        TileEntityRenderRegistry.register(tileEntityClass, global, renderer);
    }

    /**
     * Removes the API entity renderer registered for exactly this class.
     *
     * @return whether there was one
     */
    public static boolean unbindEntityRenderer(Class<? extends Entity> entityClass)
    {
        return EntityRenderRegistry.unregister(entityClass);
    }

    /**
     * Removes the API tile entity renderer registered for exactly this class.
     *
     * @return whether there was one
     */
    public static boolean unbindTileEntityRenderer(Class<? extends TileEntity> tileEntityClass)
    {
        return TileEntityRenderRegistry.unregister(tileEntityClass);
    }

    /**
     * Registers a layer that draws this item, through the portable render API, while it is worn in an armor slot.
     *
     * <p>In a known world view the layer can draw the slot, hide it or pass to the legacy armor piece, for any
     * living wearer. Registering while no API is installed is refused by name rather than accepted and quietly ignored.</p>
     *
     * @param item  the item whose legacy armor model and texture this layer replaces
     * @param layer the layer to call
     * @throws net.minecraftforge.client.render.api.UnsupportedCapability if no render API is installed
     * @throws IllegalArgumentException if the item already has an armor layer
     */
    public static void bindArmorLayer(Item item, ApiEntityLayer layer)
    {
        EntityLayerRegistry.registerArmor(item, layer);
    }

    /**
     * Removes the API armor layer registered for this item.
     *
     * @return whether there was one
     */
    public static boolean unbindArmorLayer(Item item)
    {
        return EntityLayerRegistry.unregisterArmor(item);
    }

    /**
     * Registers a layer drawn through the portable render API after every layer the renderer has, on entities of
     * this class and its subclasses. In a known world view each appended layer selects independently; skipping a
     * layer does not suppress the body or any other layer.
     *
     * @param entityClass the entity class to register for
     * @param layer       the layer to call
     * @throws net.minecraftforge.client.render.api.UnsupportedCapability if no render API is installed
     * @throws IllegalArgumentException if this layer is already registered for the class
     */
    public static void bindEntityLayer(Class<? extends EntityLivingBase> entityClass, ApiEntityLayer layer)
    {
        EntityLayerRegistry.registerAppended(entityClass, layer);
    }

    /**
     * Removes one API layer appended to exactly this class.
     *
     * @return whether there was one
     */
    public static boolean unbindEntityLayer(Class<? extends EntityLivingBase> entityClass, ApiEntityLayer layer)
    {
        return EntityLayerRegistry.unregisterAppended(entityClass, layer);
    }

    public static void registerKeyBinding(KeyBinding key)
    {
        Minecraft.getMinecraft().gameSettings.keyBindings = ArrayUtils.add(Minecraft.getMinecraft().gameSettings.keyBindings, key);
    }

    /**
     * Register a shader for an entity. This shader gets activated when a spectator begins spectating an entity.
     * Vanilla examples of this are the green effect for creepers and the invert effect for endermen.
     *
     * @param entityClass
     * @param shader
     */
    public static void registerEntityShader(Class<? extends Entity> entityClass, ResourceLocation shader)
    {
        entityShaderMap.put(entityClass, shader);
    }

    public static ResourceLocation getEntityShader(Class<? extends Entity> entityClass)
    {
        return entityShaderMap.get(entityClass);
    }
}
