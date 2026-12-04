package net.minecraftforge.client.render.state.backend;

/**
 * Render state for one frame, in the terms vanilla sets it.
 *
 * <p><b>Method names are the operation, not the GL entry point.</b> {@link #depthFunc(int)} rather than
 * {@code glDepthFunc}. Where a parameter is still a GL enum, it is because that is the parameter type of
 * {@code GlStateManager}'s own public method - mods pass those ints - so it is vanilla's vocabulary rather than an
 * artefact of how GL happens to spell the call. Each implementation is expected to reject values it does not
 * understand instead of ignoring them.</p>
 *
 * <p><b>Matrices are part of the state, not of the caller.</b> GL keeps a per-mode stack that the draw call reads
 * implicitly; Vulkan's matrices are push-constant data, so a backend has to hold the stack itself and hand it over
 * at draw time. That is why the matrix methods are here rather than being left as CPU-only bookkeeping in
 * {@code GlStateManager}.</p>
 *
 * <p><b>Why {@link FloatBuffer} on {@link #multiply(FloatBuffer)} and nowhere else.</b> That method's parameter is
 * literally the caller's buffer - vanilla and mods build a {@code FloatBuffer} and hand it over - so it is passed
 * through rather than copied into a matrix type. Every other matrix method takes numbers, so no matrix type appears
 * in the signature. The implementation uses JOML internally, which is already the declared math library for the
 * render seams (see {@code net.minecraftforge.client.render.state.MatrixView}).</p>
 */
public interface FrameState {

    void capability(Capability capability, boolean enabled);

    /** Whether a capability is currently enabled. */
    boolean isEnabled(Capability capability);

    /** The current vertex colour, four components in 0..1. */
    float[] currentColor();

    /** The current viewport as {@code x, y, width, height}. */
    int[] viewport();

    /** Whether depth writes are enabled. */
    boolean depthWriteEnabled();

    /**
     * The projection matrix currently in effect.
     *
     * <p>Read at draw time because that is when GL read it too: the draw uses whatever the stack held when it was
     * issued, not what it held when the matrix was set.</p>
     */
    org.joml.Matrix4fc projection();

    /** The modelview matrix currently in effect. */
    org.joml.Matrix4fc modelView();

    /**
     * Multiplies projection by modelview and writes the 16 column-major float values into {@code target}.
     */
    default void computeMvp(float[] target) {
        new org.joml.Matrix4f(projection()).mul(modelView()).get(target);
    }

    /**
     * Copies the matrix currently in effect for a GL matrix target into {@code out}, column-major, 16 floats.
     *
     * <p><b>Why this is a matrix method and not a state query.</b> {@code glGetFloatv} is the only state readback
     * vanilla performs at all - four call sites, {@code RenderChunk.initModelviewMatrix}, {@code ActiveRenderInfo},
     * {@code ClippingHelperImpl} and {@code TileEntityEndPortalRenderer} - and every one of them asks for
     * {@code GL_MODELVIEW_MATRIX} or {@code GL_PROJECTION_MATRIX}. So the readback is a matrix readback: the stack
     * this interface already keeps is the whole answer, with no GL query and no invented value. Anything else is a
     * gap this method names rather than a number this method guesses.</p>
     *
     * <p>Written from position 0 of {@code out} without moving its position, because {@code glGetFloatv} writes where
     * the buffer points rather than advancing it, and vanilla reuses these buffers across draws.</p>
     *
     * @param glMatrixTarget {@code GL_MODELVIEW_MATRIX} (2982), {@code GL_PROJECTION_MATRIX} (2983) or
     *                       {@code GL_TEXTURE_MATRIX} (2984)
     */
    void readMatrix(int glMatrixTarget, java.nio.FloatBuffer out);

    /** The same sixteen floats, column-major, for a caller that wants to look at a matrix rather than store it. */
    float[] readMatrixValues(int glMatrixTarget);

    void depthFunc(int glComparison);

    /** The depth comparison function currently in effect (e.g. GL_LEQUAL 515, GL_EQUAL 514). */
    int depthFunc();

