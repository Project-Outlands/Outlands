package net.minecraftforge.client.render.api;

/**
 * How a mesh's index buffer stores its indices.
 *
 * <p>On the mesh rather than on the draw call: a draw cannot disagree with the data it reads, and giving both a say
 * is how they come to disagree. {@link #NONE} means the mesh is drawn without indices, which the backend turns into
 * the non-indexed draw that reads the vertex buffer in order.</p>
 */
public enum IndexType {
    NONE,
    U16,
    U32
}
