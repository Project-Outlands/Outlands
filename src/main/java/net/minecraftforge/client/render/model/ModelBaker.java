package net.minecraftforge.client.render.model;

import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.model.PositionTextureVertex;
import net.minecraft.client.model.TexturedQuad;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.Predicate;

/**
 * Vanilla model geometry as vertices in {@link #LAYOUT}: the part every implementation of {@link ModelRenderApi}
 * shares, and the part that has to match vanilla exactly.
 *
 * <p><b>What is read.</b> A {@code ModelBox} is built with its six quads and then left alone, so those quads - not
 * the box's extents and a texture offset looked up again - are the geometry. The difference is everything the
 * constructor applied and the fields do not show: the inflate an armor box is given so it sits outside the body, the
 * mirror flag of a single box, and any texture coordinates a model patched afterwards.</p>
 *
 * <p><b>What is written.</b> One vertex per corner, in the layout vanilla's own model format declares: three floats
 * of position, two of texture coordinates, and a normal as three normalised bytes next to the padding byte the format
 * has for them. Quads become two triangles in the corner order vanilla draws them, so the winding is unchanged.</p>
 */
final class ModelBaker {

    /** Vanilla's model format: position, texture coordinates, and a byte normal with its padding. */
    static final VertexLayout LAYOUT = VertexLayout.of(DefaultVertexFormats.OLDMODEL_POSITION_TEX_NORMAL);

    private static final Matrix4f IDENTITY = new Matrix4f();

    private ModelBaker() {}

    /**
     * The matrix vanilla has when it draws this part's own boxes and then its children.
     *
     * <p>{@code ModelRenderer.render} translates by the offset, and then - whether or not the part is rotated -
     * translates by the rotation point times the scale, rotating in Z, Y, X order when any angle is set. The
     * translate back happens after the part's own boxes and its children have both been drawn, which is why the two
     * share one matrix.</p>
     */
    static Matrix4f partMatrix(ModelRenderer part, float scale, Matrix4f destination) {
        destination.identity().translate(part.offsetX, part.offsetY, part.offsetZ);
        boolean rotated = part.rotateAngleX != 0.0f || part.rotateAngleY != 0.0f || part.rotateAngleZ != 0.0f;
        boolean pivoted = part.rotationPointX != 0.0f || part.rotationPointY != 0.0f
                || part.rotationPointZ != 0.0f;
        if (rotated || pivoted) {
            destination.translate(part.rotationPointX * scale, part.rotationPointY * scale,
                    part.rotationPointZ * scale);
        }
        if (rotated) {
            if (part.rotateAngleZ != 0.0f) destination.rotateZ(part.rotateAngleZ);
            if (part.rotateAngleY != 0.0f) destination.rotateY(part.rotateAngleY);
            if (part.rotateAngleX != 0.0f) destination.rotateX(part.rotateAngleX);
        }
        return destination;
    }

    /** One part's boxes in the part's own space, scaled. The buffer is ready to upload: position at zero, limit set. */
    static ByteBuffer vertices(ModelRenderer part, float scale) {
        ByteBuffer buffer = buffer(vertexCount(part));
        Vector3f position = new Vector3f();
        Vector3f normal = new Vector3f();
        writePart(buffer, part, IDENTITY, scale, position, normal);
        return buffer.flip();
    }

    /** A hierarchy in the root's parent space, scaled. The buffer is ready to upload. */
    static ByteBuffer vertices(ModelRenderer root, float scale, Predicate<ModelRenderer> include) {
        ByteBuffer buffer = buffer(vertexCount(root, include));
        Vector3f position = new Vector3f();
        Vector3f normal = new Vector3f();
        writeHierarchy(buffer, root, IDENTITY, scale, include, position, normal);
        return buffer.flip();
    }

    private static void writeHierarchy(ByteBuffer buffer, ModelRenderer part, Matrix4fc parent, float scale,
                                       Predicate<ModelRenderer> include, Vector3f position, Vector3f normal) {
        if (part.isHidden || !part.showModel) return;
        Matrix4f matrix = new Matrix4f(parent).mul(partMatrix(part, scale, new Matrix4f()));
        if (include.test(part)) {
            writePart(buffer, part, matrix, scale, position, normal);
        }
        if (part.childModels != null) {
            for (ModelRenderer child : part.childModels) {
                writeHierarchy(buffer, child, matrix, scale, include, position, normal);
            }
        }
    }

