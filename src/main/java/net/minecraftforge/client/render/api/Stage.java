package net.minecraftforge.client.render.api;

/**
 * A shader stage a program may supply.
 *
 * <p>v1 is {@link #VERTEX} and {@link #FRAGMENT} only: those are the two stages every backend in the matrix has, and
 * {@link CapabilityGroup#GEOMETRY_SHADERS} exists so that a mod needing the third can find out it cannot have it.</p>
 */
public enum Stage {
    VERTEX,
    FRAGMENT
}
