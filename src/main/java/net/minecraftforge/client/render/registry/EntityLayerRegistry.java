package net.minecraftforge.client.render.registry;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.state.LegacyTransformView;
import net.minecraftforge.client.render.state.RenderState;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry for layers drawn on living entities through the portable render API.
 *
 * <p>The registry is independent of the selected backend. Registration happens during client setup and
 * <b>requires an installed API</b>: registering while no backend offers one is refused by name, rather than accepted
 * and then quietly ignored. Lookup happens on the render thread, so entries are held in concurrent collections.</p>
 *
 * <p><b>Precedence and fallback.</b> In a supported world view, an armor layer selects whether to draw the item's
 * slot, hide it, or leave it to the legacy armor piece. Appended layers run after every layer the renderer
 * has, most specific class first. A layer needs the transform the legacy renderer is in: where the backend cannot
 * report one, nothing is dispatched and the legacy layer keeps drawing.</p>
 *
 * <p><b>Where the dispatcher reaches it.</b> The patched {@code LayerArmorBase} asks for each armor slot, and the
 * patched {@code RenderLivingBase} asks once after its own layers.</p>
 */
public final class EntityLayerRegistry {

    private static final ConcurrentMap<Item, ApiEntityLayer> ARMOR = new ConcurrentHashMap<>();
    private static final ConcurrentMap<Class<? extends EntityLivingBase>, List<ApiEntityLayer>> APPENDED =
            new ConcurrentHashMap<>();

    private EntityLayerRegistry() {}

    /** Whether there are any registrations, independent of the installed backend. */
    public static boolean anyRegistered() {
        return !ARMOR.isEmpty() || !APPENDED.isEmpty();
    }

    /**
     * Registers the layer that draws this item while it is worn in an armor slot.
     *
     * @param item  the item whose legacy armor model and texture this layer replaces
     * @param layer the layer to call
     * @throws UnsupportedCapability if no render API is installed, or the installed one does not implement
     *                               {@link CapabilityGroup#CORE}
     * @throws IllegalArgumentException if the item already has an armor layer
     */
    public static void registerArmor(Item item, ApiEntityLayer layer) {
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(layer, "layer");
        requireApi("an API armor layer");
        if (ARMOR.putIfAbsent(item, layer) != null) {
            throw new IllegalArgumentException("an API armor layer is already registered for " + item.getRegistryName());
        }
    }

    /**
     * Removes the armor layer registered for this item.
     *
     * @return whether there was one
     */
    public static boolean unregisterArmor(Item item) {
        Objects.requireNonNull(item, "item");
        return ARMOR.remove(item) != null;
    }

    /** Whether there is an armor candidate for this item with the current API; selection happens per slot. */
    public static boolean hasArmor(Item item) {
        return item != null && RenderApis.isInstalled() && ARMOR.containsKey(item);
    }

    /**
     * Registers a layer drawn after every layer the renderer has, on entities of this class and its subclasses.
     *
     * @param entityClass the entity class to register for
     * @param layer       the layer to call
     * @throws UnsupportedCapability if no render API is installed, or the installed one does not implement
     *                               {@link CapabilityGroup#CORE}
     * @throws IllegalArgumentException if the class is not a living entity class, or this layer is already
     *                                  registered for it
     */
    public static synchronized void registerAppended(Class<? extends EntityLivingBase> entityClass, ApiEntityLayer layer) {
        Objects.requireNonNull(entityClass, "entityClass");
        Objects.requireNonNull(layer, "layer");
        if (!EntityLivingBase.class.isAssignableFrom(entityClass)) {
            throw new IllegalArgumentException(entityClass.getName() + " is not an EntityLivingBase class");
        }
        requireApi("an API entity layer");
        List<ApiEntityLayer> layers = APPENDED.computeIfAbsent(entityClass, key -> new CopyOnWriteArrayList<>());
        if (layers.contains(layer)) {
            throw new IllegalArgumentException("this API entity layer is already registered for "
                    + entityClass.getName());
        }
        layers.add(layer);
    }

    /**
     * Removes one appended layer from exactly this class; layers registered for its superclasses are untouched.
     *
     * @return whether there was one
     */
    public static synchronized boolean unregisterAppended(Class<? extends EntityLivingBase> entityClass, ApiEntityLayer layer) {
        Objects.requireNonNull(entityClass, "entityClass");
        Objects.requireNonNull(layer, "layer");
        List<ApiEntityLayer> layers = APPENDED.get(entityClass);
        if (layers == null || !layers.remove(layer)) {
            return false;
        }
        if (layers.isEmpty()) {
            APPENDED.remove(entityClass);
        }
        return true;
    }

    /** Whether an installed API currently has appended layers for this class or one of its superclasses. */
    public static boolean hasAppended(Class<? extends EntityLivingBase> entityClass) {
        return entityClass != null && RenderApis.isInstalled() && !activeAppended(entityClass).isEmpty();
    }

