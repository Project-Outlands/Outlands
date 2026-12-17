package net.minecraftforge.client.render.api;

import net.minecraftforge.client.render.vertex.VertexLayout;

/**
 * What a mesh is: how its vertices are laid out, how its indices are stored, and what they form.
 *
 * <p>Topology and index type live here, not on the draw: a draw cannot disagree with the buffer it reads. The layout
 * has to equal the drawing program's, and that is checked rather than assumed - a mesh drawn with a program that
 * reads different strides is a picture that is wrong in a way that looks like a bug in the mod's data.</p>
 */
public record MeshDesc(VertexLayout layout, IndexType indices, Topology topology) {

    public MeshDesc {
        if (layout == null || indices == null || topology == null) {
            throw new IllegalArgumentException("a mesh needs a layout, an index type and a topology");
        }
    }

    /** The size of one index in bytes, or 0 when there are none. */
    public int indexSize() {
        return switch (indices) {
            case NONE -> 0;
            case U16 -> 2;
            case U32 -> 4;
        };
    }
}
