package net.minecraftforge.client.render.api;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.item.ItemRenderApi;
import net.minecraftforge.client.render.model.ModelRenderApi;

/**
 * The render surface a mod talks to, whichever backend is drawing.
 *
 * <p>Query {@link #caps()} before registering an effect. {@link CapabilityGroup#CORE} defines the minimum
 * drawing path; other groups are independent, not an API version or a promise about the native device.</p>
 *
 * <p><b>Threads.</b> Workers may request textures, samplers, targets, programs, compute programs, meshes and
 * storage, and upload mesh, texture and storage data. Each upload publishes one whole update; the caller may
 * reuse its source buffers on return. Synchronize with a worker before submitting work that must see its update.
 * Reading the current frame, borrowing Minecraft textures, opening and closing passes, writing uniforms, drawing,
 * capturing and dispatching are render-thread operations. A shared graphics context does not confer ownership
 * of the game frame.</p>
 *
 * <p><b>Lifetime.</b> Close each acquired handle when finished. Closing is idempotent and prevents new use;
 * it cannot invalidate another acquisition or undo an accepted submission. The backend retains resources until
 * that work is done. Passing a handle to a target, uniforms or a draw does not transfer ownership.</p>
 *
 * <p><b>Never null.</b> {@link #get()} answers in every session, including a backend that offers no API: a mod that
 * probes at {@code preInit} gets an object that refuses by name, rather than a null check it might forget and a
 * {@code NullPointerException} in a place that says nothing about rendering.</p>
 */
public interface RenderApi {

    /**
     * The API for this session.
     *
     * <p>Returns the selected backend's implementation, or - when the selected backend offers none - an object whose
     * every creation call refuses with {@link UnsupportedCapability} and whose {@link #caps()} claims nothing. Never
     * null.</p>
     */
    static RenderApi get() {
        return RenderApis.get();
    }

    /** What this backend can do. Never null; claims nothing when no API is installed. */
    Caps caps();

    /**
     * The frame being built: its number, when it began, the rectangle of its target, the world camera if the world
     * pass has established one, and the camera of the frame before.
     *
     * <p>Render thread only. Never null: even a backend that offers no API still answers with the frame's
     * number and time. What a backend without a world pass cannot answer is the
     * camera, and {@link FrameView#camera()} is null there rather than a matrix that would put things somewhere
     * wrong. See {@link FrameView} for what each value means and {@link Camera} for the conventions the matrices
     * follow.</p>
     */
    FrameView frameView();

    /** A texture. */
    Texture texture(TextureDesc desc);

    /**
     * Borrows a texture currently managed by Minecraft's {@code TextureManager}.
     *
     * <p>Each call acquires a read-only view, not the image. Closing it affects neither the texture manager nor
     * other views. The view follows resource reloads and animation; the image cannot be uploaded to, resampled
     * with different parameters or attached to a target through this handle.</p>
     *
     * <p>Render thread only. Requires {@link CapabilityGroup#VANILLA_TEXTURES}.</p>
     *
     * @param location the texture resource to borrow
     */
    Texture importTexture(ResourceLocation location);

    /** A separate sampler. Requires {@link CapabilityGroup#SEPARATE_SAMPLER}. */
    Sampler sampler(SamplerDesc desc);

    /** A target: the attachments one pass renders into. */
    Target target(TargetDesc desc);

    /** An independently closable handle. Equivalent descriptions may share compiled code. */
    Program program(ProgramDesc desc);

    /**
     * The built-in item effect, for backends that offer one.
     *
     * <p>This is the standard path for porting vanilla {@code RenderItem} callers: the backend owns the shader and mesh
     * implementation, so the mod only supplies the stack, transform and matrices.</p>
     *
     * <p><b>Refused unless {@link CapabilityGroup#ITEM_EFFECT} is present.</b> A backend that offers the effect
     * overrides this; every other implementation - including the one answering when no backend is installed -
     * refuses by name rather than handing back an object whose every method quietly returns {@code false}.</p>
     */
    default ItemRenderApi itemRender() {
        throw UnsupportedCapability.of(CapabilityGroup.ITEM_EFFECT, caps().backendId(), "the built-in item effect");
    }

