package net.minecraftforge.client.resource;

import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.client.resources.IReloadableResourceManager;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Client resource reloads observed by the renderer. Vanilla keeps listeners for the manager's entire life;
 * register one clock, not a permanent listener for each short-lived GUI layer. The clock owns no GPU objects.
 * Registration, callbacks and version checks take place on the render thread.
 */
public final class ResourceReloadVersion implements IResourceManagerReloadListener {
    private static final Map<IReloadableResourceManager, ResourceReloadVersion> CLOCKS = new WeakHashMap<>();
    private static final ResourceReloadVersion FIXED = new ResourceReloadVersion();

    private final Set<IResourceManagerReloadListener> listeners = Collections.newSetFromMap(new WeakHashMap<>());
    private long version;
    private boolean installed;

    private ResourceReloadVersion() {}

    /** Called at startup directly after registering TextureManager, so later reload callbacks see its new images. */
    public static void install(IReloadableResourceManager manager) {
        ResourceReloadVersion clock = track(manager);
        if (!clock.installed) {
            clock.installed = true;
            manager.registerReloadListener(clock);
        }
    }

    /** Safe even inside a reload callback: never modifies vanilla's listener list. */
    public static ResourceReloadVersion track(@Nullable IResourceManager resources) {
        return resources instanceof IReloadableResourceManager manager
                ? CLOCKS.computeIfAbsent(manager, ignored -> new ResourceReloadVersion()) : FIXED;
    }

    public long version() {
        return version;
    }

    /** Weak subscription for a cache that needs eager invalidation; does not signal an initial reload. */
    public void addListener(IResourceManagerReloadListener listener) {
        if (this != FIXED) listeners.add(listener);
    }

    public void removeListener(IResourceManagerReloadListener listener) {
        listeners.remove(listener);
    }

    @Override
    public void onResourceManagerReload(IResourceManager manager) {
        version++;
        // A listener can close a layer while handling a reload.
        for (IResourceManagerReloadListener listener : List.copyOf(listeners)) listener.onResourceManagerReload(manager);
    }
}
