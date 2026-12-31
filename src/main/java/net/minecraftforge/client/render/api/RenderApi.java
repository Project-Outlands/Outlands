package net.minecraftforge.client.render.api;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.item.ItemRenderApi;
import net.minecraftforge.client.render.model.ModelRenderApi;

/**
 * The render surface a mod talks to, whichever backend is drawing.
 *
 * <p><b>Why one interface and not three.</b> The three backends (Vulkan, the game's own GL, SDL_GPU) differ in what
 * they can do, not in what a target, a program or a draw means. Those meanings are this interface; what they can do is
 * {@link #caps()}. A mod writes one implementation per effect and asks about capabilities once.</p>
 *
 * <p><b>Objects are created once, draws are recorded per frame.</b> {@code texture/sampler/target/program/compute/
 * mesh/storage} create objects and may be called from any thread; {@code pass/uniforms/draw} record work and are
 * render-thread only. {@link #importTexture(ResourceLocation)} is the exception: it resolves Minecraft's live texture
 * state and is render-thread only. A mod that creates a texture from a worker is doing something legal; one that draws
 * from a worker is not, and the backend reports it rather than racing.</p>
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
     * <p>Never null, and never a refusal: every backend has a frame, and a backend that offers no API at all still
     * answers with the frame's number and its time. What a backend without a world pass cannot answer is the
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
     * <p>The returned texture is a non-owning view: {@code TextureManager} keeps ownership of the image, so uploads are
     * refused and closing the view does not delete the vanilla texture. The view resolves the current texture again
     * when it is bound, which means resource reloads and animated texture updates are visible without recreating the
     * view.</p>
     *
     * <p>Unlike {@link #texture(TextureDesc)}, this call is render-thread only: it reads the live texture handle and
     * queries its level-zero metadata. Refused unless {@link CapabilityGroup#VANILLA_TEXTURES} is present.</p>
     *
     * @param location the texture resource to borrow
     */
    Texture importTexture(ResourceLocation location);

    /** A sampler. */
    Sampler sampler(SamplerDesc desc);

    /** A target: the attachments one pass renders into. */
    Target target(TargetDesc desc);

    /** A graphics program, compiled and cached by source hash. */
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

    /** Geometry the API owns, uploaded once and drawn many times. */
    Mesh mesh(MeshDesc desc);

    /** A shader-visible buffer. Refused unless {@link CapabilityGroup#STORAGE_BUFFERS} is present. */
    Storage storage(StorageDesc desc);

    /** A pass: where the draws that name it land, and what happens to its attachments first. */
    Pass pass(PassDesc desc);

    /** A fresh set of values for one draw. */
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

    /** Records one draw into the current frame, at this moment. */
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
