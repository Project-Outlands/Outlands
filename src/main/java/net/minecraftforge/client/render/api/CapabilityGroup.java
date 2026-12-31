package net.minecraftforge.client.render.api;

/**
 * A named thing a backend can do, which it may therefore refuse by name.
 *
 * <p><b>Why groups and not an API level.</b> A version number says "everything up to here", which forces every
 * backend to implement every effect in that range or lie about its version. A backend that has compute but not
 * multi-target would have to answer a level, and either answer would mislead half its callers. Groups let a mod ask
 * about the one thing it needs, and let the answer differ per group.</p>
 *
 * <p><b>Where the list comes from.</b> Each entry is something a real mod was observed to need, or something the
 * document's reference effects need (see {@code docs/render-api.md} §6 and §9.4). The list is not a promise that a
 * backend will grow them: a backend that cannot do one refuses it, and that is the end of the matter.</p>
 *
 * <p><b>{@link #CORE} has to stay small.</b> It is the only group every backend must be able to implement exactly, so
 * anything that one of the three cannot do belongs in its own group. Adding to it is how this vocabulary would become
 * unimplementable.</p>
 */
public enum CapabilityGroup {

    /**
     * Targets, programs, meshes, passes, uniforms by name, blend/depth/cull, alpha test, scissor, and recorded order.
     *
     * <p>The one group a backend may not answer "yes" to on the strength of a plan: everything here has to work.</p>
     *
     * <p><b>Alpha test is not state here.</b> In a shader-based API the same rule is {@code discard} in the fragment
     * stage - which is where all three backends end up implementing it anyway, and what the document's §5 table says.
     * It is listed in this group because the capability has to be stated somewhere; the API does not carry a threshold
     * and a comparison for a mod to send.</p>
     */
    CORE,

    /** Line primitives wider than one pixel, limited by {@link Caps#maxLineWidth()}. */
    LINE_WIDTH,

    /** A pass writing two or more colour attachments: deferred shading, G-buffers, decals with a normal target. */
    MULTI_TARGET,

    /** A depth attachment that can also be sampled, which is what any effect that reconstructs position needs. */
    DEPTH_AS_TEXTURE,

    /** A floating-point colour attachment, which is what any effect that adds light needs. */
    HDR_TARGET,

    /** A compute pipeline, for GPU simulation and GPU sorting. */
    COMPUTE,

    /** Shader-readable and shader-writable buffers, the other half of {@link #COMPUTE}. */
    STORAGE_BUFFERS,

    /** Draw parameters read from a buffer the GPU wrote, which is what GPU-driven culling needs. */
    INDIRECT_DRAW,

    /** 3D, cube and array textures and targets: reflection volumes, cube shadows, splatting. */
    TEXTURE_DIMENSIONS,

    /** Samplers as objects, so the same texture can be read with different filtering in the same frame. */
    SEPARATE_SAMPLER,

    /** Sampling this frame's colour or depth: refraction, distortion, blurring what was just drawn. */
    SCENE_INPUTS,

    /** Borrowing textures owned by Minecraft's texture manager, including resource-pack and animated textures. */
    VANILLA_TEXTURES,

    /**
     * The built-in item effect: a mod hands over a stack, a transform and matrices, and the backend owns the shader,
     * the vertex layout, the atlas binding, the tint handling and the mesh cache.
     *
     * <p>Standard item rendering must not require every porting mod to author a shader, so this is a higher-level
     * entry point than {@code program} - and a capability of its own, because a backend may implement the drawing
     * primitives without offering a replacement for {@code RenderItem}.</p>
     */
    ITEM_EFFECT,

    /**
     * The built-in model effect: a mod hands over a vanilla {@code ModelRenderer} hierarchy, a scale and matrices,
     * and the backend bakes the boxes and owns the vertex layout and the shader.
     *
     * <p>Every mod that ports a vanilla {@code ModelBase} would otherwise write the same baker and the same shader,
     * and would get the transform semantics subtly wrong in a place no test looks. This is the item effect's
     * counterpart for entity and armor models, and a capability of its own for the same reason: a backend may
     * implement the drawing primitives without offering a replacement for {@code ModelRenderer.render}.</p>
     */
    MODEL_EFFECT,

    /** Geometry shaders. Rare, and two of the three backends cannot do it at all. */
    GEOMETRY_SHADERS,

    /** Reading back transformed vertices. */
    TRANSFORM_FEEDBACK,

    /** Arrays of samplers, with the length available from {@link Caps#maxSamplerArrayLength()}. */
    SAMPLER_ARRAYS,

    /**
     * The backend's own command buffer and device, handed over as opaque handles.
     *
     * <p>The escape hatch for a mod that knows exactly what it wants and does not care about the other two backends.
     * A mod that asks for this is opting out of portability, and the API's job is to say so rather than to pretend
     * the effect is portable.</p>
     */
    NATIVE_COMMANDS
}
