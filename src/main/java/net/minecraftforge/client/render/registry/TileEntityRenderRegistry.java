package net.minecraftforge.client.render.registry;

import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Registry for tile entity renderers that use the portable render API.
 *
 * <p>The registry is independent of the selected backend. Registration normally happens during client setup; lookup
 * may then happen on the render thread or on chunk-build workers, so entries are held in a concurrent map.</p>
 *
 * <p><b>Precedence and fallback.</b> While a {@link RenderApi} is installed, a registered API renderer handles the tile
 * entity and the legacy {@code TileEntitySpecialRenderer} is not called. With no API installed, this registry is
 * invisible and the dispatcher falls back to the legacy renderer. This lets one mod keep both paths during a
 * migration without branching at every call site.</p>
 *
 * <p>Lookup follows superclasses, matching the vanilla dispatcher: a renderer registered for a base tile entity class
 * handles its subclasses unless a subclass registers a more specific renderer.</p>
 */
public final class TileEntityRenderRegistry {

    private record Registration(boolean global, ApiTileEntityRenderer<? extends TileEntity> renderer) {}

    private static final ConcurrentMap<Class<? extends TileEntity>, Registration> REGISTRATIONS = new ConcurrentHashMap<>();

    private TileEntityRenderRegistry() {}

    /** Registers a per-chunk API renderer. */
    public static <T extends TileEntity> void register(Class<T> tileEntityClass,
                                                       ApiTileEntityRenderer<? super T> renderer) {
        register(tileEntityClass, false, renderer);
    }

    /**
     * Registers an API renderer.
     *
     * @param tileEntityClass the exact tile entity class to register
     * @param global          whether the renderer uses the global tile entity list instead of the compiled chunk list
     * @param renderer        the renderer to call
     * @throws IllegalArgumentException if the class already has a registration
     */
    public static <T extends TileEntity> void register(Class<T> tileEntityClass, boolean global,
                                                       ApiTileEntityRenderer<? super T> renderer) {
        Objects.requireNonNull(tileEntityClass, "tileEntityClass");
        Objects.requireNonNull(renderer, "renderer");
        if (!TileEntity.class.isAssignableFrom(tileEntityClass)) {
            throw new IllegalArgumentException(tileEntityClass.getName() + " is not a TileEntity class");
        }
        Registration registration = new Registration(global, renderer);
        Registration previous = REGISTRATIONS.putIfAbsent(tileEntityClass, registration);
        if (previous != null) {
            throw new IllegalArgumentException("an API tile entity renderer is already registered for "
                    + tileEntityClass.getName());
        }
    }

    /** Whether an installed API currently handles this class or one of its superclasses. */
    public static boolean hasRenderer(Class<? extends TileEntity> tileEntityClass) {
        return activeRegistration(tileEntityClass) != null;
    }

    /**
     * Whether the active API renderer uses the global tile entity list.
     *
     * <p>Returns false when no API renderer is active; callers should use {@link #hasRenderer(Class)} first.</p>
     */
    public static boolean isGlobalRenderer(Class<? extends TileEntity> tileEntityClass) {
        Registration registration = activeRegistration(tileEntityClass);
        return registration != null && registration.global();
    }

    /**
     * Dispatches one tile entity to its active API renderer.
     *
     * @return true when an API renderer handled the call; false when the caller should use its legacy path
     */
    public static <T extends TileEntity> boolean render(T tileEntity, double x, double y, double z,
                                                        float partialTicks, int destroyStage, float alpha,
                                                        int renderPass) {
        if (tileEntity == null) {
            return false;
        }
        Registration registration = activeRegistration(tileEntity.getClass());
        if (registration == null) {
            return false;
        }
        RenderApi api = RenderApi.get();
        FrameView frame = api.frameView();
        TileEntityRenderContext context = new TileEntityRenderContext(api, frame, tileEntity.getPos(), x, y, z,
                partialTicks, destroyStage, alpha, renderPass);
        render(registration, context, tileEntity);
        return true;
    }

    @SuppressWarnings("unchecked")
    private static <T extends TileEntity> void render(Registration registration, TileEntityRenderContext context,
                                                       T tileEntity) {
        ((ApiTileEntityRenderer<T>) registration.renderer()).render(context, tileEntity);
    }

    @Nullable
    private static Registration activeRegistration(Class<? extends TileEntity> tileEntityClass) {
        return RenderApis.isInstalled() ? findRegistration(tileEntityClass) : null;
    }

    @Nullable
    private static Registration findRegistration(Class<? extends TileEntity> tileEntityClass) {
        Class<?> current = tileEntityClass;
        while (current != null && TileEntity.class.isAssignableFrom(current)) {
            Registration registration = REGISTRATIONS.get(current);
            if (registration != null) {
                return registration;
            }
            current = current.getSuperclass();
        }
        return null;
    }

    /** Clears registrations between tests. */
    static void clearForTests() {
        REGISTRATIONS.clear();
    }
}
