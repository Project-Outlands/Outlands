package net.minecraftforge.client.render.api;

/**
 * How a run of vertices becomes primitives.
 *
 * <p><b>No fans, no quads, no polygons.</b> GL has all three; Vulkan has none of them, and a backend that had to split
 * a fan into triangles would be inventing indices the mod did not write - a silent repair of something the mod can say
 * correctly the first time. The five below are the ones that map to both backends without translation, and the two
 * that are missing are one index list away from being expressible.</p>
 */
public enum Topology {
    TRIANGLES,
    TRIANGLE_STRIP,
    LINES,
    LINE_STRIP,
    POINTS
}