    private static void writePart(ByteBuffer buffer, ModelRenderer part, Matrix4fc matrix, float scale,
                                  Vector3f position, Vector3f normal) {
        for (ModelBox box : part.cubeList) {
            for (TexturedQuad quad : box.quadList) {
                if (quad == null || quad.vertexPositions.length < 3) continue;
                writeQuad(buffer, quad, matrix, scale, position, normal);
            }
        }
    }

    private static void writeQuad(ByteBuffer buffer, TexturedQuad quad, Matrix4fc matrix, float scale,
                                  Vector3f position, Vector3f normal) {
        PositionTextureVertex[] corners = quad.vertexPositions;
        normal(quad, matrix, normal);
        byte nx = encode(normal.x);
        byte ny = encode(normal.y);
        byte nz = encode(normal.z);
        // A fan over the corners: the two triangles of a quad are (0, 1, 2) and (0, 2, 3), in vanilla's order.
        for (int index = 1; index + 1 < corners.length; index++) {
            put(buffer, corners[0], matrix, scale, position, nx, ny, nz);
            put(buffer, corners[index], matrix, scale, position, nx, ny, nz);
            put(buffer, corners[index + 1], matrix, scale, position, nx, ny, nz);
        }
    }

    private static void put(ByteBuffer buffer, PositionTextureVertex corner, Matrix4fc matrix, float scale,
                            Vector3f position, byte nx, byte ny, byte nz) {
        Vec3d vertex = corner.vector3D;
        position.set((float) vertex.x * scale, (float) vertex.y * scale, (float) vertex.z * scale);
        matrix.transformPosition(position);
        buffer.putFloat(position.x).putFloat(position.y).putFloat(position.z)
                .putFloat(corner.texturePositionX).putFloat(corner.texturePositionY)
                .put(nx).put(ny).put(nz).put((byte) 0);
    }

    /**
     * The quad's normal, as {@code TexturedQuad.draw} computes it: {@code (v1 - v2) x (v1 - v0)}, normalised - and
     * rotated by the part's matrix, since a baked hierarchy has no matrix left at draw time to do it with.
     */
    private static void normal(TexturedQuad quad, Matrix4fc matrix, Vector3f normal) {
        Vec3d v0 = quad.vertexPositions[0].vector3D;
        Vec3d v1 = quad.vertexPositions[1].vector3D;
        Vec3d v2 = quad.vertexPositions[2].vector3D;
        double ax = v1.x - v2.x;
        double ay = v1.y - v2.y;
        double az = v1.z - v2.z;
        double bx = v1.x - v0.x;
        double by = v1.y - v0.y;
        double bz = v1.z - v0.z;
        normal.set((float) (ay * bz - az * by), (float) (az * bx - ax * bz), (float) (ax * by - ay * bx));
        matrix.transformDirection(normal);
        // A degenerate quad has no direction to keep, and normalising zero would turn it into NaN.
        if (normal.lengthSquared() > 0.0f) normal.normalize();
    }

    private static byte encode(float component) {
        return (byte) (int) (component * 127.0f);
    }

    private static int vertexCount(ModelRenderer part) {
        int triangles = 0;
        for (ModelBox box : part.cubeList) {
            for (TexturedQuad quad : box.quadList) {
                if (quad != null) triangles += Math.max(0, quad.vertexPositions.length - 2);
            }
        }
        return triangles * 3;
    }

    private static int vertexCount(ModelRenderer part, Predicate<ModelRenderer> include) {
        if (part.isHidden || !part.showModel) return 0;
        int count = include.test(part) ? vertexCount(part) : 0;
        if (part.childModels != null) {
            for (ModelRenderer child : part.childModels) {
                count += vertexCount(child, include);
            }
        }
        return count;
    }

    private static ByteBuffer buffer(int vertices) {
        return BufferUtils.createByteBuffer(Math.multiplyExact(vertices, LAYOUT.stride()))
                .order(ByteOrder.nativeOrder());
    }
}