    /**
     * The 4x4 texture matrix (mode 5890) currently in effect for texture unit 0, or {@code null} if it is identity.
     *
     * <p>Used for enchantment glint and repeating texture effects that scroll or scale texture coordinates.</p>
     */
    float[] textureMatrix();

    /**
     * Reports that the active texture unit changed.
     *
     * @param unit the texture unit, zero-based
     */
    void activeTextureUnit(int unit);

    /**
     * The active texture unit, zero-based.
     */
    int activeTextureUnit();

    /**
     * The normal matrix (inverse transpose of modelview 3x3) for lighting, or {@code null} if none.
     */
    float[] normalMatrix();

    void alphaFunc(int glComparison, float reference);

    /** Whether the alpha test is active, i.e. whether fragments below the reference are discarded. */
    boolean alphaTestEnabled();

    /**
     * The alpha test's reference value.
     *
     * <p>Read at draw time with {@link #alphaTestEnabled()} because it decides whether fragments exist at all. It is
     * not a cosmetic detail: without it a transparent texel still writes its colour when blending happens to be off,
     * which is how the main menu's wordmark turned into a black rectangle.</p>
     */
    float alphaReference();

    /**
     * The alpha test's comparison, as a GL enum.
     *
     * <p>Reported rather than interpreted so the backend can reject a comparison it does not implement instead of
     * quietly testing something else.</p>
     */
    int alphaComparison();

    // region fog
    //
    // GL's fog is a fragment-stage term computed from the eye-space distance and five pieces of state. The five setters
    // below are that state, kept here because vanilla sets them through GlStateManager's named setters - setFog,
    // setFogDensity, setFogStart, setFogEnd, and the raw glFog/glFogi pair EntityRenderer and the default profile call.
    //
    // They travel with the draw: the mode, the density, the range and the colour go into the push constant block, and
    // the fragment stage measures the distance itself and mixes the colour in by it. GL measures fog per fragment -
    // the planar distance is the absolute eye-space z, and the radial one is the length of the eye-space position -
    // and interpolating a distance from the vertices goes wrong exactly where a mesh straddles the eye.

    /** {@code glFogi(GL_FOG_MODE)}: {@code GL_EXP} (2048), {@code GL_EXP2} (2049) or {@code GL_LINEAR} (9729). */
    void fogMode(int glMode);

    /**
     * {@code glFogf}: one scalar fog value, named by {@code glPname}.
     *
     * <p>{@code GL_FOG_DENSITY} (2914), {@code GL_FOG_START} (2915) and {@code GL_FOG_END} (2916). The pname is carried
     * because that is the parameter vanilla's own setters pass, and because it keeps the case analysis in one place
     * instead of spread over three methods that differ only in which field they write.</p>
     */
    void fog(int glPname, float value);

    /** {@code glFog}: the same values from a buffer, which is how {@code GL_FOG_COLOR} (2918) is set.
     *
     * <p>Vanilla fills a four-float buffer with the sky colour and hands it over once per frame, so this is the call
     * that decides what the world fades into.</p>
     */
    void fog(int glPname, java.nio.FloatBuffer param);

    /**
     * {@code glFogi(GL_FOG_DISTANCE_MODE_NV)}: how the fog coordinate is measured.
     *
     * <p>GL's default ({@code GL_EYE_PLANE}) is the absolute eye-space z, which is what {@code gl_Position.w} holds
     * on the backend's shaders. {@code GL_EYE_RADIAL_NV} is the eye-to-fragment distance instead, which is what
     * {@code GL_NV_fog_distance} adds and what Immersive Engineering asks for while its "flashed" effect is on.</p>
     *
     * @return {@code true} for radial, {@code false} for the default planar distance
     */
    default boolean radialFog() {
        return false;
    }

    /** {@code glFogi(GL_FOG_DISTANCE_MODE_NV, mode)}: 34139 is radial, 34140 and 9472 are planar. */
    default void fogDistanceMode(int glMode) {
        throw new UnsupportedOperationException("fog distance mode is not implemented by this backend");
    }

