package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Depth;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * World-space drawing with the same canvas: the caller's MVP instead of the GUI projection, a depth mode, and the
 * stage its pass is anchored at.
 *
 * <p>It is not a new model. The canvas still works in logical pixels with y growing downwards, so a caller whose
 * model space is y-up flips it in the MVP it passes. A world canvas has no clip stack and no item icons - both need
 * a GUI projection - and both are refused by name.</p>
 */
public final class GuiSpatial {
    private final GuiLayer layer;

    GuiSpatial(GuiLayer layer) {
        this.layer = layer;
    }

    /**
     * One world-space draw scope.
     *
     * @param viewProjection the MVP the canvas draws with
     * @param depth          the depth mode the canvas starts with; {@link Depth#READ} is the usual choice
     * @param anchor         the stage the pass is anchored at, or {@code null} to draw where the call happens
     */
    public GuiFrame begin(Matrix4fc viewProjection, Depth depth, @Nullable String anchor) {
        if (viewProjection == null) throw new NullPointerException("viewProjection");
        if (depth == null) throw new NullPointerException("depth");
        return new GuiFrame(layer, viewProjection, depth, anchor);
    }
}
