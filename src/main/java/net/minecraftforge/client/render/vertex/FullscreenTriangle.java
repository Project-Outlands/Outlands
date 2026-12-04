package net.minecraftforge.client.render.vertex;

import net.minecraft.client.renderer.vertex.VertexFormatElement;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The three vertices that cover a pass's whole target.
 *
 * <p><b>Why the backend owns them.</b> Every full-screen effect needs the same triangle, and a mod that had to
 * upload it would be uploading the same three vertices once per effect - which is exactly the repetition this
 * entry point exists to remove. So the geometry is the backend's and the mod supplies only the program.</p>
 *
 * <p><b>A triangle, not a quad.</b> Three vertices cover the whole target with one primitive: the third corner
 * lies outside the clip rectangle and is clipped away. A quad would be two triangles and a seam down the diagonal,
 * where the two halves do not quite agree.</p>
 *
 * <p><b>The texture coordinates follow the clip position.</b> u = (x + 1) / 2 and v = (y + 1) / 2, so the corner at
 * clip (-1, -1) is (0, 0). That is the rule the API's targets already state - a target sampled as a texture has
 * v = 0 at its bottom edge - and a full-screen pass that sampled its own target with any other rule would put the
 * image the wrong way up.</p>
 */
public final class FullscreenTriangle {

    /** How many vertices the triangle has. */
    public static final int VERTICES = 3;

    /** The three corners in clip space: bottom-left, bottom-right past the edge, top-left past the edge. */
    private static final float[][] CLIP = {{-1.0F, -1.0F}, {3.0F, -1.0F}, {-1.0F, 3.0F}};

    /**
     * The clip z of all three: the near plane, in GL's convention, which is the one an API program writes.
     *
     * <p>It used to be 0, which is the near plane in Vulkan's - and a full-screen pass at the nearest depth is what
     * an effect expects, so it stays there now that the loader converts the shader's clip depth.</p>
     */
    private static final float NEAR = -1.0F;

    private FullscreenTriangle() {
    }

    /**
     * The vertices, in the layout the pipeline reads.
     *
     * <p>Written through the layout's own attribute table rather than at fixed offsets, so a layout that gains an
     * attribute or moves one does not silently produce a triangle whose colour sits in its position.</p>
     */
    public static byte[] vertices(VertexLayout layout) {
        ByteBuffer buffer = ByteBuffer.allocate(layout.stride() * VERTICES).order(ByteOrder.nativeOrder());
        for (int vertex = 0; vertex < VERTICES; vertex++) {
            float x = CLIP[vertex][0];
            float y = CLIP[vertex][1];
            int base = vertex * layout.stride();
            for (VertexLayout.Attribute attribute : layout.attributes()) {
                if (!attribute.isAttribute()) {
                    // A padding element occupies its byte in the stride and is never fed to the shader. The buffer
                    // was allocated zeroed, so it stays zero.
                    continue;
                }
                int offset = base + attribute.offset();
                switch (attribute.usage()) {
                    case POSITION -> floats(buffer, offset, attribute, x, y, NEAR);
                    // White, so a vertex colour multiplies to the colour the shader meant rather than to black.
                    case COLOR -> bytes(buffer, offset, attribute, 255, 255, 255, 255);
                    case UV -> floats(buffer, offset, attribute, (x + 1.0F) / 2.0F, (y + 1.0F) / 2.0F);
                    case NORMAL -> bytes(buffer, offset, attribute, 0, 0, 0);
                    default -> {
                        // An attribute this triangle does not fill keeps the zero the buffer was allocated with: a
                        // shader that reads one gets zero rather than the neighbouring attribute's bytes.
                    }
                }
            }
        }
        return buffer.array();
    }

    private static void floats(ByteBuffer buffer, int offset, VertexLayout.Attribute attribute, float... values) {
        if (attribute.type() != VertexFormatElement.EnumType.FLOAT) {
            throw new IllegalArgumentException("a float attribute is " + attribute.usage() + ", and this one is "
                    + attribute.type() + ": the triangle cannot be written into this layout");
        }
        if (attribute.count() != values.length) {
            throw new IllegalArgumentException("a " + attribute.usage() + " attribute has " + attribute.count()
                    + " components, and the triangle writes " + values.length);
        }
        for (int i = 0; i < values.length; i++) {
            buffer.putFloat(offset + i * Float.BYTES, values[i]);
        }
    }

    private static void bytes(ByteBuffer buffer, int offset, VertexLayout.Attribute attribute, int... values) {
        if (attribute.type() != VertexFormatElement.EnumType.UBYTE
                && attribute.type() != VertexFormatElement.EnumType.BYTE) {
            throw new IllegalArgumentException("a byte attribute is " + attribute.usage() + ", and this one is "
                    + attribute.type() + ": the triangle cannot be written into this layout");
        }
        if (attribute.count() != values.length) {
            throw new IllegalArgumentException("a " + attribute.usage() + " attribute has " + attribute.count()
                    + " components, and the triangle writes " + values.length);
        }
        for (int i = 0; i < values.length; i++) {
            buffer.put(offset + i, (byte) values[i]);
        }
    }
}
