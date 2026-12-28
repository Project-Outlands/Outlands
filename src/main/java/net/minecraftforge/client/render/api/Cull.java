package net.minecraftforge.client.render.api;

/**
 * Which faces are dropped.
 *
 * <p>The winding that decides "front" is fixed by the contract - counter-clockwise in framebuffer coordinates -
 * so this enum says nothing about it. A backend whose native viewport or image orientation differs converts
 * internally; a mod that had to know would be a mod that breaks on the other backend.</p>
 */
public enum Cull {
    NONE,
    FRONT,
    BACK
}