    /**
     * {@code glPointSize}: the rasterised diameter of a point primitive.
     *
     * <p>Vulkan has no point size state - the vertex shader writes {@code gl_PointSize} - so this travels with the
     * draw and the stream shader reads it from the push constant. Without it, points are drawn at whatever the
     * driver picks, which is unspecified.</p>
     */
    default void pointSize(float size) {
        throw new UnsupportedOperationException("point size is not implemented by this backend");
    }

    /** The point size in effect, 1.0 when nothing has set one. */
    default float pointSize() {
        return 1.0F;
    }

    int fogMode();
    float[] fogColor();

    // region stencil
    //
    // GL's stencil state is four calls: glStencilFunc(compare, reference, compareMask), glStencilMask(writeMask),
    // glStencilOp(fail, depthFail, pass) and glEnable/glDisable(GL_STENCIL_TEST). Vulkan has the same pieces per
    // pipeline, plus the test bit; the values are recorded here and become part of the pipeline key.
    //
    // Nothing in vanilla asks for any of it. The caller this exists for is Immersive Engineering's bottling machine,
    // which masks the part of an item below the fluid level so the two halves can be drawn with different colours.

    /** {@code glStencilFunc}: the comparison, the reference value and the bits the comparison reads. */
    default void stencilFunc(int comparison, int reference, int mask) {
        throw new UnsupportedOperationException("stencil is not implemented by this backend");
    }

    /** {@code glStencilMask}: the bits a write may change. */
    default void stencilMask(int mask) {
        throw new UnsupportedOperationException("stencil is not implemented by this backend");
    }

    /** {@code glStencilOp}: what happens on fail, on depth fail and on pass. */
    default void stencilOp(int fail, int depthFail, int depthPass) {
        throw new UnsupportedOperationException("stencil is not implemented by this backend");
    }

    /** The stencil comparison function, GL enum. GL's initial value is {@code GL_ALWAYS} (519). */
    default int stencilComparison() {
        return 519;
    }

    /** The stencil reference value. GL's initial value is 0. */
    default int stencilReference() {
        return 0;
    }

    /** The bits the stencil comparison reads. GL's initial value is all ones. */
    default int stencilCompareMask() {
        return 0xFFFFFFFF;
    }

    /** The bits a stencil write may change. GL's initial value is all ones. */
    default int stencilWriteMask() {
        return 0xFFFFFFFF;
    }

    /** The operation on stencil-test failure, GL enum. GL's initial value is {@code GL_KEEP} (7680). */
    default int stencilFail() {
        return 7680;
    }

    /** The operation on depth-test failure, GL enum. GL's initial value is {@code GL_KEEP}. */
    default int stencilDepthFail() {
        return 7680;
    }

    /** The operation on pass, GL enum. GL's initial value is {@code GL_KEEP}. */
    default int stencilPass() {
        return 7680;
    }
    float fogDensity();
    float fogStart();
    float fogEnd();

    /**
     * {@code glMultiTexCoord2f} on the lightmap unit: the light that geometry without a lightmap attribute gets.
     *
     * <p>Vanilla does not give entity and item models a lightmap attribute. It sets a constant texture coordinate on
     * the lightmap unit instead, and GL's combine stage reads that for the whole draw. So this is not decoration - it
     * is the only thing that makes a mob in a cave darker than the same mob in daylight.</p>
     */
    void lightmap(float u, float v);

    /**
     * The lightmap coordinate in effect, as {@code u, v} in 0..1, or {@code null} when the game has not set one.
     *
     * <p>Read when a draw is recorded, for the same reason the matrix is: the draw uses the value that was set when it
     * was issued.</p>
     */
    float[] lightmap();

    /**
     * The texture handle the game uploads its lightmap into.
     *
     * <p>Reported rather than discovered: the backend has to sample that image, and nothing about a 16x16 texture says
     * it is the lightmap. {@code 0} means the game has not created one yet.</p>
     */
    void lightmapTexture(int texture);

    /** The lightmap texture handle, or {@code 0}. */
    int lightmapTexture();

    /**
     * Sets one parameter of one fixed-function light: its ambient or diffuse colour, or its position.
     *
     * <p>The position arrives in object space and is kept in eye space, because that is where GL keeps it: the
     * modelview current at the {@code glLight} call is applied once, there, and not again at draw time.</p>
     */
    default void glLight(int light, int pname, java.nio.FloatBuffer params) {}

