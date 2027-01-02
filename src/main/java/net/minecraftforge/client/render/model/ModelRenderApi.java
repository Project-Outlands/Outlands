package net.minecraftforge.client.render.model;

import net.minecraft.client.model.ModelRenderer;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.Texture;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.function.Predicate;

/**
 * The render API's built-in model effect: vanilla {@code ModelBase} geometry drawn through the portable API.
 *
 * <p><b>What the mod says and what the backend owns.</b> The mod supplies a {@code ModelRenderer}, the scale it would
 * have passed to {@code render}, and the matrices. The backend bakes the boxes into a mesh, owns the vertex layout
 * and the shader, and draws it - so a porting mod writes neither a baker nor a shader, and gets the transform
 * semantics vanilla has rather than the ones it would have re-derived.</p>
 *
 * <p><b>The geometry is vanilla's own.</b> Baking reads the quads a {@code ModelBox} built, so an inflated box is
 * inflated, a mirrored box is mirrored, and a quad whose texture coordinates a model patched afterwards keeps them.
 * It then applies the matrices {@code ModelRenderer.render} applies: the part's offset, its rotation point times the
 * scale, and its rotations in Z, Y, X order.</p>
 *
 * <p><b>Two ways to bake.</b> {@link #bake} keeps one part in its own space, to be drawn with {@link #partMatrix}
 * every frame - which is how a part whose angles change each frame is drawn without rebuilding anything.
 * {@link #bakeHierarchy} folds a hierarchy into one mesh in the root's parent space, which is what a rigid subtree
 * wants. A hierarchy is baked as it stands: a part that is hidden or switched off when the mesh is made is left out
 * of it, exactly as it would be by the {@code render} call of that frame.</p>
 *
 * <p><b>Lighting is the effect's, not the contract's.</b> A lit draw multiplies by a fixed directional term, which
 * is what the current shader does, and {@code unlit} at one skips it. A backend may light models from the lightmap
 * instead without changing this interface.</p>
 *
 * <p><b>Threads.</b> Baking may run on a worker, because all it does is create a mesh and upload it, as long as the
 * model is not being changed at the same time. Drawing is render-thread only.</p>
 *
 * <p><b>Obtained through {@link net.minecraftforge.client.render.api.RenderApi#modelRender()}</b>, which refuses by
 * name unless {@link net.minecraftforge.client.render.api.CapabilityGroup#MODEL_EFFECT} is present.</p>
 */
public interface ModelRenderApi {

    /**
     * Whether this backend offers the effect at all.
     *
     * <p>The same answer as {@code caps().supports(MODEL_EFFECT)}, for a caller that already holds the effect rather
     * than the API: asking at {@code preInit} is how a mod decides what to register, this is how a call site
     * re-checks.</p>
     */
    boolean isAvailable();

    /**
     * Every box of one part as one mesh, in the part's own space, with {@code scale} applied to the vertices.
     *
     * <p>This is the part of a model that moves on its own: bake it once, then draw it each frame with
     * {@link #partMatrix} for the transform the part has that frame. The mesh belongs to the caller, which closes
     * it when the model goes away.</p>
     *
     * @param part  the part whose boxes are baked; its children are not
     * @param scale the scale {@code ModelRenderer.render} would have been given
     */
    Mesh bake(ModelRenderer part, float scale);

    /**
     * A hierarchy as one mesh, in the root's parent space.
     *
     * <p>The root and every descendant that is neither hidden nor switched off are visited, each with the matrix
     * vanilla's {@code render} would have reached it through. {@code include} decides whose boxes go into the mesh;
     * an excluded part's children are still visited, so a subtree can be split into meshes by kind - a model and its
     * glow, say - without splitting the hierarchy.</p>
     *
     * @param root    the part to start from; the matrix it is baked through is the one its own parent would have
     * @param scale   the scale {@code ModelRenderer.render} would have been given
     * @param include whether this part's own boxes belong in the mesh
     */
    Mesh bakeHierarchy(ModelRenderer root, float scale, Predicate<ModelRenderer> include);

    /**
     * The matrix vanilla has when it draws this part's own boxes and then its children: the part's offset, its
     * rotation point times {@code scale}, and its rotations in Z, Y, X order.
     *
     * <p>One method rather than two because vanilla has one matrix there. A part with a rotation point and no
     * rotation still draws itself translated by that point; only what comes after the part's own boxes is
     * translated back, and by then its children have been drawn too.</p>
     *
     * @param scale       the scale {@code ModelRenderer.render} would have been given
     * @param destination the matrix to write; may be the caller's own scratch
     */
    static Matrix4f partMatrix(ModelRenderer part, float scale, Matrix4f destination) {
        return ModelBaker.partMatrix(part, scale, destination);
    }

    /**
     * Draws a baked mesh, lit by the effect's fixed directional term, with back faces culled.
     *
     * These matrices have independent purposes. For a moving part, compose its local transform into
     * <em>both</em> the complete position transform and the normal transform. Unlike the item effect,
     * this effect does not multiply the matrices together.
     *
     * @param meshToClip complete transform from baked mesh positions to portable clip space
     * @param normalToLight transform for normal directions only (w = 0); use the inverse transpose of the
     *                      linear mesh-to-light transform for non-uniform scales, never the projection
     * @param tint           {@code 0xRRGGBB} multiplied into the texture
     * @param unlit          zero for the lit draw, one to skip the light
     */
    void draw(Pass pass, Mesh mesh, Texture texture, Matrix4fc meshToClip, Matrix4fc normalToLight, int tint,
              Blend blend, Depth depth, float unlit);

    /** The same, with the caller's cull mode. */
    void draw(Pass pass, Mesh mesh, Texture texture, Matrix4fc meshToClip, Matrix4fc normalToLight, int tint,
              Blend blend, Depth depth, float unlit, Cull cull);
}
