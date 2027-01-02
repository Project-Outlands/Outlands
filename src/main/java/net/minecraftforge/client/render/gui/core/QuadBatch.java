package net.minecraftforge.client.render.gui.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * A growable CPU batch of textured colored quads.
 *
 * <p>The byte layout is the render API's {@code POSITION_TEX_COLOR}: 3 floats, 2 floats and 4 unsigned bytes, for a
 * 24-byte stride. Each quad emits six vertices in the order {@code TL, TR, BR, TL, BR, BL}.</p>
 */
public final class QuadBatch {
    public static final int STRIDE = 24;
    public static final int VERTICES_PER_QUAD = 6;
    public static final int BYTES_PER_QUAD = STRIDE * VERTICES_PER_QUAD;

    private byte[] vertices;
    private ByteBuffer buffer;
    private final float[] transformedPoints = new float[8];
    private float z;
    private int quadCount;

    public QuadBatch(int initialCapacityQuads) {
        if (initialCapacityQuads < 0) throw new IllegalArgumentException("initialCapacityQuads must be non-negative");
        int capacity = Math.max(1, initialCapacityQuads);
        vertices = new byte[capacity * BYTES_PER_QUAD];
        buffer = ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder());
    }

    public void addQuad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                        float u0, float v0, float u1, float v1, int color) {
        addQuad(x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1, color, color, color, color);
    }

    public void addQuad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                        float u0, float v0, float u1, float v1,
                        int color0, int color1, int color2, int color3) {
        requireFinite(x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1);
        ensureCapacity();
        int base = quadCount * VERTICES_PER_QUAD;
        writeVertex(base, x0, y0, u0, v0, color0);
        writeVertex(base + 1, x1, y1, u1, v0, color1);
        writeVertex(base + 2, x2, y2, u1, v1, color2);
        writeVertex(base + 3, x0, y0, u0, v0, color0);
        writeVertex(base + 4, x2, y2, u1, v1, color2);
        writeVertex(base + 5, x3, y3, u0, v1, color3);
        quadCount++;
    }

    public void addQuad(GuiTransform transform,
                        float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                        float u0, float v0, float u1, float v1, int color) {
        addQuad(transform, x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1, color, color, color, color);
    }

    public void addQuad(GuiTransform transform,
                        float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                        float u0, float v0, float u1, float v1,
                        int color0, int color1, int color2, int color3) {
        transform.transform(x0, y0, transformedPoints, 0);
        transform.transform(x1, y1, transformedPoints, 2);
        transform.transform(x2, y2, transformedPoints, 4);
        transform.transform(x3, y3, transformedPoints, 6);
        addQuad(transformedPoints[0], transformedPoints[1], transformedPoints[2], transformedPoints[3],
                transformedPoints[4], transformedPoints[5], transformedPoints[6], transformedPoints[7],
                u0, v0, u1, v1, color0, color1, color2, color3);
    }

    public void addRect(float x, float y, float width, float height, int color) {
        addRect(x, y, width, height, 0.0f, 0.0f, 1.0f, 1.0f, color);
    }

    public void addRect(float x, float y, float width, float height,
                        float u0, float v0, float u1, float v1, int color) {
        if (width < 0.0f || height < 0.0f) throw new IllegalArgumentException("Rectangle dimensions must be non-negative");
        addQuad(x, y, x + width, y, x + width, y + height, x, y + height, u0, v0, u1, v1, color);
    }

    public void addRect(GuiTransform transform, float x, float y, float width, float height, int color) {
        addRect(transform, x, y, width, height, 0.0f, 0.0f, 1.0f, 1.0f, color);
    }

    public void addRect(GuiTransform transform, float x, float y, float width, float height,
                        float u0, float v0, float u1, float v1, int color) {
        if (width < 0.0f || height < 0.0f) throw new IllegalArgumentException("Rectangle dimensions must be non-negative");
        addQuad(transform, x, y, x + width, y, x + width, y + height, x, y + height, u0, v0, u1, v1, color);
    }

    public void addGradientRect(float x, float y, float width, float height,
                                int colorTopLeft, int colorTopRight, int colorBottomRight, int colorBottomLeft) {
        if (width < 0.0f || height < 0.0f) throw new IllegalArgumentException("Rectangle dimensions must be non-negative");
        addQuad(x, y, x + width, y, x + width, y + height, x, y + height,
                0.0f, 0.0f, 1.0f, 1.0f, colorTopLeft, colorTopRight, colorBottomRight, colorBottomLeft);
    }

    public void clear() {
        quadCount = 0;
    }

    /** Depth written into subsequent vertices. GUI drawing normally leaves this at zero. */
    public void setZ(float z) {
        if (!Float.isFinite(z)) throw new IllegalArgumentException("z must be finite");
        this.z = z;
    }

    public float z() {
        return z;
    }

    public int quadCount() {
        return quadCount;
    }

    public int vertexCount() {
        return quadCount * VERTICES_PER_QUAD;
    }

    public int capacityQuads() {
        return vertices.length / BYTES_PER_QUAD;
    }

    public boolean isEmpty() {
        return quadCount == 0;
    }

    /** Returns a view of the used vertices, with position zero and limit at the last written byte. */
    public ByteBuffer data() {
        ByteBuffer view = buffer.duplicate().order(buffer.order());
        view.position(0);
        view.limit(quadCount * BYTES_PER_QUAD);
        return view;
    }

    private void writeVertex(int vertex, float x, float y, float u, float v, int color) {
        int offset = vertex * STRIDE;
        buffer.putFloat(offset, x);
        buffer.putFloat(offset + 4, y);
        buffer.putFloat(offset + 8, z);
        buffer.putFloat(offset + 12, u);
        buffer.putFloat(offset + 16, v);
        GuiColor.writeRGBA(vertices, offset + 20, color);
    }

    private void ensureCapacity() {
        if (quadCount < capacityQuads()) return;
        int oldLength = vertices.length;
        vertices = Arrays.copyOf(vertices, oldLength * 2);
        buffer = ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder());
    }

    private static void requireFinite(float x0, float y0, float x1, float y1, float x2, float y2,
                                      float x3, float y3, float u0, float v0, float u1, float v1) {
        if (!Float.isFinite(x0) || !Float.isFinite(y0) || !Float.isFinite(x1) || !Float.isFinite(y1)
                || !Float.isFinite(x2) || !Float.isFinite(y2) || !Float.isFinite(x3) || !Float.isFinite(y3)
                || !Float.isFinite(u0) || !Float.isFinite(v0) || !Float.isFinite(u1) || !Float.isFinite(v1)) {
            throw new IllegalArgumentException("Quad vertices and UVs must be finite");
        }
    }
}
