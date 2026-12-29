package net.minecraftforge.client.render.api;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.vertex.FrameViews;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Which {@link RenderApi} this session has, and the one it has when there is none.
 *
 * <p><b>Why a holder and not a static field on each backend.</b> A mod asks once, through the API's own entry point,
 * and the answer is the same object whoever it asks. The alternative - a mod reaching into a backend implementation for
 * its surface - would make every mod a per-backend mod, which is the thing this layer exists to avoid.</p>
 *
 * <p><b>The empty answer refuses by name.</b> A backend is allowed to offer no API. Returning null there would put a
 * null check in every call site and produce a {@code NullPointerException} with no clue in it; returning an object
 * that hands out inert stand-ins would produce a mod that loads, registers and draws nothing, with one log line
 * nobody reads as the only evidence. Every request for a backend is therefore refused with
 * {@link UnsupportedCapability#noBackend(String)}, which says what was asked for and that nothing is installed.
 * Reading the frame and filling in uniform values are not requests for a backend, and are answered rather than
 * refused.</p>
 */
public final class RenderApis {

    private static final Logger LOGGER = LogManager.getLogger("RenderApi");

    private static final RenderApi NONE = new Unavailable();

    private static volatile RenderApi installed;

    private RenderApis() {}

    /** The API for this session: the installed one, or the object that refuses. Never null. */
    public static RenderApi get() {
        RenderApi api = installed;
        return api != null ? api : NONE;
    }

    /**
     * Installs the selected backend's API.
     *
     * <p>Called by the backend once, after the device exists and before any mod's {@code preInit}. Installing a second
     * one replaces the first: a backend that failed and was replaced has to stop answering.</p>
     */
    public static void install(RenderApi api) {
        if (api == null) {
            throw new IllegalArgumentException("api must not be null: install nothing by passing nothing at all");
        }
        installed = api;
        LOGGER.info("Render API: '{}' offers {}", api.caps().backendId(), api.caps().groups());
    }

    /** Removes the installed API. The empty answer takes over again. */
    public static void uninstall() {
        installed = null;
    }

    /** Whether a backend is offering an API, as opposed to the refusing stand-in. */
    public static boolean isInstalled() {
        return installed != null;
    }

    /**
     * What a mod gets when the selected backend offers no API: an object that answers what it can and refuses
     * everything else.
     *
     * <p>Every method has to exist, because this is the same interface a real backend implements. The only behaviour
     * that matters is that a refusal is legible and lands where the mod is deciding what to do - at {@code preInit},
     * while it registers effects - rather than as a missing picture later. A mod that checks {@link Caps} first, which
     * is what the API asks of it, never meets this object at all.</p>
     */
    private static final class Unavailable implements RenderApi {

        @Override
        public Caps caps() {
            return Caps.none();
        }

        @Override
        public FrameView frameView() {
            // Reading the frame is not a request for a backend: the session has a frame number and a time whether or
            // not anything here can draw, and a mod that animates before it draws must not be told off for asking.
            return FrameViews.current();
        }

        @Override
        public Uniforms uniforms() {
            // Filling values is not a request for a backend either; a mod that fills one and then draws meets the
            // refusal at the draw, which names the effect that will not appear.
            return new InertUniforms();
        }

        @Override
        public Texture texture(TextureDesc desc) {
            throw refuse("creating a texture");
        }

        @Override
        public Texture importTexture(ResourceLocation location) {
            throw refuse("importing a vanilla texture");
        }

        @Override
        public Sampler sampler(SamplerDesc desc) {
            throw refuse("creating a sampler");
        }

        @Override
        public Target target(TargetDesc desc) {
            throw refuse("creating a target");
        }

        @Override
        public Program program(ProgramDesc desc) {
            throw refuse("creating a program");
        }

        @Override
        public Compute compute(ComputeDesc desc) {
            throw refuse("creating a compute program");
        }

        @Override
        public Mesh mesh(MeshDesc desc) {
            throw refuse("creating a mesh");
        }

        @Override
        public Storage storage(StorageDesc desc) {
            throw refuse("creating a storage buffer");
        }

        @Override
        public Pass pass(PassDesc desc) {
            throw refuse("creating a pass");
        }

        @Override
        public void captureScene(SceneSource source, Texture into) {
            throw refuse("capturing the frame");
        }

        @Override
        public void captureScene(Pass pass, SceneSource source, Texture into) {
            throw refuse("capturing the frame");
        }

        @Override
        public void draw(Pass pass, DrawCall call) {
            throw refuse("drawing");
        }

        @Override
        public void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands) {
            throw refuse("drawing indirectly");
        }

        @Override
        public void dispatch(Pass pass, Compute compute, DispatchSize groups) {
            throw refuse("dispatching");
        }

        @Override
        public void fullscreenPass(Pass pass, DrawCall call) {
            throw refuse("drawing a full-screen pass");
        }

        private static UnsupportedCapability refuse(String what) {
            return UnsupportedCapability.noBackend(what);
        }
    }

    /**
     * The uniform set handed out when nothing is installed: it accepts every write and sends none.
     *
     * <p>A fresh one per call, because the contract is one instance per draw. It exists so that filling values is
     * never what fails; the refusal names the draw instead.</p>
     */
    private static final class InertUniforms implements Uniforms {

        @Override
        public Uniforms texture(String name, Texture texture, Sampler sampler) {
            return this;
        }

        @Override
        public Uniforms mat4(String name, float[] value) {
            return this;
        }

        @Override
        public Uniforms vec4(String name, float x, float y, float z, float w) {
            return this;
        }

        @Override
        public Uniforms vec3(String name, float x, float y, float z) {
            return this;
        }

        @Override
        public Uniforms vec2(String name, float x, float y) {
            return this;
        }

        @Override
        public Uniforms f32(String name, float value) {
            return this;
        }

        @Override
        public Uniforms i32(String name, int value) {
            return this;
        }

        @Override
        public Uniforms clear() {
            return this;
        }
    }
}
