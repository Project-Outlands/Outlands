package net.minecraftforge.client.render.state.backend;

import net.minecraftforge.client.render.RenderBackendSelection;

import org.jspecify.annotations.Nullable;

/** Supplies the frame-state backend for a renderer that is not OpenGL. */
public final class FrameStates {

    private static final FrameStateVk VK = new FrameStateVk();
    private static final ImmediateMode IMMEDIATE = new ImmediateMode();
    private static final ClientArrays CLIENT_ARRAYS = new ClientArrays();

    private FrameStates() {}

    /**
     * The backend for the active renderer, or {@code null} when the vanilla GL code path applies.
     */
    public static @Nullable FrameState forNonGl() {
        return RenderBackendSelection.glPath() ? null : VK;
    }

    /**
     * Answers a {@code glGetFloatv} on the active backend, or returns {@code false} when the vanilla GL path applies.
     *
     * <p>Kept here rather than inlined into {@code GlStateManager} because the answer depends on which value was
     * asked for: the seam in the patched vanilla file stays one line, and the knowledge of what this backend can
     * report stays with the backend.</p>
     */
    public static boolean getFloat(int glPname, java.nio.FloatBuffer out) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        state.readMatrix(glPname, out);
        return true;
    }

    /**
     * Answers {@code glFogi} on the active backend, or returns {@code false} when the vanilla GL path applies.
     *
     * <p>The pname dispatch lives here rather than in the patched vanilla file: {@code glFogi} is one entry point
     * that sets several different values, and which one it sets is exactly the kind of question this class exists to
     * answer for the non-GL path.</p>
     */
    public static boolean fog(int glPname, int param) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        if (glPname == 2917) {   // GL_FOG_MODE
            state.fogMode(param);
            return true;
        }
        if (glPname == 34138) {  // GL_FOG_DISTANCE_MODE_NV
            // Mods reach this through GlStateManager.glFogi, and it used to throw: a mod asking for radial fog
            // would have crashed the frame instead of getting fog that measures the wrong distance. Immersive
            // Engineering asks exactly here while its "flashed" effect is on.
            state.fogDistanceMode(param);
            return true;
        }
        throw unimplemented("fog (glFogi " + glPname + ")",
                "GL_FOG_MODE or GL_FOG_DISTANCE_MODE_NV, the integer fog values the game and its mods set");
    }

    /**
     * Answers {@code glFog} on the active backend, or returns {@code false} when the vanilla GL path applies.
     */
    public static boolean fog(int glPname, java.nio.FloatBuffer param) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        state.fog(glPname, param);
        return true;
    }

    /**
     * Answers {@code OpenGlHelper.glBlendFunc} on the active backend, or returns {@code false} when the vanilla GL path
     * applies.
     *
     * <p>The same state {@code GlStateManager.tryBlendFuncSeparate} sets, reached through a second entry point because
     * Forge's own HUD code calls {@code OpenGlHelper} directly. Two entry points for one piece of state is worth
     * keeping, since the backend records blend factors per draw and does not care which name the game used.</p>
     */
    public static boolean blendFuncSeparate(int sourceRgb, int destinationRgb, int sourceAlpha, int destinationAlpha) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        state.blendFuncSeparate(sourceRgb, destinationRgb, sourceAlpha, destinationAlpha);
        return true;
    }

    /**
     * Records one render layer of the world's terrain, at the point in the frame the game asked for it.
     *
     * <p>Called from the patched {@code RenderGlobal.renderBlockLayer}, which is the one place that has the layer, the
     * camera matrix and the order vanilla draws them in at once. On the GL path it returns {@code false} and the
     * caller runs vanilla's own draw.</p>
     *
     * <p>The matrix is composed here rather than taken from a draw because nothing was drawn: on this backend the chunk
     * meshes were captured when they finished building (they never reached a GL buffer), so the layer's draw has to be
     * issued from the frame's sequence instead of from a recorded draw call.</p>
     *
     * @return whether the layer was recorded, i.e. whether the backend is drawing terrain
     */
    public static boolean recordTerrainLayer(int layer) {
        return recordTerrainLayer(layer, 0.0, 0.0, 0.0);
    }

    /** One visible-chunk list per render layer, indexed by the layer's ordinal. */
    private static final it.unimi.dsi.fastutil.longs.LongArrayList[] LAYER_CHUNK_LISTS =
            new it.unimi.dsi.fastutil.longs.LongArrayList[net.minecraft.util.BlockRenderLayer.values().length];
    private static int nextLayerListIdx = 0;

    static {
        for (int i = 0; i < LAYER_CHUNK_LISTS.length; i++) {
            LAYER_CHUNK_LISTS[i] = new it.unimi.dsi.fastutil.longs.LongArrayList(4096);
        }
    }

    /**
     * The visible-chunk list belonging to a render layer.
     *
     * <p>Keyed by the layer's ordinal, which is what the terrain layer and the chunk classification both use, so the
     * three cannot disagree about how many layers there are.</p>
     */
    public static it.unimi.dsi.fastutil.longs.LongArrayList beginLayerChunkList(int layer) {
        it.unimi.dsi.fastutil.longs.LongArrayList list = layerList(layer);
        if (list == null) {
            return beginLayerChunkList();
        }
        list.clear();
        return list;
    }

    /**
     * A scratch list for a caller that does not name a layer.
     *
     * <p>Rotates through the per-layer lists because a single shared one would be cleared by the next call while the
     * previous caller still held it. Callers that know their layer should use {@link #beginLayerChunkList(int)}.</p>
     */
    public static it.unimi.dsi.fastutil.longs.LongArrayList beginLayerChunkList() {
        it.unimi.dsi.fastutil.longs.LongArrayList list = LAYER_CHUNK_LISTS[nextLayerListIdx];
        nextLayerListIdx = (nextLayerListIdx + 1) % LAYER_CHUNK_LISTS.length;
        list.clear();
        return list;
    }

    public static it.unimi.dsi.fastutil.longs.LongArrayList[] getLayerChunkLists() {
        return LAYER_CHUNK_LISTS;
    }

    public static it.unimi.dsi.fastutil.longs.LongArrayList getLayerChunkList(int layer) {
        return layerList(layer);
    }

    private static it.unimi.dsi.fastutil.longs.LongArrayList layerList(int layer) {
        return layer >= 0 && layer < LAYER_CHUNK_LISTS.length ? LAYER_CHUNK_LISTS[layer] : null;
    }

    public static void clearLayerChunkLists() {
        for (int l = 0; l < LAYER_CHUNK_LISTS.length; l++) {
            LAYER_CHUNK_LISTS[l].clear();
        }
    }

    /**
     * Records one terrain render layer with the camera viewpoint offset in world space.
     *
     * <p>Vanilla's modelview matrix during chunk rendering only carries camera rotation and eye height; the chunk
     * origins are translated relative to the viewpoint per-chunk ({@code blockpos - viewEntity}). Translating the
     * camera matrix by {@code (-viewX, -viewY, -viewZ)} puts the camera in world space so that chunk origins in
     * world coordinates align with the camera and view frustum.</p>
     */
    public static boolean recordTerrainLayer(int layer, double viewX, double viewY, double viewZ) {
        return recordTerrainLayer(layer, viewX, viewY, viewZ, null);
    }

    private static final org.joml.Matrix4f SCRATCH_VIEW = new org.joml.Matrix4f();
    private static final org.joml.Matrix4f SCRATCH_MVP = new org.joml.Matrix4f();

    public static boolean recordTerrainLayer(int layer, double viewX, double viewY, double viewZ,
                                             it.unimi.dsi.fastutil.longs.LongArrayList visibleChunks) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        // The world camera of this frame, for the render API. This is the one place that has the game's model-view,
        // the game's projection and the viewpoint together, and it is the projection the terrain itself is about to
        // be drawn with - which is the one a mod's world geometry has to depth-test against. The first layer of the
        // frame is the frame's camera; the entity-outline pass and a mod's second view come later and are not.
        net.minecraftforge.client.render.vertex.FrameViews.camera(viewX, viewY, viewZ, state.modelView(),
                state.projection());
        SCRATCH_VIEW.set(state.modelView()).translate((float) -viewX, (float) -viewY, (float) -viewZ);
        SCRATCH_MVP.set(state.projection()).mul(SCRATCH_VIEW);
        float[] values = new float[16];
        SCRATCH_MVP.get(values);
        boolean fogEnabled = state.isEnabled(Capability.FOG);
        // The radial bit rides in the fog mode's high 16 bits: the terrain operation carries five fog values and a
        // sixth field would have changed a record that the whole layer path shares, for one bit.
        int fogMode = fogEnabled ? state.fogMode() | (state.radialFog() ? 0x10000 : 0) : 0;
        float[] fogColor = state.fogColor();
        // The alpha test is part of the state vanilla had set when it asked for this layer, and it is not derivable
        // from the layer: the terrain passes run with the reference at 0.5, which is what keeps a mip level's blend
        // with a transparent texel out of the frame. Reading it here is also what makes a mod that changes the
        // reference mid-frame get the test it actually asked for.
        return net.minecraftforge.client.render.vertex.FrameDraws.recordTerrainLayer(
                layer, values, viewX, viewY, viewZ,
                fogMode, state.fogStart(), state.fogEnd(), state.fogDensity(), fogColor, visibleChunks,
                state.alphaTestEnabled(), state.alphaReference(), state.alphaComparison(),
                // The whole draw state, but only when a program is bound: that is what a mod does before calling
                // renderBlockLayer to draw a world effect with its own shader (OpenBlocks' sky block), and a snapshot
                // is the only way the replay can know its samplers, its block and its blend mode.
                net.minecraftforge.client.render.shader.GlShaders.currentProgram() == 0
                        ? null
                        : net.minecraftforge.client.render.vertex.DrawState.current().snapshot());
    }

    public static void texEnv(int target, int parameterName, java.nio.FloatBuffer parameters) {
        FrameState state = forNonGl();
        if (state != null) {
            state.texEnv(target, parameterName, parameters);
        }
    }

    public static void texEnvi(int target, int parameterName, int parameter) {
        FrameState state = forNonGl();
        if (state != null) {
            state.texEnvi(target, parameterName, parameter);
        }
    }

    /**
     * The texture-coordinate-generation calls, which Betweenlands' sky rift uses.
     *
     * <p>GL composes the generated coordinate per vertex from state - a plane for the linear modes, the eye position
     * and normal for the spherical ones - so it is computed where the vertices are, not here. These record the state;
     * {@link FrameState#texGenST} applies it.</p>
     */
    public static void texGenMode(int glCoord, int mode) {
        FrameState state = forNonGl();
        if (state != null) {
            state.texGenMode(glCoord, mode);
        }
    }

    public static void texGenPlane(int glCoord, int pname, java.nio.FloatBuffer plane) {
        FrameState state = forNonGl();
        if (state != null) {
            state.texGenPlane(glCoord, pname, plane);
        }
    }



    /**
     * Whether a GL call describing how vertex data is fed is this backend's to ignore.
     *
     * <p>Three groups sit under this: the client-memory attribute pointers ({@code glVertexPointer},
     * {@code glColorPointer}, {@code glTexCoordPointer}, {@code glNormalPointer}), the
     * {@code glEnableClientState}/{@code glDisableClientState} pair and {@code glClientActiveTexture} that choose
     * which arrays and which unit they apply to, and {@code glBindBuffer}'s global binding. All of them describe the
     * layout of whatever buffer is bound, one attribute at a time, and the draw then reads that description.</p>
     *
     * <p>On this backend none of that exists as state: vanilla's own {@code VertexBuffer} already carries its
     * {@code VertexFormat}, the vertex buffer backend builds the pipeline's input from it, and every draw names the
     * buffer it reads. So these calls have nothing left to say here.</p>
     *
     * <p>They are answered rather than left to throw because vanilla calls them around every buffer it draws - the
     * chunk VBOs in {@code VboRenderList}, the sky and star VBOs in {@code RenderGlobal}, and the per-element setup
     * {@code Tessellator.draw} runs in {@code ForgeHooksClient.preDraw}. A reader who finds them missing will assume
     * they were forgotten, which is why this method exists and says so. Leaving them unguarded is not an option: raw
     * LWJGL with no GL context does not throw, it kills the process - which is how this was found, in
     * {@code glClientActiveTexture} on the first frame that drew clouds.</p>
     */
    public static boolean ignoresVertexInputState() {
        return forNonGl() != null;
    }

    /**
     * Answers {@code OpenGlHelper.setLightmapTextureCoords}: the constant light a draw without a lightmap attribute
     * gets.
     *
     * <p>Vanilla sets it per entity and per item, so it is state that travel with the draw rather than a per-frame
     * value - which is why it is recorded into {@link FrameState} and read when the draw is captured, exactly as the
     * matrix is.</p>
     *
     * @return whether the backend took it, i.e. whether the vanilla GL path should be skipped
     */
    public static boolean lightmapTexture(int texture) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        state.lightmapTexture(texture);
        return true;
    }

    public static boolean lightmap(float u, float v) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        state.lightmap(u, v);
        return true;
    }

    /**
     * Answers {@code glLight}: a light's ambient colour, diffuse colour and position reach the lighting model.
     *
     * <p>Everything else on a light is reported once and left alone - specular needs a material specular the model
     * does not carry (GL's default is black, so the term is zero for every draw the game makes), and spot/attenuation
     * parameters would need terms the shader does not have.</p>
     */
    public static boolean glLight(int light, int pname, java.nio.FloatBuffer params) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        switch (pname) {
            case 4608, 4609, 4611 -> state.glLight(light, pname, params);   // GL_AMBIENT, GL_DIFFUSE, GL_POSITION
            default -> reportSkippedOnce("fixed-function lighting (glLight " + pname + ")",
                    "only a light's ambient colour, diffuse colour and position are modelled; a spot light or"
                            + " attenuation would need terms the shader does not have");
        }
        return true;
    }

    /**
     * Answers {@code glLightModel}: the model ambient is modelled, everything else is reported once.
     *
     * <p>{@code GL_LIGHT_MODEL_TWO_SIDE} is the one that would otherwise be silently wrong: it lights back faces with
     * the reverse normal, which needs a second normal per vertex. Vanilla never sets it.</p>
     */
    public static boolean glLightModel(int pname, java.nio.FloatBuffer params) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        if (pname == 2899) {    // GL_LIGHT_MODEL_AMBIENT
            state.lightModelAmbient(params);
        } else {
            reportSkippedOnce("fixed-function lighting (glLightModel " + pname + ")",
                    "only the model ambient is modelled; two-sided lighting would need a second normal per vertex");
        }
        return true;
    }

    /**
     * Answers {@code glColorMaterial}: the mode decides which material components the vertex colour stands in for.
     *
     * <p>All five modes are acted on now - see {@code LightingModel.shadeFactor}, which carries each one as a pair of
     * terms instead of a single factor. Vanilla uses two of them: {@code RenderHelper} sets
     * {@code GL_AMBIENT_AND_DIFFUSE} for items and entities, and {@code EntityRenderer.setupFog} sets
     * {@code GL_AMBIENT} for the world pass.</p>
     */
    public static boolean colorMaterial(int face, int mode) {
        FrameState state = forNonGl();
        if (state == null) {
            return false;
        }
        state.colorMaterial(face, mode);
        return true;
    }

    /**
     * Whether a {@code glTexEnv} call has been recorded and the real one should be skipped.
     *
     * <p><b>What is modelled.</b> The environment is recorded per unit (mode, combine function, sources, operands and
     * the constant colour), and the two shapes that occur are honoured: {@code GL_MODULATE}, which is what the
     * fragment shader always does, and the {@code COMBINE + REPLACE} / {@code COMBINE + INTERPOLATE} pairs that make an
     * outline overlay - see {@code FrameStateVk.updateOverlayColor}.</p>
     *
     * <p><b>What is measured, not assumed.</b> Every {@code glTexEnv} call site in the pack was read: three mods use
     * it, two of them set {@code GL_MODULATE} (ModernSplash's splash, mcjtylib's font), and subpocket's GUI sets the
     * combine pair above. Anything else would be drawn as modulate, which is what this line says.</p>
     */
    public static boolean skipTextureEnv(String operation) {
        if (forNonGl() == null) {
            return false;
        }
        reportSkippedOnce("the texture environment (" + operation + ")",
                "modulate and the combine/replace pairs that make an overlay are modelled; any other combine setup"
                        + " is sampled as texture times colour");
        return true;
    }

    /**
     * Reports a fixed-function or immediate-mode operation this backend does not implement yet.
     *
     * <p>Always throws. It exists so the guards read as "this is a known gap with a name" rather than as a silent
     * no-op, and so the message says what would be needed. Calling it is a programming error in the guard, not
     * something a caller can catch and continue from.</p>
     */
    public static UnsupportedOperationException unimplemented(String operation, String needs) {
        return new UnsupportedOperationException("the Vulkan backend does not implement " + operation + " yet. "
                + "Needed: " + needs + ". Vanilla's own use of it is small and enumerated in"
                + " docs/vulkan-backend-plan.md 8.4.1, but the fixed-function and immediate-mode groups are a"
                + " shader-variant and vertex-accumulation problem, not a translation.");
    }

    private static final java.util.Set<String> REPORTED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Records, once per operation, that an operation was skipped.
     *
     * <p>For operations whose absence changes how the game looks but not whether it runs. Reported once because a
     * per-frame line would be unreadable, and recorded because an omitted effect with no trace is indistinguishable
     * from a bug. Everything that changes whether the game runs correctly throws instead - see
     * {@link #unimplemented}.</p>
     *
     * <p><b>Once per operation, not once per process.</b> A single latch used to guard all of them, which made the
     * first skip in a session the only one ever logged and hid every later one - including the ones a reader would
     * most want, since the first is usually a detail and the last is usually the large missing effect. There are only
     * a handful of these operations, so the set stays small.</p>
     */
    public static void reportSkippedOnce(String operation, String consequence) {
        if (REPORTED.add(operation)) {
            org.apache.logging.log4j.LogManager.getLogger("Outlands|render").warn(
                    "Skipping {}: the Vulkan backend does not implement it yet, so {}. This is reported once.",
                    operation, consequence);
        }
    }

    /**
     * Reports something worth knowing once, where {@link #reportSkippedOnce} would state it wrongly.
     *
     * <p>The two differ in what they mean: a skip is a call this backend could not answer, while a notice is a choice
     * it made - falling back to its own culling, or drawing a layer that holds nothing. Both are said once, because
     * both are properties of the frame's shape rather than of a single frame.</p>
     */
    public static void noticeOnce(String operation, String detail) {
        if (REPORTED.add(operation)) {
            org.apache.logging.log4j.LogManager.getLogger("Outlands|render").info("{}: {}", operation, detail);
        }
    }

    /**
     * The immediate-mode accumulator.
     *
     * <p>Always available; callers are the {@code glBegin}/{@code glEnd} guards, which only reach it when the GL path
     * does not apply.</p>
     */
    public static ImmediateMode immediate() {
        return IMMEDIATE;
    }

    /** Test support: puts the shared frame state back to GL's defaults. */
    public static void resetForTests() {
        VK.resetForTests();
        CLIENT_ARRAYS.reset();
    }

    /** The fixed-function client-array state, which {@code glDrawArrays} assembles from. */
    public static ClientArrays clientArrays() {
        return CLIENT_ARRAYS;
    }

    /** The Vulkan instance, for diagnostics and tests. {@code null} when the GL path is active. */
    public static @Nullable FrameState instance() {
        return forNonGl();
    }
}