    /** Sets {@code GL_LIGHT_MODEL_AMBIENT}: the ambient every light adds, independent of the vertex normal. */
    default void lightModelAmbient(java.nio.FloatBuffer params) {}

    /**
     * Sets which components and which face {@code GL_COLOR_MATERIAL} takes from the current vertex colour.
     *
     * <p>Recorded, and only {@code GL_AMBIENT_AND_DIFFUSE} on the front face is acted on - see
     * {@link net.minecraftforge.client.render.vertex.LightingModel}.</p>
     */
    default void colorMaterial(int face, int mode) {}

    /**
     * The fixed-function lighting model as it currently stands.
     *
     * <p>One immutable snapshot rather than a getter per light: a draw has to keep the model it was issued under, and
     * copying eight lights' worth of colours and directions into every draw would be both slower and easier to get
     * wrong than sharing a snapshot that changes only when the game changes the model.</p>
     */
    default net.minecraftforge.client.render.vertex.LightingModel lighting() {
        return net.minecraftforge.client.render.vertex.LightingModel.GL_DEFAULT;
    }

    // endregion

    void shadeModel(int glModel);

    /** {@code GL_SMOOTH} (7425) or {@code GL_FLAT} (7424): whether a primitive interpolates its colour. */
    int shadeModel();

    void cullFace(int glFace);

    /**
     * Which face culling removes, as the GL enum that was set ({@code GL_BACK} until something changes it).
     *
     * <p>Needed for {@code glGetInteger(GL_CULL_FACE_MODE)}, which Immersive Intelligence's manual pages ask before
     * changing it - a mod that saves and restores the mode reads it back first.</p>
     */
    int cullFace();

    void colorMask(boolean red, boolean green, boolean blue, boolean alpha);

    default void texEnv(int target, int parameterName, java.nio.FloatBuffer parameters) {}

    default void texEnvi(int target, int parameterName, int parameter) {}

    /** {@code glTexGeni}: the mode a generated texture coordinate is produced with ({@code GL_OBJECT_LINEAR} etc.). */
    default void texGenMode(int glCoord, int mode) {}

    /** {@code glTexGenfv}: the plane coefficients for one coordinate. */
    default void texGenPlane(int glCoord, int pname, java.nio.FloatBuffer plane) {}

    /**
     * Whether any coordinate is generated rather than supplied, which is what decides if a vertex has to ask.
     */
    default boolean texGenActive() {
        return false;
    }

    /**
     * Fills {@code out} with the generated (s, t, r, q) for one object-space vertex.
     *
     * <p>GL evaluates this per vertex, so it has to run where the vertices do. All four coordinates come out together
     * because the texture matrix - which is applied to them next - is projective: Betweenlands' sky rift maps the
     * sphere's position through the camera's own projection to sample the captured sky, and the perspective divide
     * happens on q. The linear modes are an exact expression in the position; the spherical ones want a normal this
     * renderer's vertex does not carry, which is said once rather than guessed at silently.</p>
     *
     * <p>{@code out} arrives holding the coordinate the vertex would otherwise carry - (u, v, 0, 1) - and only the
     * coordinates whose generation is enabled are replaced, which is what GL does.</p>
     */
    default void texGenSTQR(float x, float y, float z, float[] out) {}

    /**
     * {@code glTexEnvf}: one scalar float of texture environment state.
     *
     * <p>Separate from the buffer form because the call sites pass a literal ({@code glTexEnvf(..., GL_ALPHA_SCALE,
     * 2.0F)}); building a buffer for it in the facade would allocate on a path that is called once per mod.</p>
     */
    default void texEnvf(int target, int parameterName, float parameter) {}

    /**
     * Which combine stage the overlay colour describes: 0 for the hurt-flash interpolate, 1 for outline mode.
     *
     * <p>Defaulted rather than declared because only one backend reports it: the fixed-function outline material is a
     * shim-path question, and anything that does not answer is asking for the interpolate form.</p>
     */
    default int overlayMode() {
        return 0;
    }

