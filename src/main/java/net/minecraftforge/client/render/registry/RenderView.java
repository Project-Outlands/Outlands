package net.minecraftforge.client.render.registry;

import net.minecraft.entity.Entity;
import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.vertex.FrameViews;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * What the engine is drawing on <em>this invocation</em>. This is not a frame clock, an entity property,
 * or a request to render a world. The first implementation only replaces geometry in a known ordinary
 * world view. Outlines need their own material, previews their own camera; neither inherits the main view.
 */
public final class RenderView {
    public enum Purpose { WORLD, OUTLINE, PREVIEW, OTHER }

    public static final RenderView OUTLINE = new RenderView(Purpose.OUTLINE, null);
    public static final RenderView PREVIEW = new RenderView(Purpose.PREVIEW, null);
    public static final RenderView OTHER = new RenderView(Purpose.OTHER, null);

    private final Purpose purpose;
    private final @Nullable Camera camera;

    private RenderView(Purpose purpose, @Nullable Camera camera) {
        this.purpose = purpose;
        this.camera = camera;
    }

    public Purpose purpose() { return purpose; }

    /** The camera supplied by this world invocation, never a guess from the frame's first terrain layer. */
    public @Nullable Camera camera() { return camera; }

    /** A world view for a caller that knows the active camera and its camera-relative origin. */
    public static RenderView world(Camera camera) {
        return new RenderView(Purpose.WORLD, Objects.requireNonNull(camera, "camera"));
    }

    static boolean hasConsumers() {
        return RenderApis.isInstalled() && (EntityRenderRegistry.anyRegistered() || TileEntityRenderRegistry.anyRegistered()
                || EntityLayerRegistry.anyRegistered());
    }

    /** Engine hook at the ordinary world batch. No registration, no matrix read. Capture once for the
     * batch, not per object: a second eye or world draw can have a different camera in the same frame. */
    public static RenderView captureWorld(double originX, double originY, double originZ) {
        if (!hasConsumers()) return OTHER;
        Camera camera = FrameViews.captureWorldCamera(originX, originY, originZ);
        return camera == null ? OTHER : world(camera);
    }

    // Vanilla's layer callback has no view argument. Bind the specific legacy body, not the whole entities
    // stage. In particular a nested preview of the SAME entity must not inherit its outer body's view.
    private static final ThreadLocal<LayerScope> BODY = new ThreadLocal<>();

    /** Engine hook around the legacy body that owns armor/appended-layer callbacks. */
    public static LayerScope layers(Entity entity, RenderView view) {
        if (!EntityLayerRegistry.anyRegistered()) return suspendLayers();
        LayerScope scope = new LayerScope(BODY.get(), Objects.requireNonNull(entity), Objects.requireNonNull(view));
        BODY.set(scope);
        return scope;
    }

    /** Engine hook shielding nested dispatch and auxiliary callbacks from an enclosing body's layer view. */
    public static LayerScope suspendLayers() {
        LayerScope outer = BODY.get();
        if (outer == null || outer.entity == null) return LayerScope.EMPTY;
        LayerScope scope = new LayerScope(outer, null, OTHER);
        BODY.set(scope);
        return scope;
    }

    /** Only the legacy renderer of this exact entity can supply its layer context. */
    static RenderView forLayer(Entity entity) {
        LayerScope current = BODY.get();
        return current != null && current.entity == entity ? current.view : OTHER;
    }

    /** Render-thread, LIFO scope for a legacy renderer call; use try-with-resources. */
    public static final class LayerScope implements AutoCloseable {
        private static final LayerScope EMPTY = new LayerScope(null, null, OTHER);
        private final @Nullable LayerScope outer;
        private final @Nullable Entity entity;
        private final RenderView view;

        private LayerScope(@Nullable LayerScope outer, @Nullable Entity entity, RenderView view) {
            this.outer = outer;
            this.entity = entity;
            this.view = view;
        }

        @Override public void close() {
            if (this == EMPTY) return;
            if (BODY.get() != this) throw new IllegalStateException("layer scopes must close in reverse opening order");
            if (outer == null) BODY.remove(); else BODY.set(outer);
        }
    }
}
