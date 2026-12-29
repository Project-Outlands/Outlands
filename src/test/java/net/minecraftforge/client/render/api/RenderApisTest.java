package net.minecraftforge.client.render.api;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a mod gets when no backend offers an API, which is the ordinary state of a launch on a backend that has none.
 *
 * <p><b>Why this is worth a test file.</b> Everything here is a failure path, and failure paths are where a mod meets
 * this API for real: the mod is written against {@code RenderApi}, runs on a renderer that offers nothing, and has to
 * be told so by name, at the moment it decides what to register - rather than load, register and draw
 * nothing while a single log line goes unread.</p>
 *
 * <p><b>The other thing these tests pin.</b> The first ten lines a mod writes - a texture, a target, a program, a mesh,
 * a pass, a draw - have to compile against this vocabulary without a backend, and every one of them has to name what
 * it needed. A vocabulary that only compiles inside the renderer is not a vocabulary; a refusal that only shows up as
 * a missing picture is not a refusal.</p>
 */
class RenderApisTest {

    private static final String VERTEX = "#version 120\nvoid main() { gl_Position = vec4(0.0); }\n";
    private static final String FRAGMENT = "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n";

    @AfterEach
    void tearDown() {
        RenderApis.uninstall();
    }

    @Test
    void theApiIsNeverNullAndClaimsNothingWhenNoBackendIsInstalled() {
        RenderApi api = RenderApi.get();

        assertNotNull(api, "a mod must not have to null-check the entry point");
        assertEquals(UnsupportedCapability.NO_BACKEND, api.caps().backendId());
        assertTrue(api.caps().groups().isEmpty(), "no backend means no capabilities, not optimistic ones");
        assertFalse(RenderApis.isInstalled());
    }

    @Test
    void everyRequestForABackendIsRefusedByName() {
        RenderApi api = RenderApi.get();
        TextureDesc desc = TextureDesc.of(64, 64, TextureFormat.RGBA8_UNORM);
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION);

        assertRefused("creating a texture", () -> api.texture(desc));
        assertRefused("importing a vanilla texture",
                () -> api.importTexture(new ResourceLocation("test", "textures/example.png")));
        assertRefused("creating a sampler", () -> api.sampler(SamplerDesc.NEAREST));
        assertRefused("creating a target", () -> api.target(null));
        assertRefused("creating a program", () -> api.program(program(layout)));
        assertRefused("creating a compute program", () -> api.compute(new ComputeDesc("#version 430\nvoid main() {}\n")));
        assertRefused("creating a mesh",
                () -> api.mesh(new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES)));
        assertRefused("creating a storage buffer", () -> api.storage(new StorageDesc("Particles", 1024, Access.READ_WRITE)));
        assertRefused("creating a pass", () -> api.pass(PassDesc.current()));
        assertRefused("capturing the frame", () -> api.captureScene(SceneSource.COLOR, null));
        assertRefused("capturing the frame", () -> api.captureScene(null, SceneSource.COLOR, null));
        assertRefused("drawing", () -> api.draw(null, null));
        assertRefused("drawing indirectly", () -> api.drawIndirect(null, null, null));
        assertRefused("dispatching", () -> api.dispatch(null, null, new DispatchSize(1, 1, 1)));
        assertRefused("drawing a full-screen pass", () -> api.fullscreenPass(null, null));
    }

    @Test
    void theBuiltInItemEffectIsRefusedWithItsCapabilityGroup() {
        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class, () -> RenderApi.get().itemRender());

        assertEquals(CapabilityGroup.ITEM_EFFECT, refusal.capability(),
                "the effect is a capability, so the refusal names it rather than answering false");
        assertEquals(UnsupportedCapability.NO_BACKEND, refusal.backendId());
    }

    @Test
    void readingTheFrameAndFillingValuesAreAnsweredRatherThanRefused() {
        RenderApi api = RenderApi.get();

        FrameView view = api.frameView();
        assertNotNull(view, "a mod that reads the frame - its number, its time, its camera - before it draws must"
                + " not meet a null, and must not be told off for asking");
        assertNotNull(view.viewport());

        Uniforms first = api.uniforms();
        Uniforms second = api.uniforms();
        assertNotNull(first);
        assertNotSame(first, second, "the contract is one uniform set per draw, so two calls are two sets");
        assertSame(first, assertDoesNotThrow(() -> first.vec4("Tint", 1F, 0F, 0F, 1F)),
                "filling values is not a request for a backend; the refusal names the draw instead");
    }

    @Test
    void installingABackendReplacesTheStandInAndUninstallingRestoresIt() {
        RenderApi real = new FakeApi("vulkan");
        RenderApi standIn = RenderApi.get();

        RenderApis.install(real);
        assertTrue(RenderApis.isInstalled());
        assertSame(real, RenderApi.get());

        RenderApis.uninstall();
        assertSame(standIn, RenderApi.get(), "the stand-in is one object, so a mod's field cannot go stale");
    }

    @Test
    void installingNothingIsRejectedRatherThanSilentlyIgnored() {
        assertThrows(IllegalArgumentException.class, () -> RenderApis.install(null));
    }

    private static void assertRefused(String what, Runnable request) {
        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class, request::run,
                what + " must be refused, not handed an inert object");

        assertEquals(UnsupportedCapability.NO_BACKEND, refusal.backendId());
        assertNull(refusal.capability(), "nothing is installed, so there is no capability to name");
        assertTrue(refusal.getMessage().contains(what), "the message has to say what was asked for: "
                + refusal.getMessage());
    }

    static ProgramDesc program(VertexLayout layout) {
        Map<Stage, String> sources = new EnumMap<>(Stage.class);
        sources.put(Stage.VERTEX, VERTEX);
        sources.put(Stage.FRAGMENT, FRAGMENT);
        return new ProgramDesc(sources, layout);
    }

    /** A minimal API so the holder's install/replace rules can be tested without a device. */
    private static final class FakeApi implements RenderApi {

        private final Caps caps;

        FakeApi(String backendId) {
            this.caps = Caps.of(backendId, Set.of(CapabilityGroup.CORE), 1, 16384, 0);
        }

        @Override
        public Caps caps() {
            return caps;
        }

        @Override
        public FrameView frameView() {
            throw new AssertionError("not used");
        }

        @Override
        public Texture texture(TextureDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Texture importTexture(ResourceLocation location) {
            throw new AssertionError("not used");
        }

        @Override
        public Sampler sampler(SamplerDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Target target(TargetDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Program program(ProgramDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Compute compute(ComputeDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Mesh mesh(MeshDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Storage storage(StorageDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Pass pass(PassDesc desc) {
            throw new AssertionError("not used");
        }

        @Override
        public Uniforms uniforms() {
            throw new AssertionError("not used");
        }

        @Override
        public void captureScene(SceneSource source, Texture into) {
            throw new AssertionError("not used");
        }

        @Override
        public void captureScene(Pass pass, SceneSource source, Texture into) {
            throw new AssertionError("not used");
        }

        @Override
        public void draw(Pass pass, DrawCall call) {
            throw new AssertionError("not used");
        }

        @Override
        public void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands) {
            throw new AssertionError("not used");
        }

        @Override
        public void dispatch(Pass pass, Compute compute, DispatchSize groups) {
            throw new AssertionError("not used");
        }

        @Override
        public void fullscreenPass(Pass pass, DrawCall call) {
            throw new AssertionError("not used");
        }
    }
}
