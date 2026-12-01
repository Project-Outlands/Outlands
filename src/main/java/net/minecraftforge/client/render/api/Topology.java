package net.minecraftforge.client.render.api;

/**
 * How a run of vertices becomes primitives.
 *
 * <p>No quads: GL has them and Vulkan does not, and a topology the shim would have to split is a topology a mod
 * cannot reason about. Everything here maps to both backends without translation.</p>
 */
public enum Topology {
    TRIANGLES,
    TRIANGLE_STRIP,
    TRIANGLE_FAN,
    LINES,
    LINE_STRIP,
    POINTS
}
