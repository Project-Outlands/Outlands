package net.minecraftforge.client.render.registry;

/** The choice a renderer makes before submitting any draw commands. */
public enum RenderDecision {
    /** Invoke the API draw instead of the legacy draw. */
    DRAW,
    /** Skip both API and legacy draws for the selected body or slot. */
    HIDE,
    /** Leave the draw to the legacy renderer, if any. */
    PASS
}