    /**
     * The built-in model effect, for backends that offer one.
     *
     * <p>The standard path for porting vanilla {@code ModelBase} callers: the backend bakes the boxes and owns the
     * vertex layout and the shader, so the mod only supplies the model, the transform and the matrices.</p>
     *
     * <p><b>Refused unless {@link CapabilityGroup#MODEL_EFFECT} is present.</b> A backend that offers the effect
     * overrides this; every other implementation - including the one answering when no backend is installed -
     * refuses by name.</p>
     */
    default ModelRenderApi modelRender() {
        throw UnsupportedCapability.of(CapabilityGroup.MODEL_EFFECT, caps().backendId(), "the built-in model effect");
    }

    /** A compute program. Refused unless {@link CapabilityGroup#COMPUTE} is present. */
    Compute compute(ComputeDesc desc);

    /** Reusable geometry. Each upload replaces the version used by subsequent draws. */
    Mesh mesh(MeshDesc desc);

    /** A shader-visible buffer. Refused unless {@link CapabilityGroup#STORAGE_BUFFERS} is present. */
    Storage storage(StorageDesc desc);

    /** A pass: where the draws that name it land, and what happens to its attachments first. */
    Pass pass(PassDesc desc);

    /** A fresh, reusable set of values and bindings. */
    Uniforms uniforms();

    /**
     * Copies what the frame has drawn so far into {@code into}, at this point in the frame.
     *
     * <p>Refused unless {@link CapabilityGroup#SCENE_INPUTS} is present. The copy is recorded where the call is made,
     * so a draw after it samples the frame as it stood; a draw before it does not. The rectangle is the current
     * target's top-left corner, as large as the texture and clipped to the target - a texture larger than the target
     * captures all there is rather than failing.</p>
     *
     * @param source {@code COLOR} for an {@code RGBA8} texture, {@code DEPTH} for a {@code DEPTH32} one
     */
    void captureScene(SceneSource source, Texture into);

    /**
     * The same copy, as part of a pass: it happens where the pass runs.
     *
     * <p>For a pass anchored to a position in the frame ({@link PassDesc#at(String)}), that position is later than the
     * call - possibly much later, and possibly before the next thing the mod draws. A capture that happened at the
     * call would be a picture of the wrong moment, so a capture that belongs to an anchored pass has to say which
     * pass it belongs to. The pass-less form keeps meaning exactly what it says: the frame as it stands when it is
     * called.</p>
     */
    void captureScene(Pass pass, SceneSource source, Texture into);

    /**
     * Submits a draw in the current frame. Ordinary draws keep their position relative to vanilla and other
     * draws; an {@linkplain PassDesc#at(String) anchored} pass executes at its boundary instead.
     *
     * <p>The submission retains the uniform values, bindings and mesh version at this call, not at pass close
     * or replay. The caller may immediately rewrite the uniforms, re-upload the mesh or close its handles.
     * Image <em>contents</em> follow execution order: the draw samples writes preceding its execution, not a
     * copy of the image taken when the binding was recorded. Do not sample an attachment being written by
     * the same draw.</p>
     */
    void draw(Pass pass, DrawCall call);

    /** The same, with the draw parameters read from a buffer. Refused unless {@link CapabilityGroup#INDIRECT_DRAW}. */
    void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands);

    /** Records one dispatch. Refused unless {@link CapabilityGroup#COMPUTE}. */
    void dispatch(Pass pass, Compute compute, DispatchSize groups);

    /**
     * Draws over the whole of the pass's target, with no vertex buffer of the mod's own.
     *
     * <p>A separate entry point because it is a separate thing: the geometry is three vertices the backend generates,
     * and a mod that had to upload them would be uploading the same triangle in every effect that needs one.</p>
     *
     * <p><b>The call's mesh is not read.</b> Its program, uniforms, blend, depth, cull, instance count and scissor
     * are; the geometry is the backend's, and it is always a triangle. Topology belongs to {@link MeshDesc}, which
     * this entry point deliberately does not read.</p>
     *
     * <p><b>Where the triangle is.</b> In clip space: x and y cover the whole rectangle and z is the near plane, so
     * a program that passes the position through draws at the nearest depth there is. The texture coordinates follow
     * the position ({@code uv = (xy + 1) / 2}), which is what makes {@code v = 0} the top row of a target.</p>
     */
    void fullscreenPass(Pass pass, DrawCall call);
}