    default float[] overlayColor() {
        return new float[] {0.0f, 0.0f, 0.0f, 0.0f};
    }

    /**
     * The channels a draw may write, in {@code red, green, blue, alpha} order.
     *
     * <p>Vanilla turns alpha writing off for the surfaces it composes rather than draws - the main menu panorama and
     * its blur both do - and the framebuffer's alpha then stays at whatever the clear left. A draw that ignores the
     * mask writes alpha it was never meant to write, and every later {@code SRC_ALPHA} blend of that region reads it.
     * Measured on the main menu: masking alpha away left the copy's alpha at {@code ff}, ignoring the mask drove it
     * to {@code 00} over the seven blur layers, which made the blurred backdrop fully transparent.</p>
     */
    boolean[] colorMask();

    /** {@code glDepthMask}: whether depth writes are enabled. */
    void depthMask(boolean enabled);

    /**
     * The current vertex colour, which vanilla sets instead of passing a colour per vertex.
     *
     * <p>In a pipeline model this is per-draw data rather than pipeline state - it ends up in a push constant - but
     * it is set far more often than it is used, so it is tracked here and read when a draw happens.</p>
     */
    void color(float red, float green, float blue, float alpha);

    void blendFunc(int glSourceFactor, int glDestinationFactor);

    /**
     * The source and destination factors for RGB, as GL set them.
     *
     * <p>Read at draw time: blend factors are baked into a Vulkan pipeline, so they take part in the pipeline key
     * and have to travel with the draw rather than being read once per frame.</p>
     */
    int blendSource();

    int blendDestination();

    /**
     * The four separate factors, or {@code null} when the last call was the non-separate {@code blendFunc}.
     *
     * <p>Returning {@code null} rather than repeating the two shared factors keeps the distinction visible: the two
     * calls mean the same thing now, but only one of them says so explicitly, and a backend that later has to report
     * what the game actually asked for needs to be able to tell.</p>
     */
    int[] blendFactors();

    void blendFuncSeparate(int glSourceRgb, int glDestinationRgb, int glSourceAlpha, int glDestinationAlpha);

    /**
     * {@code glBlendColor}: the constant colour the {@code GL_CONSTANT_*} blend factors read.
     *
     * <p>Separate from the factors because GL keeps them separately: the factors are pipeline state, the constant is
     * a four-float value the shader-fixed blending reads at draw time. Vulkan makes it dynamic state for the same
     * reason - one value per draw, not one pipeline per colour.</p>
     */
    void blendColor(float red, float green, float blue, float alpha);

    /** {@code glBlendEquation}: how source and destination are combined. */
    int blendEquation();

    /** {@code glLogicOp}: the bitwise operation applied to the destination. */
    int logicOp();

    /** {@code glPolygonMode}'s face, {@code GL_FRONT}/{@code GL_BACK}/{@code GL_FRONT_AND_BACK}. */
    int polygonModeFace();

    /** {@code glPolygonMode}'s mode, {@code GL_POINT}/{@code GL_LINE}/{@code GL_FILL}. */
    int polygonModeMode();

    /** The four components {@link #blendColor(float, float, float, float)} last set. */
    float[] blendColor();

    void blendEquation(int glMode);

    void logicOp(int glOpcode);

    void lineWidth(float width);

    /** The current line width, which is what {@code glGetFloat(GL_LINE_WIDTH)} asks for. */
    default float lineWidth() {
        return 1.0F;
    }

    /**
     * How many matrices are on the current matrix stack, counting the one in effect.
     *
     * <p>GL counts it the same way: {@code GL_MODELVIEW_STACK_DEPTH} is 1 with nothing pushed, so a caller that
     * wants "how deep was I" can unwind its own pushes. IE's manual page rendering does exactly that.</p>
     */
    default int matrixStackDepth() {
        return 1;
    }

    void polygonMode(int glFace, int glMode);

    void polygonOffset(float factor, float units);

    /**
     * {@code glPolygonOffset}'s factor: the multiple of the depth slope the bias is.
     *
     * <p>ArsMagica2 offsets the polygons it draws so that they do not fight with the surface they lie on. Vulkan's
     * slope factor is the same number, read the other way round.</p>
     */
    float polygonOffsetFactor();

