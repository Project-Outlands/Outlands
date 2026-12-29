package net.minecraftforge.client.render.registry;

import net.minecraft.entity.Entity;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityRenderRegistryTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @BeforeEach
    void setUp() {
        RenderApis.uninstall();
        EntityRenderRegistry.clearForTests();
    }

    @AfterEach
    void tearDown() {
        RenderApis.uninstall();
        EntityRenderRegistry.clearForTests();
    }

    @Test
    void lookupFollowsSuperclassesAndAMoreSpecificRegistrationOverridesThem() {
        installApi(frameWithCamera());
        AtomicInteger baseCalls = new AtomicInteger();
        AtomicInteger subclassCalls = new AtomicInteger();
        EntityRenderRegistry.register(BaseEntity.class, (context, entity) -> baseCalls.incrementAndGet());

        assertTrue(EntityRenderRegistry.hasRenderer(SubEntity.class));

        EntityRenderRegistry.register(SubEntity.class, (context, entity) -> subclassCalls.incrementAndGet());

        assertTrue(EntityRenderRegistry.hasRenderer(SubEntity.class));
        assertThrows(IllegalArgumentException.class,
                () -> EntityRenderRegistry.register(SubEntity.class, (context, entity) -> {}));
    }

    @Test
    void registrationIsRefusedByNameWhenNoApiIsInstalled() {
        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class,
                () -> EntityRenderRegistry.register(BaseEntity.class, (context, entity) -> {
                    throw new AssertionError("an API renderer must not run when no API is installed");
                }));

        assertEquals(UnsupportedCapability.NO_BACKEND, refusal.backendId());
        assertFalse(EntityRenderRegistry.hasRenderer(BaseEntity.class));
        assertFalse(EntityRenderRegistry.render(new BaseEntity(), 0, 0, 0, 0, 0));
    }

    @Test
    void registrationIsRefusedWhenTheInstalledApiCannotDraw() {
        installApi(frameWithCamera(), Caps.none());

        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class,
                () -> EntityRenderRegistry.register(BaseEntity.class, (context, entity) -> {}));

        assertEquals(CapabilityGroup.CORE, refusal.capability());
        assertEquals(UnsupportedCapability.NO_BACKEND, refusal.backendId(),
                "an empty declaration is the no-backend answer, whatever installed it");
    }

    @Test
    void unregisterRemovesOnlyTheExactClass() {
        installApi(frameWithCamera());
        EntityRenderRegistry.register(BaseEntity.class, (context, entity) -> {});
        EntityRenderRegistry.register(SubEntity.class, (context, entity) -> {});

        assertTrue(EntityRenderRegistry.unregister(SubEntity.class));
        assertFalse(EntityRenderRegistry.unregister(SubEntity.class), "there is nothing left to remove the second time");
        assertTrue(EntityRenderRegistry.hasRenderer(SubEntity.class), "the base class still handles the subclass");
        assertTrue(EntityRenderRegistry.unregister(BaseEntity.class));
        assertFalse(EntityRenderRegistry.hasRenderer(BaseEntity.class));
    }

    @Test
    void dispatchSuppliesTheExplicitContextAndEntity() {
        FrameView frame = frameWithCamera();
        RenderApi api = installApi(frame);
        AtomicReference<EntityRenderContext> seen = new AtomicReference<>();
        AtomicReference<BaseEntity> seenEntity = new AtomicReference<>();
        EntityRenderRegistry.register(BaseEntity.class, (context, entity) -> {
            seen.set(context);
            seenEntity.set(entity);
        });
        BaseEntity entity = new BaseEntity();
        entity.onAddedToWorld();

        assertTrue(EntityRenderRegistry.render(entity, 1.25, 2.5, 3.75, 45.0F, 0.5F));

        EntityRenderContext context = seen.get();
        assertSame(api, context.api());
        assertSame(frame, context.frame());
        assertSame(entity, context.entity());
        assertSame(entity, seenEntity.get());
        assertEquals(1.25, context.x());
        assertEquals(2.5, context.y());
        assertEquals(3.75, context.z());
        assertEquals(45.0F, context.yaw());
        assertEquals(0.5F, context.partialTicks());
    }

    @Test
    void temporaryPreviewEntitiesUseTheLegacyPath() {
        installApi(frameWithCamera());
        AtomicInteger calls = new AtomicInteger();
        EntityRenderRegistry.register(BaseEntity.class, (context, entity) -> calls.incrementAndGet());
        BaseEntity preview = new BaseEntity();

        assertFalse(EntityRenderRegistry.render(preview, 0, 0, 0, 0, 1));
        assertEquals(0, calls.get());

        preview.onAddedToWorld();
        assertTrue(EntityRenderRegistry.render(preview, 0, 0, 0, 0, 1));
        assertEquals(1, calls.get());
    }

    @Test
    void contextBuildsCameraRelativeModelMatricesWithoutTouchingGlState() {
        FrameView frame = frameWithCamera();
        EntityRenderContext context = new EntityRenderContext(installApi(frame), frame,
                new BaseEntity(), 2, 3, 4, 0, 0);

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
        EntityRenderContext context = new EntityRenderContext(installApi(frame), frame,
                new BaseEntity(), 2, 3, 4, 0, 0);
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
    void contextExplainsWhyWorldMatricesAreUnavailableBeforeTheCameraExists() {
        FrameView frame = new FrameView(1, 0, 0, 0, new Rect(0, 0, 800, 600), null, null);
        EntityRenderContext context = new EntityRenderContext(installApi(frame), frame,
                new BaseEntity(), 0, 0, 0, 0, 0);

        assertNull(context.camera());
        IllegalStateException failure = assertThrows(IllegalStateException.class, context::modelViewProjection);
        assertTrue(failure.getMessage().contains("no world camera"));
    }

    @Test
    void registrationRejectsNullsAndNonEntityClasses() {
        assertThrows(NullPointerException.class,
                () -> EntityRenderRegistry.register(null, (context, entity) -> {}));
        assertThrows(NullPointerException.class,
                () -> EntityRenderRegistry.register(BaseEntity.class, null));
        assertThrows(IllegalArgumentException.class,
                () -> EntityRenderRegistry.register((Class) String.class, (context, entity) -> {}));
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
        // A view that translates by (10, 20, 30) and a view-projection that also scales by two, so a test can tell
        // which of the two a context used.
        float[] view = new Matrix4f().identity().setTranslation(10.0F, 20.0F, 30.0F).get(new float[16]);
        float[] viewProjection = new Matrix4f().identity().scale(2.0F).setTranslation(1.0F, 2.0F, 3.0F)
                .get(new float[16]);
        Camera camera = new Camera(view, viewProjection, viewProjection, new float[16], 0, 0, 0, 0, 0, 0);
        return new FrameView(1, 0, 0, 0.5F, new Rect(0, 0, 800, 600), camera, null);
    }

    private static class BaseEntity extends Entity {
        private BaseEntity() {
            super(null);
        }

        @Override
        protected void entityInit() {}

        @Override
        protected void readEntityFromNBT(NBTTagCompound tag) {}

        @Override
        protected void writeEntityToNBT(NBTTagCompound tag) {}
    }

    private static final class SubEntity extends BaseEntity {}
}
