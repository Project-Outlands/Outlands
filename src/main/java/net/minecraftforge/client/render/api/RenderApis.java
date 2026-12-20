package net.minecraftforge.client.render.api;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.vertex.FrameViews;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.ByteBuffer;

/**
 * Which {@link RenderApi} this session has, and the one it has when there is none.
 *
 * <p><b>Why a holder and not a static field on each backend.</b> A mod asks once, through the API's own entry point,
 * and the answer is the same object whoever it asks. The alternative - a mod reaching into a backend implementation for
 * its surface - would make every mod a per-backend mod, which is the thing this layer exists to avoid.</p>
 *
 * <p><b>The empty answer still answers.</b> A backend is allowed to offer no API. Returning null there would put a null
 * check in every call site and produce a {@code NullPointerException} with no clue in it; returning an object that
 * refuses by name produces a sentence that says which backend refused and what was needed. It reports <b>once per
 * kind of request</b>: a mod calling {@code draw} sixty times a second is one line in the log, not sixty a second.</p>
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
     * What a mod gets when the selected backend offers no API: a working object that refuses everything, once per kind
     * of request.
     *
     * <p>Every method has to exist, because this is the same interface a real backend implements - but the only
     * behaviour that matters is that each refusal is legible, and that the objects handed out are not null, so a mod
     * that ignores the refusal fails where it draws rather than where it created something.</p>
     */
    private static final class Unavailable implements RenderApi {

        /** The kinds of request already reported, so a per-frame call site produces one line rather than sixty a second. */
        private final ReportOnce reported = new ReportOnce(message -> LOGGER.warn(message));

        private void reportOnce(String what) {
            reported.say(what, what + " needs the render API, and the selected backend does not offer one:"
                    + " this request is being discarded, and further requests of this kind are silent");
        }

        private <T> T discard(String what, T object) {
            reportOnce(what);
            return object;
        }

        @Override
        public Caps caps() {
            return Caps.none();
        }

        @Override
        public FrameView frameView() {
            // Silent, like uniforms(): reading the frame is not a request for a backend, and what it answers with is
            // still true - the session's frame number and time, and no camera, because nothing here draws a world
            // through this API.
            return FrameViews.current();
        }

        @Override
        public Texture texture(TextureDesc desc) {
            return discard("creating a texture", Inert.TEXTURE);
        }

        @Override
        public Texture importTexture(ResourceLocation location) {
            return discard("importing a vanilla texture", Inert.TEXTURE);
        }

        @Override
        public Sampler sampler(SamplerDesc desc) {
            return discard("creating a sampler", Inert.SAMPLER);
        }

        @Override
        public Target target(TargetDesc desc) {
            return discard("creating a target", Inert.TARGET);
        }

        @Override
        public Program program(ProgramDesc desc) {
            return discard("creating a program", Inert.PROGRAM);
        }

        @Override
        public Compute compute(ComputeDesc desc) {
            return discard("creating a compute program", Inert.COMPUTE);
        }

        @Override
        public Mesh mesh(MeshDesc desc) {
            return discard("creating a mesh", Inert.MESH);
        }

        @Override
        public Storage storage(StorageDesc desc) {
            return discard("creating a storage buffer", Inert.STORAGE);
        }

        @Override
        public Pass pass(PassDesc desc) {
            return discard("creating a pass", Inert.PASS);
        }

        @Override
        public Uniforms uniforms() {
            // Silent: filling values is not a request for a backend. A mod that fills one and draws gets the report
            // from the draw, which is the line that explains the effect that will not appear.
            return Inert.UNIFORMS;
        }

        @Override
        public void captureScene(SceneSource source, Texture into) {
            reportOnce("capturing the frame");
        }

        @Override
        public void captureScene(Pass pass, SceneSource source, Texture into) {
            reportOnce("capturing the frame");
        }

        @Override
        public void draw(Pass pass, DrawCall call) {
            reportOnce("drawing");
        }

        @Override
        public void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands) {
            reportOnce("drawing indirectly");
        }

        @Override
        public void dispatch(Pass pass, Compute compute, DispatchSize groups) {
            reportOnce("dispatching");
        }

        @Override
        public void fullscreenPass(Pass pass, DrawCall call) {
            reportOnce("drawing a full-screen pass");
        }
    }

    /**
     * The objects handed out when nothing is installed: every interface this API defines, implemented by doing nothing.
     *
     * <p>One class per interface rather than one class for all of them, because their {@code desc()} methods return
     * different types and Java has no way to implement that twice; what they share is that none may be null and none
     * may throw from a method that was not a request for a backend.</p>
     */
    private static final class Inert {

        private static final String WHY = "the selected render backend offers no render API, so this object is a stand-in";

        static final Texture TEXTURE = new Texture() {
            @Override
            public TextureDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void upload(ByteBuffer pixels, int level) {}

            @Override
            public void uploadRegion(ByteBuffer pixels, int level, int x, int y, int width, int height) {}

            @Override
            public void close() {}
        };

        static final Sampler SAMPLER = new Sampler() {
            @Override
            public SamplerDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void close() {}
        };

        static final Target TARGET = new Target() {
            @Override
            public TargetDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void close() {}
        };

        static final Program PROGRAM = new Program() {
            @Override
            public ProgramDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void close() {}
        };

        static final Compute COMPUTE = new Compute() {
            @Override
            public ComputeDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void close() {}
        };

        static final Mesh MESH = new Mesh() {
            @Override
            public MeshDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void upload(ByteBuffer vertices, ByteBuffer indices) {}

            @Override
            public void close() {}
        };

        static final Storage STORAGE = new Storage() {
            @Override
            public StorageDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void write(ByteBuffer data) {}

            @Override
            public void close() {}
        };

        static final Pass PASS = new Pass() {
            @Override
            public PassDesc desc() {
                throw new IllegalStateException(WHY);
            }

            @Override
            public void close() {}
        };

        static final Uniforms UNIFORMS = new Uniforms() {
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
        };

        private Inert() {}
    }
}
