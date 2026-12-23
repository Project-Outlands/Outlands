package net.minecraftforge.client.render.registry;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    void theRegistryIsInvisibleWithoutAnApiSoTheLegacyPathCanTakeOver() {
        TileEntityRenderRegistry.register(BaseTile.class, (context, tile) -> {
            throw new AssertionError("an API renderer must not run when no API is installed");
        });

        assertFalse(TileEntityRenderRegistry.hasRenderer(BaseTile.class));
        assertFalse(TileEntityRenderRegistry.isGlobalRenderer(BaseTile.class));
        assertFalse(TileEntityRenderRegistry.render(new BaseTile(), 0, 0, 0, 0, -1, 1, 0));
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

        assertTrue(TileEntityRenderRegistry.render(tile, 1.25, 2.5, 3.75, 0.5F, 2, 0.75F, 1));

        TileEntityRenderContext context = seen.get();
        assertSame(api, context.api());
        assertSame(frame, context.frame());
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
        TileEntityRenderContext context = new TileEntityRenderContext(installApi(frame), frame,
                new BlockPos(1, 2, 3), 2, 3, 4, 0, -1, 1, 0);

        Matrix4f modelView = context.modelView();
        Matrix4f modelViewProjection = context.modelViewProjection();

        assertEquals(2.0F, modelView.m30(), 0.0F);
        assertEquals(3.0F, modelView.m31(), 0.0F);
        assertEquals(4.0F, modelView.m32(), 0.0F);
        assertEquals(2.0F, modelViewProjection.m30(), 0.0F);
        assertEquals(3.0F, modelViewProjection.m31(), 0.0F);
        assertEquals(4.0F, modelViewProjection.m32(), 0.0F);
    }

    @Test
    void contextWritesIntoCallerSuppliedMatrices() {
        FrameView frame = frameWithCamera();
        TileEntityRenderContext context = new TileEntityRenderContext(installApi(frame), frame,
                new BlockPos(1, 2, 3), 2, 3, 4, 0, -1, 1, 0);
        Matrix4f modelView = new Matrix4f();
        Matrix4f modelViewProjection = new Matrix4f();

        assertSame(modelView, context.modelView(modelView));
        assertSame(modelViewProjection, context.modelViewProjection(modelViewProjection));
        assertEquals(2.0F, modelView.m30(), 0.0F);
        assertEquals(3.0F, modelView.m31(), 0.0F);
        assertEquals(4.0F, modelView.m32(), 0.0F);
        assertEquals(2.0F, modelViewProjection.m30(), 0.0F);
        assertEquals(3.0F, modelViewProjection.m31(), 0.0F);
        assertEquals(4.0F, modelViewProjection.m32(), 0.0F);
        assertThrows(NullPointerException.class, () -> context.modelView(null));
        assertThrows(NullPointerException.class, () -> context.modelViewProjection(null));
    }

    @Test
    void contextExplainsWhyWorldMatricesAreUnavailableBeforeTheCameraExists() {
        FrameView frame = new FrameView(1, 0, 0, 0, new Rect(0, 0, 800, 600), null, null);
        TileEntityRenderContext context = new TileEntityRenderContext(installApi(frame), frame,
                new BlockPos(0, 0, 0), 0, 0, 0, 0, -1, 1, 0);

        assertNull(context.camera());
        IllegalStateException failure = assertThrows(IllegalStateException.class, context::modelViewProjection);
        assertTrue(failure.getMessage().contains("no world camera"));
    }

    @Test
    void registrationRejectsNulls() {
        assertThrows(NullPointerException.class,
                () -> TileEntityRenderRegistry.register(null, (context, tile) -> {}));
        assertThrows(NullPointerException.class,
                () -> TileEntityRenderRegistry.register(BaseTile.class, null));
    }

    private static RenderApi installApi(FrameView frame) {
        RenderApi api = (RenderApi) Proxy.newProxyInstance(RenderApi.class.getClassLoader(),
                new Class<?>[] {RenderApi.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "caps":
                            return Caps.none();
                        case "frameView":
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

    private static FrameView frameWithCamera() {
        float[] identity = new float[16];
        identity[0] = 1;
        identity[5] = 1;
        identity[10] = 1;
        identity[15] = 1;
        Camera camera = new Camera(identity, identity, identity, identity, 0, 0, 0, 0, 0, 0);
        return new FrameView(1, 0, 0, 0.5F, new Rect(0, 0, 800, 600), camera, null);
    }

    private static class BaseTile extends TileEntity {}

    private static final class SubTile extends BaseTile {}
}
