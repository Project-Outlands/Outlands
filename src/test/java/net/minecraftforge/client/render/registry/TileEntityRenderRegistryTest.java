package net.minecraftforge.client.render.registry;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static net.minecraftforge.client.render.registry.RegistryViews.frameWithCamera;
import static net.minecraftforge.client.render.registry.RegistryViews.worldView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TileEntityRenderRegistryTest {

    @BeforeEach
    void setUp() {
        RenderApis.uninstall();
        TileEntityRenderRegistry.clearForTests();
    }

    @AfterEach
    void tearDown() {
        RenderApis.uninstall();
        TileEntityRenderRegistry.clearForTests();
    }

    @Test
    void lookupFollowsSuperclassesAndAMoreSpecificRegistrationOverridesThem() {
        installApi(frameWithCamera());
        AtomicInteger baseCalls = new AtomicInteger();
        AtomicInteger subclassCalls = new AtomicInteger();
        TileEntityRenderRegistry.register(BaseTile.class, true, (context, tile) -> baseCalls.incrementAndGet());

        assertTrue(TileEntityRenderRegistry.hasRenderer(SubTile.class));
        assertTrue(TileEntityRenderRegistry.isGlobalRenderer(SubTile.class));

        TileEntityRenderRegistry.register(SubTile.class, false, (context, tile) -> subclassCalls.incrementAndGet());

        assertTrue(TileEntityRenderRegistry.hasRenderer(SubTile.class));
        assertFalse(TileEntityRenderRegistry.isGlobalRenderer(SubTile.class));
        assertThrows(IllegalArgumentException.class,
                () -> TileEntityRenderRegistry.register(SubTile.class, (context, tile) -> {}));
    }

    @Test
    void registrationIsRefusedByNameWhenNoApiIsInstalled() {
        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class,
                () -> TileEntityRenderRegistry.register(BaseTile.class, (context, tile) -> {
                    throw new AssertionError("an API renderer must not run when no API is installed");
                }));

        assertEquals(UnsupportedCapability.NO_BACKEND, refusal.backendId());
        assertFalse(TileEntityRenderRegistry.hasRenderer(BaseTile.class));
        assertFalse(TileEntityRenderRegistry.isGlobalRenderer(BaseTile.class));
        assertFalse(TileEntityRenderRegistry.render(worldView(), new BaseTile(), 0, 0, 0, 0, -1, 1, 0));
    }

    @Test
    void registrationIsRefusedWhenTheInstalledApiCannotDraw() {
        installApi(frameWithCamera(), Caps.none());

        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class,
                () -> TileEntityRenderRegistry.register(BaseTile.class, (context, tile) -> {}));

        assertEquals(CapabilityGroup.CORE, refusal.capability());
        assertEquals(UnsupportedCapability.NO_BACKEND, refusal.backendId(),
                "an empty declaration is the no-backend answer, whatever installed it");
    }

    @Test
    void anInvalidatedTileEntityIsNotDispatched() {
        installApi(frameWithCamera());
        AtomicInteger calls = new AtomicInteger();
        TileEntityRenderRegistry.register(BaseTile.class, (context, tile) -> calls.incrementAndGet());
        BaseTile tile = new BaseTile();
        tile.setPos(new BlockPos(0, 0, 0));

        assertTrue(TileEntityRenderRegistry.render(worldView(), tile, 0, 0, 0, 0, -1, 1, 0));

        tile.invalidate();
        assertFalse(TileEntityRenderRegistry.render(worldView(), tile, 0, 0, 0, 0, -1, 1, 0),
                "the legacy dispatcher does not draw an invalidated tile entity, and neither does this");
        assertEquals(1, calls.get());
    }

    @Test
    void tilePreflightRunsOnlyForWorldAndMayLeaveOrConsumeTheLegacyDraw() {
        installApi(frameWithCamera());
        BaseTile tile = new BaseTile();
        AtomicReference<RenderDecision> choice = new AtomicReference<>(RenderDecision.PASS);
        AtomicInteger selections = new AtomicInteger();
        TileEntityRenderRegistry.register(BaseTile.class, new ApiTileEntityRenderer<BaseTile>() {
            @Override
            public RenderDecision select(TileEntityRenderContext context, BaseTile target) {
                selections.incrementAndGet();
                return choice.get();
            }

            @Override
            public void render(TileEntityRenderContext context, BaseTile target) {
                throw new AssertionError("neither PASS nor HIDE draws");
            }
        });
        assertFalse(TileEntityRenderRegistry.render(worldView(), tile, 0, 0, 0, 0, -1, 1, 0));
        choice.set(RenderDecision.HIDE);
        assertTrue(TileEntityRenderRegistry.render(worldView(), tile, 0, 0, 0, 0, -1, 1, 0));
        installApi(null); // No frame query is permitted for unsupported views.
        for (RenderView view : new RenderView[] {RenderView.PREVIEW, RenderView.OUTLINE, RenderView.OTHER}) {
            assertFalse(TileEntityRenderRegistry.render(view, tile, 0, 0, 0, 0, -1, 1, 0));
        }
        assertEquals(2, selections.get());
    }

    @Test
    void unregisterRemovesOnlyTheExactClass() {
        installApi(frameWithCamera());
        TileEntityRenderRegistry.register(BaseTile.class, true, (context, tile) -> {});
        TileEntityRenderRegistry.register(SubTile.class, false, (context, tile) -> {});

        assertTrue(TileEntityRenderRegistry.anyRegistered());
        assertTrue(TileEntityRenderRegistry.unregister(SubTile.class));
        assertFalse(TileEntityRenderRegistry.unregister(SubTile.class));
        assertTrue(TileEntityRenderRegistry.hasRenderer(SubTile.class), "the base class still handles the subclass");
        assertTrue(TileEntityRenderRegistry.isGlobalRenderer(SubTile.class));
        assertTrue(TileEntityRenderRegistry.unregister(BaseTile.class));
        assertFalse(TileEntityRenderRegistry.hasRenderer(BaseTile.class));
        assertFalse(TileEntityRenderRegistry.anyRegistered());
    }

    @Test
    void dispatchSuppliesTheExplicitContextAndTileEntity() {
        FrameView frame = frameWithCamera();
        RenderApi api = installApi(frame);
        AtomicReference<TileEntityRenderContext> seen = new AtomicReference<>();
        AtomicReference<BaseTile> seenTile = new AtomicReference<>();
        TileEntityRenderRegistry.register(BaseTile.class, (context, tile) -> {
            seen.set(context);
            seenTile.set(tile);
        });
        BaseTile tile = new BaseTile();
        tile.setPos(new BlockPos(10, 20, 30));

        RenderView view = worldView();
        assertTrue(TileEntityRenderRegistry.render(view, tile, 1.25, 2.5, 3.75, 0.5F, 2, 0.75F, 1));

        TileEntityRenderContext context = seen.get();
        assertSame(api, context.api());
        assertSame(frame, context.frame());
        assertSame(view, context.view());
        assertEquals(RenderView.Purpose.WORLD, context.purpose());
        assertSame(view.camera(), context.camera());
        assertSame(tile, seenTile.get());
        assertEquals(new BlockPos(10, 20, 30), context.pos());
        assertEquals(1.25, context.x());
        assertEquals(2.5, context.y());
        assertEquals(3.75, context.z());
        assertEquals(0.5F, context.partialTicks());
        assertEquals(2, context.destroyStage());
        assertEquals(0.75F, context.alpha());
        assertEquals(1, context.renderPass());
    }

    @Test
    void contextBuildsCameraRelativeModelMatricesWithoutTouchingGlState() {
        FrameView frame = frameWithCamera();
        TileEntityRenderContext context = new TileEntityRenderContext(installApi(frame), frame, worldView(),
                new BlockPos(1, 2, 3), 2, 3, 4, 0, -1, 1, 0);

        Matrix4f modelView = context.modelView();
        Matrix4f modelViewProjection = context.modelViewProjection();

        // The view translates by (10, 20, 30); the view-projection also scales by two and translates by (1, 2, 3).
        // Two different answers, so a context that used the wrong one could not pass.
        assertEquals(12.0F, modelView.m30(), 0.0F);
        assertEquals(23.0F, modelView.m31(), 0.0F);
        assertEquals(34.0F, modelView.m32(), 0.0F);
        assertEquals(5.0F, modelViewProjection.m30(), 0.0F);
        assertEquals(8.0F, modelViewProjection.m31(), 0.0F);
        assertEquals(11.0F, modelViewProjection.m32(), 0.0F);
    }

    @Test
    void contextWritesIntoCallerSuppliedMatrices() {
        FrameView frame = frameWithCamera();
        TileEntityRenderContext context = new TileEntityRenderContext(installApi(frame), frame, worldView(),
                new BlockPos(1, 2, 3), 2, 3, 4, 0, -1, 1, 0);
        Matrix4f modelView = new Matrix4f();
        Matrix4f modelViewProjection = new Matrix4f();

        assertSame(modelView, context.modelView(modelView));
        assertSame(modelViewProjection, context.modelViewProjection(modelViewProjection));
        assertEquals(12.0F, modelView.m30(), 0.0F);
        assertEquals(23.0F, modelView.m31(), 0.0F);
        assertEquals(34.0F, modelView.m32(), 0.0F);
        assertEquals(5.0F, modelViewProjection.m30(), 0.0F);
        assertEquals(8.0F, modelViewProjection.m31(), 0.0F);
        assertEquals(11.0F, modelViewProjection.m32(), 0.0F);
        assertThrows(NullPointerException.class, () -> context.modelView(null));
        assertThrows(NullPointerException.class, () -> context.modelViewProjection(null));
    }

    @Test
    void registrationRejectsNulls() {
        assertThrows(NullPointerException.class,
                () -> TileEntityRenderRegistry.register(null, (context, tile) -> {}));
        assertThrows(NullPointerException.class,
                () -> TileEntityRenderRegistry.register(BaseTile.class, null));
    }

    private static RenderApi installApi(FrameView frame) {
        return installApi(frame, Caps.of("test", Set.of(CapabilityGroup.CORE), 1, 16384, 0));
    }

    private static RenderApi installApi(FrameView frame, Caps caps) {
        RenderApi api = (RenderApi) Proxy.newProxyInstance(RenderApi.class.getClassLoader(),
                new Class<?>[] {RenderApi.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "caps":
                            return caps;
                        case "frameView":
                            if (frame == null) throw new AssertionError("unexpected frame query");
                            return frame;
                        case "toString":
                            return "test-render-api";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new AssertionError("unexpected RenderApi call: " + method.getName());
                    }
                });
        RenderApis.install(api);
        return api;
    }

    private static class BaseTile extends TileEntity {}

    private static final class SubTile extends BaseTile {}
}
