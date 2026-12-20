package net.minecraftforge.client.render.api;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a mod gets when no backend offers an API, which is the ordinary state of a vanilla-backend launch.
 *
 * <p><b>Why this is worth a test file.</b> Everything here is a failure path, and failure paths are where a mod meets
 * this API for real: the mod is written against {@code RenderApi}, runs on the game's own renderer, and has to fail
 * once, legibly, rather than null out somewhere unrelated or write a line per frame for as long as it is loaded.</p>
 *
 * <p><b>The other thing these tests pin.</b> The first ten lines a mod writes - a texture, a target, a program, a mesh,
 * a pass, a draw - have to be writable without asking any backend, and they are spelled out here as a mod would spell
 * them. A vocabulary that only compiles inside the renderer is not a vocabulary.</p>
 */
class RenderApisTest {

    private static final String VERTEX = "#version 120\nvoid main() { gl_Position = gl_Vertex; }\n";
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
    void theOrdinaryFirstTenLinesOfAModProduceObjectsRatherThanNulls() {
        RenderApi api = RenderApi.get();

        Texture texture = api.texture(TextureDesc.of(64, 64, TextureFormat.RGBA8_UNORM));
        Target target = api.target(TargetDesc.color(texture));
        Program program = api.program(program(VertexLayout.of(DefaultVertexFormats.POSITION)));
        Mesh mesh = api.mesh(new MeshDesc(VertexLayout.of(DefaultVertexFormats.POSITION), IndexType.NONE,
                Topology.TRIANGLES));
        Pass pass = api.pass(PassDesc.clearing(target, texture, 0F, 0F, 0F, 1F, null));
        Uniforms uniforms = api.uniforms().vec4("Tint", 1F, 0F, 0F, 1F);

        assertNotNull(pass, "a pass is the handle every draw needs, and handing out null would be a trap");
        assertNotNull(uniforms);
        assertDoesNotThrow(() -> api.draw(pass, DrawCall.of(program, uniforms, mesh)),
                "a draw on a machine that cannot draw is discarded, not thrown at the caller's frame loop");
        assertNotNull(api.sampler(SamplerDesc.NEAREST));
        assertNotNull(api.storage(new StorageDesc("Particles", 1024, Access.READ_WRITE)));
        assertNotNull(api.compute(new ComputeDesc("#version 430\nvoid main() {}\n")));
        assertNotNull(api.importTexture(new ResourceLocation("test", "textures/example.png")));
    }

    @Test
    void theObjectsHandedOutAreInertRatherThanBroken() {
        RenderApi api = RenderApi.get();
        Texture texture = api.texture(TextureDesc.of(16, 16, TextureFormat.R8_UNORM));
        Mesh mesh = api.mesh(new MeshDesc(VertexLayout.of(DefaultVertexFormats.POSITION), IndexType.U32,
                Topology.TRIANGLES));

        assertDoesNotThrow(() -> texture.upload(ByteBuffer.allocate(16), 0));
        assertDoesNotThrow(() -> texture.uploadRegion(ByteBuffer.allocate(1), 0, 0, 0, 1, 1));
        assertDoesNotThrow(() -> mesh.upload(ByteBuffer.allocate(48), ByteBuffer.allocate(12)));
        assertDoesNotThrow(texture::close);

        // Asking one what it is throws: nothing was created, so there is no description to give. This is the one
        // place the stand-in is not silent, and it is deliberate - a mod reading desc() is inspecting state it
        // believes exists, and a made-up description would be worse than a refusal.
        assertThrows(IllegalStateException.class, texture::desc);
    }

    @Test
    void readingTheFrameIsAnsweredRatherThanRefusedWhenNoBackendIsInstalled() {
        FrameView view = RenderApi.get().frameView();

        assertNotNull(view, "a mod that reads the frame - its number, its time, its camera - before it draws must"
                + " not meet a null, and must not be told off for asking");
        assertNotNull(view.viewport());
        assertDoesNotThrow(() -> RenderApi.get().frameView());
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

    /**
     * The rule that keeps a per-frame call site to one log line.
     *
     * <p>Tested on {@link ReportOnce} rather than through the logger: the behaviour is "say this kind once", which is
     * a predicate, and asserting it by counting log output would be testing Log4j's configuration instead.</p>
     */
    @Test
    void aKindOfRequestIsReportedOnceHoweverOftenItIsMade() {
        List<String> said = new ArrayList<>();
        ReportOnce reporter = new ReportOnce(said::add);

        assertTrue(reporter.say("drawing", "drawing needs the render API"));
        assertFalse(reporter.say("drawing", "drawing needs the render API"), "sixty frames is sixty identical lines");
        assertFalse(reporter.say("drawing", "a different message, same kind"));

        assertTrue(reporter.say("creating a mesh", "creating a mesh needs the render API"),
                "a different kind is a different report");
        assertEquals(2, said.size());
        assertEquals(2, reporter.kinds());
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
