package net.minecraftforge.client.render.registry;

import net.minecraft.entity.Entity;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Registry for entity renderers that use the portable render API.
 *
 * <p>The registry is independent of the selected backend. Registration happens during client setup and
 * <b>requires an installed API</b>: registering while no backend offers one is refused by name, rather than accepted
 * and then quietly ignored, because an entity that never appears is a bug report and not a fallback. A mod that wants
 * its legacy renderer to keep running where there is no API asks {@code RenderApi.get().caps()} first, which is what
 * the capability model asks of it anyway. Lookup happens on the render thread, so entries are held in a concurrent
 * map.</p>
 *
 * <p><b>Precedence and fallback.</b> In a supported world view, the registered renderer selects whether to draw the
 * body, hide it, or pass it to the legacy renderer. The dispatcher still performs the legacy
 * shadow, fire and debug passes.</p>
 *
 * <p><b>Where the dispatcher reaches it.</b> The patched {@code RenderManager} consults this registry for every world
 * entity, including classes that have no legacy renderer at all - an API renderer is then the only renderer there is.
 * Outlines, previews and other views are left to the legacy path regardless of world membership.</p>
 *
 * <p>Lookup follows superclasses, matching the vanilla dispatcher: a renderer registered for a base entity class
 * handles its subclasses unless a subclass registers a more specific renderer.</p>
 */
public final class EntityRenderRegistry {

    private record Registration(ApiEntityRenderer<? extends Entity> renderer) {}

    private static final ConcurrentMap<Class<? extends Entity>, Registration> REGISTRATIONS = new ConcurrentHashMap<>();

    private EntityRenderRegistry() {}

    /**
     * Registers an API entity renderer.
     *
     * @throws UnsupportedCapability if no render API is installed, or the installed one does not implement
     *                               {@link CapabilityGroup#CORE}
     * @throws IllegalArgumentException if the class is not an entity class or already has a registration
     */
    public static <T extends Entity> void register(Class<T> entityClass, ApiEntityRenderer<? super T> renderer) {
        Objects.requireNonNull(entityClass, "entityClass");
        Objects.requireNonNull(renderer, "renderer");
        if (!Entity.class.isAssignableFrom(entityClass)) {
            throw new IllegalArgumentException(entityClass.getName() + " is not an Entity class");
        }
        requireApi("an API entity renderer");
        Registration registration = new Registration(renderer);
        Registration previous = REGISTRATIONS.putIfAbsent(entityClass, registration);
        if (previous != null) {
            throw new IllegalArgumentException("an API entity renderer is already registered for "
                    + entityClass.getName());
        }
    }

    /**
     * Removes the API renderer registered for exactly this class.
     *
     * @return whether there was one; a subclass renderer, or a renderer registered for a superclass, is untouched
     */
    public static boolean unregister(Class<? extends Entity> entityClass) {
        Objects.requireNonNull(entityClass, "entityClass");
        return REGISTRATIONS.remove(entityClass) != null;
    }

    /** Whether there are any registrations, independent of the installed backend. */
    public static boolean anyRegistered() {
        return !REGISTRATIONS.isEmpty();
    }

    /** Whether there is an active candidate for this class or a superclass; selection happens per invocation. */
    public static boolean hasRenderer(Class<? extends Entity> entityClass) {
        return activeRegistration(entityClass) != null;
    }

    /**
     * Dispatches one world entity to its active API renderer.
     *
     * <p><b>Render thread only.</b> The context reads the frame, and a backend's record calls are render-thread only;
     * a caller on a worker gets whatever the backend's own guard says rather than a half-updated frame.</p>
     *
     * @return true when an API renderer handled the call; false when the caller should use its legacy path
     */
    public static <T extends Entity> boolean render(RenderView view, T entity, double x, double y, double z, float yaw,
                                                    float partialTicks) {
        if (view.purpose() != RenderView.Purpose.WORLD || view.camera() == null || entity == null) {
            return false;
        }
        Registration registration = activeRegistration(entity.getClass());
        if (registration == null) {
            return false;
        }
        RenderApi api = RenderApi.get();
        FrameView frame = api.frameView();
        EntityRenderContext context = new EntityRenderContext(api, frame, view, entity, x, y, z, yaw, partialTicks);
        return render(registration, context, entity);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Entity> boolean render(Registration registration, EntityRenderContext context, T entity) {
        ApiEntityRenderer<T> renderer = (ApiEntityRenderer<T>) registration.renderer();
        return switch (renderer.select(context, entity)) {
            case DRAW -> {
                renderer.render(context, entity);
                yield true;
            }
            case HIDE -> true;
            case PASS -> false;
        };
    }

    private static void requireApi(String what) {
        if (!RenderApis.isInstalled()) {
            throw UnsupportedCapability.noBackend(what);
        }
        RenderApi.get().caps().require(CapabilityGroup.CORE, what);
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