    /**
     * Dispatches one armor slot to the layer registered for the item in it.
     *
     * <p><b>Render thread only.</b> The context reads the frame and the backend's transform.</p>
     *
     * @return true when an API layer handled the slot; false when the caller should draw its legacy armor piece
     */
    public static boolean renderArmor(EntityLivingBase entity, ItemStack stack, EntityEquipmentSlot slot,
                                      float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks,
                                      float netHeadYaw, float headPitch, float scale) {
        if (entity == null || ARMOR.isEmpty() || stack == null) {
            return false;
        }
        RenderView view = RenderView.forLayer(entity);
        if (view.purpose() != RenderView.Purpose.WORLD || view.camera() == null || stack.isEmpty() || !RenderApis.isInstalled()) {
            return false;
        }
        ApiEntityLayer layer = ARMOR.get(stack.getItem());
        if (layer == null) {
            return false;
        }
        EntityLayerContext context = context(view, entity, slot, limbSwing, limbSwingAmount, partialTicks, ageInTicks,
                netHeadYaw, headPitch, scale);
        if (context == null) {
            return false;
        }
        return switch (layer.select(context, entity, stack)) {
            case DRAW -> {
                layer.render(context, entity, stack);
                yield true;
            }
            case HIDE -> true;
            case PASS -> false;
        };
    }

    /**
     * Dispatches the layers appended to this entity's class, most specific class first.
     *
     * <p><b>Render thread only.</b> The context reads the frame and the backend's transform.</p>
     *
     * @return whether at least one appended layer drew; this never decides ownership of the body
     */
    public static boolean renderAppended(EntityLivingBase entity, float limbSwing, float limbSwingAmount,
                                         float partialTicks, float ageInTicks, float netHeadYaw, float headPitch,
                                         float scale) {
        if (entity == null || APPENDED.isEmpty()) {
            return false;
        }
        RenderView view = RenderView.forLayer(entity);
        if (view.purpose() != RenderView.Purpose.WORLD || view.camera() == null || !RenderApis.isInstalled()) {
            return false;
        }
        List<ApiEntityLayer> layers = activeAppended(entity.getClass());
        if (layers.isEmpty()) {
            return false;
        }
        EntityLayerContext context = context(view, entity, null, limbSwing, limbSwingAmount, partialTicks, ageInTicks,
                netHeadYaw, headPitch, scale);
        if (context == null) {
            return false;
        }
        boolean drew = false;
        for (ApiEntityLayer layer : layers) {
            switch (layer.select(context, entity, ItemStack.EMPTY)) {
                case DRAW -> {
                    layer.render(context, entity, ItemStack.EMPTY);
                    drew = true;
                }
                case HIDE, PASS -> { /* Skip only this layer. */ }
            }
        }
        return drew;
    }

    /**
     * The context of one dispatch, or null when the backend cannot say what transform the legacy renderer is in.
     * A layer drawn without that transform would float at the origin, so the legacy layer keeps its slot instead.
     */
    @Nullable
    private static EntityLayerContext context(RenderView view, EntityLivingBase entity, @Nullable EntityEquipmentSlot slot,
                                              float limbSwing, float limbSwingAmount, float partialTicks,
                                              float ageInTicks, float netHeadYaw, float headPitch, float scale) {
        LegacyTransformView transform = RenderState.legacyTransform();
        if (!LegacyTransformView.isAvailable(transform)) {
            return null;
        }
        RenderApi api = RenderApi.get();
        FrameView frame = api.frameView();
        float[] relative = view.camera().relative(
                entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partialTicks,
                entity.lastTickPosY + (entity.posY - entity.lastTickPosY) * partialTicks,
                entity.lastTickPosZ + (entity.posZ - entity.lastTickPosZ) * partialTicks);
        return new EntityLayerContext(api, frame, view, entity, relative[0], relative[1], relative[2], partialTicks,
                limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch, scale, slot,
                transform.modelView(new Matrix4f()), transform.modelViewProjection(new Matrix4f()));
    }

    private static List<ApiEntityLayer> activeAppended(Class<?> entityClass) {
        List<ApiEntityLayer> active = null;
        for (Class<?> current = entityClass;
             current != null && EntityLivingBase.class.isAssignableFrom(current);
             current = current.getSuperclass()) {
            List<ApiEntityLayer> layers = APPENDED.get(current);
            if (layers != null && !layers.isEmpty()) {
                if (active == null) {
                    active = new ArrayList<>();
                }
                active.addAll(layers);
            }
        }
        return active == null ? List.of() : active;
    }

    private static void requireApi(String what) {
        if (!RenderApis.isInstalled()) {
            throw UnsupportedCapability.noBackend(what);
        }
        RenderApi.get().caps().require(CapabilityGroup.CORE, what);
    }

    /** Clears registrations between tests. */
    static void clearForTests() {
        ARMOR.clear();
        APPENDED.clear();
    }
}
