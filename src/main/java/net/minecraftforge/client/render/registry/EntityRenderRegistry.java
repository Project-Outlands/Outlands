package net.minecraftforge.client.render.registry;

import net.minecraft.entity.Entity;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Registry for entity renderers that use the portable render API.
 *
 * <p>The registry is independent of the selected backend. Registration normally happens during client setup; lookup
 * may then happen on the render thread, so entries are held in a concurrent map.</p>
 *
 * <p><b>Precedence and fallback.</b> While a {@link RenderApi} is installed, a registered API renderer handles the
 * entity's main draw and the legacy {@code Render#doRender} call is skipped. The dispatcher still performs the
 * legacy shadow, fire and debug passes. With no API installed, this registry is invisible and the legacy renderer
 * runs unchanged.</p>
 *
 * <p>Lookup follows superclasses, matching the vanilla dispatcher: a renderer registered for a base entity class
 * handles its subclasses unless a subclass registers a more specific renderer.</p>
 */
public final class EntityRenderRegistry {

    private record Registration(ApiEntityRenderer<? extends Entity> renderer) {}

    private static final ConcurrentMap<Class<? extends Entity>, Registration> REGISTRATIONS = new ConcurrentHashMap<>();

    private EntityRenderRegistry() {}

    /** Registers an API entity renderer. */
    public static <T extends Entity> void register(Class<T> entityClass, ApiEntityRenderer<? super T> renderer) {
        Objects.requireNonNull(entityClass, "entityClass");
        Objects.requireNonNull(renderer, "renderer");
        if (!Entity.class.isAssignableFrom(entityClass)) {
            throw new IllegalArgumentException(entityClass.getName() + " is not an Entity class");
        }
        Registration registration = new Registration(renderer);
        Registration previous = REGISTRATIONS.putIfAbsent(entityClass, registration);
        if (previous != null) {
            throw new IllegalArgumentException("an API entity renderer is already registered for "
                    + entityClass.getName());
        }
    }

    /** Whether an installed API currently handles this class or one of its superclasses. */
    public static boolean hasRenderer(Class<? extends Entity> entityClass) {
        return activeRegistration(entityClass) != null;
    }

    /**
     * Dispatches one world entity to its active API renderer.
     *
     * <p>Temporary entities used for GUI previews, icons or particles are deliberately left to the legacy
     * renderer. Those callers reuse {@code RenderManager} with local coordinates and are not world renders.</p>
     *
     * @return true when an API renderer handled the call; false when the caller should use its legacy path
     */
    public static <T extends Entity> boolean render(T entity, double x, double y, double z, float yaw,
                                                    float partialTicks) {
        if (entity == null || !entity.isAddedToWorld()) {
            return false;
        }
        Registration registration = activeRegistration(entity.getClass());
        if (registration == null) {
            return false;
        }
        RenderApi api = RenderApi.get();
        FrameView frame = api.frameView();
        EntityRenderContext context = new EntityRenderContext(api, frame, entity, x, y, z, yaw, partialTicks);
        render(registration, context, entity);
        return true;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Entity> void render(Registration registration, EntityRenderContext context, T entity) {
        ((ApiEntityRenderer<T>) registration.renderer()).render(context, entity);
    }

    @Nullable
    private static Registration activeRegistration(Class<? extends Entity> entityClass) {
        return RenderApis.isInstalled() ? findRegistration(entityClass) : null;
    }

    @Nullable
    private static Registration findRegistration(Class<? extends Entity> entityClass) {
        Class<?> current = entityClass;
        while (current != null && Entity.class.isAssignableFrom(current)) {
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
