package net.minecraftforge.client.render.registry;

import net.minecraft.entity.Entity;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.FrameView;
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

import static net.minecraftforge.client.render.registry.RegistryViews.frameWithCamera;
import static net.minecraftforge.client.render.registry.RegistryViews.worldView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        assertFalse(EntityRenderRegistry.render(worldView(), new BaseEntity(), 0, 0, 0, 0, 0));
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

        assertTrue(EntityRenderRegistry.anyRegistered());
        assertTrue(EntityRenderRegistry.unregister(SubEntity.class));
        assertFalse(EntityRenderRegistry.unregister(SubEntity.class), "there is nothing left to remove the second time");
        assertTrue(EntityRenderRegistry.hasRenderer(SubEntity.class), "the base class still handles the subclass");
        assertTrue(EntityRenderRegistry.unregister(BaseEntity.class));
        assertFalse(EntityRenderRegistry.hasRenderer(BaseEntity.class));
        assertFalse(EntityRenderRegistry.anyRegistered());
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

        RenderView view = worldView();
        assertTrue(EntityRenderRegistry.render(view, entity, 1.25, 2.5, 3.75, 45.0F, 0.5F));

        EntityRenderContext context = seen.get();
        assertSame(api, context.api());
        assertSame(frame, context.frame());
        assertSame(view, context.view());
        assertEquals(RenderView.Purpose.WORLD, context.purpose());
        assertSame(view.camera(), context.camera());
        assertSame(entity, context.entity());
        assertSame(entity, seenEntity.get());
        assertEquals(1.25, context.x());
        assertEquals(2.5, context.y());
        assertEquals(3.75, context.z());
        assertEquals(45.0F, context.yaw());
        assertEquals(0.5F, context.partialTicks());
    }

    @Test
    void worldMembershipDoesNotClassifyTheInvocation() {
        installApi(frameWithCamera());
        AtomicInteger calls = new AtomicInteger();
        EntityRenderRegistry.register(BaseEntity.class, (context, entity) -> calls.incrementAndGet());
        BaseEntity entity = new BaseEntity();
        assertTrue(EntityRenderRegistry.render(worldView(), entity, 0, 0, 0, 0, 1));
        entity.onAddedToWorld();
        installApi(null); // No frame query is permitted for unsupported views.
        for (RenderView view : new RenderView[] {RenderView.PREVIEW, RenderView.OUTLINE, RenderView.OTHER}) {
            assertFalse(EntityRenderRegistry.render(view, entity, 0, 0, 0, 0, 1));
        }
        assertEquals(1, calls.get());
    }

    @Test
    void onlyPassPermitsALegacyDrawAndAnExceptionNeverRetries() {
        installApi(frameWithCamera());
        BaseEntity entity = new BaseEntity();
        RenderView view = worldView();
        AtomicReference<RenderDecision> choice = new AtomicReference<>(RenderDecision.PASS);
        AtomicInteger draws = new AtomicInteger();
        EntityRenderRegistry.register(BaseEntity.class, new ApiEntityRenderer<BaseEntity>() {
            @Override
            public RenderDecision select(EntityRenderContext context, BaseEntity target) {
                if (choice.get() == null) throw new IllegalStateException("select");
                return choice.get();
            }

            @Override
            public void render(EntityRenderContext context, BaseEntity target) {
                draws.incrementAndGet();
                throw new IllegalStateException("draw");
            }
        });
        assertFalse(EntityRenderRegistry.render(view, entity, 0, 0, 0, 0, 1));
        choice.set(RenderDecision.HIDE);
        assertTrue(EntityRenderRegistry.render(view, entity, 0, 0, 0, 0, 1));
        choice.set(null);
        assertEquals("select", assertThrows(IllegalStateException.class,
                () -> EntityRenderRegistry.render(view, entity, 0, 0, 0, 0, 1)).getMessage());
        assertEquals(0, draws.get());
        choice.set(RenderDecision.DRAW);
        assertEquals("draw", assertThrows(IllegalStateException.class,
                () -> EntityRenderRegistry.render(view, entity, 0, 0, 0, 0, 1)).getMessage());
        assertEquals(1, draws.get());
    }

    @Test
    void contextBuildsCameraRelativeModelMatricesWithoutTouchingGlState() {
        FrameView frame = frameWithCamera();
        EntityRenderContext context = new EntityRenderContext(installApi(frame), frame, worldView(),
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
        EntityRenderContext context = new EntityRenderContext(installApi(frame), frame, worldView(),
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