    /** {@code glPolygonOffset}'s units: the constant the bias is added to, in depth-buffer units. */
    float polygonOffsetUnits();

    void viewport(int x, int y, int width, int height);

    /**
     * {@code glScissor}: the rectangle everything is clipped to while {@link Capability#SCISSOR_TEST} is on.
     *
     * <p>Part of the draw's state rather than of the frame's, because Vulkan has scissor as dynamic state that a
     * draw picks up and vanilla sets it around individual widgets - the mod list changes it per entry to clip a
     * scrolling name.</p>
     *
     * <p>Coordinates arrive in GL's convention, with the origin at the bottom-left, because that is what the game
     * computed. A backend whose origin is elsewhere converts it.</p>
     */
    void scissor(int x, int y, int width, int height);

    /** The current scissor rectangle as {@code x, y, width, height} in GL's bottom-up coordinates. */
    int[] scissorBox();

    void clearColor(float red, float green, float blue, float alpha);

    void clearDepth(double depth);

    /**
     * {@code glClearStencil}: the value the next {@code glClear(GL_STENCIL_BUFFER_BIT)} writes.
     *
     * <p>Three mods in the pack set it (modularui, LibrarianLib, CoFH Core), and the draw stream used to hard-code
     * zero with a comment saying nothing changed it.</p>
     */
    void clearStencil(int value);

    /** Clears the buffers named by a GL clear mask. */
    void clear(int glMask);

    void matrixMode(int glMode);

    void loadIdentity();

    void pushMatrix();

    void popMatrix();

    /** {@code glMultMatrixf}: composes the given column-major matrix on the right. */
    void multiply(java.nio.FloatBuffer columnMajor16);

    /**
     * {@code glLoadMatrixf}: replaces the current matrix instead of multiplying into it.
     *
     * <p>Immersive Intelligence's mine renderers and modularui's matrix helper both do this: they compute a matrix
     * themselves and load it, rather than composing it from the stack's operations. Multiplying it in would apply
     * the caller's transform on top of whatever the stack already held, which is a different picture.</p>
     */
    void loadMatrix(java.nio.FloatBuffer columnMajor16);

    void ortho(double left, double right, double bottom, double top, double zNear, double zFar);

    /**
     * {@code glFrustum}: multiplies the current matrix by a perspective projection.
     *
     * <p>The perspective half of what {@link #ortho} does for the parallel case, and it belongs to the same family:
     * a caller that builds a projection of its own uses one of the two, and dropping one of them leaves that caller
     * drawing with whatever projection the stack already held. modularui's schema renderer uses this one.</p>
     *
     * <p>The near and far planes are the distances along the view axis, as GL documents them, and the result uses
     * GL's own z range of -1 to 1 - which is what the draw path expects and remaps for Vulkan.</p>
     */
    void frustum(double left, double right, double bottom, double top, double zNear, double zFar);

    void translate(double x, double y, double z);

    void rotate(float angleDegrees, float x, float y, float z);

    /** {@code glScalef}. */
    void scale(float x, float y, float z);

    /**
     * {@code glScaled}.
     *
     * <p>A separate overload rather than a cast, because vanilla uses this one where the scale can be small enough
     * that single precision would shift geometry: {@code GlStateManager.scale(double, double, double)} exists
     * precisely to reach {@code glScaled}.</p>
     */
    void scale(double x, double y, double z);

    /** Attributes have no per-call state to save in a pipeline model; recording the depth keeps mismatches loud. */
    /**
     * Saves the groups {@code glPushAttrib} named, for {@link #popAttributes()} to restore and the rest to leave alone.
     */
    void pushAttributes(int glMask);

    /**
     * The no-mask form, for {@code GlStateManager.pushAttrib()}, which is a fixed pair of groups rather than a mask a
     * caller chose: vanilla passes 8256, {@code GL_ENABLE_BIT | GL_LIGHTING_BIT}, and has always done so.
     */
    default void pushAttributes() {
        pushAttributes(8256);
    }

    void popAttributes();
}
