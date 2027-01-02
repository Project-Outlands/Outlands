package net.minecraftforge.client.render.api;

/**
 * A named thing a backend can do, which it may therefore refuse by name.
 *
 * <p><b>Why groups and not an API level.</b> A version number says "everything up to here", which forces every
 * backend to implement every effect in that range or lie about its version. A backend that has compute but not
 * multi-target would have to answer a level, and either answer would mislead half its callers. Groups let a mod ask
 * about the one thing it needs, and let the answer differ per group.</p>
 *
 * <p><b>{@link #CORE} has to stay small.</b> It is the only group every backend must be able to implement exactly, so
 * anything that one of the three cannot do belongs in its own group. Adding to it is how this vocabulary would become
 * unimplementable.</p>
 */
public enum CapabilityGroup {

    /**
     * Ordered passes and explicit draw state (blend, depth, cull, scissor and write masks). Alpha testing uses
     * fragment {@code discard}. A required combination is non-indexed triangles in {@code POSITION_TEX_COLOR},
     * the {@link ProgramDesc} shader subset, named uniforms, a sampled 2D {@link TextureFormat#RGBA8_UNORM}
     * image and a single colour target that a later pass can sample. This includes full and rectangular uploads
     * at any physical mip level of an owned 2D RGBA8 UNORM texture, not automatic mip generation.
     *
     * <p>Other layouts, formats and shader constructs are not implied. Device limits still apply.</p>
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
