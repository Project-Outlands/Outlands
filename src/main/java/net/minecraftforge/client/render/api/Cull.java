package net.minecraftforge.client.render.api;

/**
 * Which faces are dropped.
 *
 * <p>The winding that decides "front" is fixed by the contract - counter-clockwise - so this enum says nothing about
 * it. A backend that draws into a flipped viewport (the game's targets are bottom-up, Vulkan's images are not) has to
 * invert the winding itself; a mod that had to know would be a mod that breaks on the other backend.</p>
 */
public enum Cull {
    NONE,
    FRONT,
    BACK
}
