package net.minecraftforge.client.render.registry;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.init.Bootstrap;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.EnumHandSide;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.state.LegacyTransformView;
import net.minecraftforge.client.render.state.RenderState;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static net.minecraftforge.client.render.registry.RegistryViews.frameWithCamera;
import static net.minecraftforge.client.render.registry.RegistryViews.worldView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityLayerRegistryTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @BeforeEach
    void setUp() {
        RenderApis.uninstall();
        RenderState.clearLegacyTransform();
        EntityLayerRegistry.clearForTests();
    }

    @AfterEach
    void tearDown() {
        RenderApis.uninstall();
        RenderState.clearLegacyTransform();
        EntityLayerRegistry.clearForTests();
    }

    @Test
    void registrationIsRefusedByNameWhenNoApiIsInstalled() {
        UnsupportedCapability armor = assertThrows(UnsupportedCapability.class,
                () -> EntityLayerRegistry.registerArmor(new Item(), (context, entity, stack) -> {
                    throw new AssertionError("an API layer must not run when no API is installed");
                }));
        UnsupportedCapability appended = assertThrows(UnsupportedCapability.class,
                () -> EntityLayerRegistry.registerAppended(TestLiving.class, (context, entity, stack) -> {
                    throw new AssertionError("an API layer must not run when no API is installed");
                }));

        assertEquals(UnsupportedCapability.NO_BACKEND, armor.backendId());
        assertEquals(UnsupportedCapability.NO_BACKEND, appended.backendId());
        assertFalse(EntityLayerRegistry.hasArmor(new Item()));
        assertFalse(EntityLayerRegistry.hasAppended(TestLiving.class));
        assertFalse(EntityLayerRegistry.renderArmor(new TestLiving(), new ItemStack(new Item()),
                EntityEquipmentSlot.FEET, 0, 0, 0, 0, 0, 0, 0));
        assertFalse(renderAppendedInWorld(new TestLiving()));
    }

    @Test
    void registrationIsRefusedWhenTheInstalledApiCannotDraw() {
        installApi(frameWithCamera(), Caps.none());

        UnsupportedCapability refusal = assertThrows(UnsupportedCapability.class,
                () -> EntityLayerRegistry.registerArmor(new Item(), (context, entity, stack) -> {}));

        assertEquals(CapabilityGroup.CORE, refusal.capability());
        assertEquals(UnsupportedCapability.NO_BACKEND, refusal.backendId(),
                "an empty declaration is the no-backend answer, whatever installed it");
    }

    @Test
    void anArmorLayerTakesOnlyItsOwnItemsSlot() {
        installApi(frameWithCamera());
        installTransform();
        Item boots = new Item();
        Item helmet = new Item();
        List<ItemStack> drawn = new ArrayList<>();
        EntityLayerRegistry.registerArmor(boots, (context, entity, stack) -> drawn.add(stack));
        TestLiving wearer = new TestLiving();

        assertTrue(EntityLayerRegistry.hasArmor(boots));
        assertFalse(EntityLayerRegistry.hasArmor(helmet));
        try (RenderView.LayerScope ignored = RenderView.layers(wearer, worldView())) {
            assertTrue(EntityLayerRegistry.renderArmor(wearer, new ItemStack(boots), EntityEquipmentSlot.FEET,
                    0, 0, 0, 0, 0, 0, 0));
            assertFalse(EntityLayerRegistry.renderArmor(wearer, new ItemStack(helmet), EntityEquipmentSlot.HEAD,
                    0, 0, 0, 0, 0, 0, 0), "another item's slot belongs to its legacy armor piece");
            assertFalse(EntityLayerRegistry.renderArmor(wearer, ItemStack.EMPTY, EntityEquipmentSlot.FEET,
                    0, 0, 0, 0, 0, 0, 0));
            assertFalse(EntityLayerRegistry.renderArmor(null, new ItemStack(boots), EntityEquipmentSlot.FEET,
                    0, 0, 0, 0, 0, 0, 0));
            assertEquals(1, drawn.size());
        }
        assertSame(boots, drawn.get(0).getItem());

        assertThrows(IllegalArgumentException.class,
                () -> EntityLayerRegistry.registerArmor(boots, (context, entity, stack) -> {}));
        assertTrue(EntityLayerRegistry.unregisterArmor(boots));
        assertFalse(EntityLayerRegistry.unregisterArmor(boots));
        assertFalse(EntityLayerRegistry.renderArmor(wearer, new ItemStack(boots), EntityEquipmentSlot.FEET,
                0, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void dispatchSuppliesTheExplicitContextAndEntity() {
        FrameView frame = frameWithCamera();
        RenderApi api = installApi(frame);
        installTransform();
        AtomicReference<EntityLayerContext> seen = new AtomicReference<>();
        AtomicReference<EntityLivingBase> seenEntity = new AtomicReference<>();
        AtomicReference<ItemStack> seenStack = new AtomicReference<>();
        Item boots = new Item();
        EntityLayerRegistry.registerArmor(boots, (context, entity, stack) -> {
            seen.set(context);
            seenEntity.set(entity);
            seenStack.set(stack);
        });
        TestLiving entity = new TestLiving();
        entity.lastTickPosX = 1;
        entity.posX = 2;
        entity.lastTickPosY = 3;
        entity.posY = 5;
        entity.lastTickPosZ = 7;
        entity.posZ = 7;
        ItemStack stack = new ItemStack(boots);

        RenderView view = worldView();
        try (RenderView.LayerScope ignored = RenderView.layers(entity, view)) {
            assertTrue(EntityLayerRegistry.renderArmor(entity, stack, EntityEquipmentSlot.FEET,
                    1.0F, 2.0F, 0.5F, 3.0F, 4.0F, 5.0F, 0.0625F));
        }

        EntityLayerContext context = seen.get();
        assertSame(api, context.api());
        assertSame(frame, context.frame());
        assertSame(view, context.view());
        assertSame(view.camera(), context.camera());
        assertSame(entity, context.entity());
        assertSame(entity, seenEntity.get());
        assertSame(stack, seenStack.get());
        assertEquals(EntityEquipmentSlot.FEET, context.slot());
        assertEquals(-18.5, context.x(), 1.0e-6, "the camera-relative position is interpolated by the partial ticks");
        assertEquals(-26.0, context.y(), 1.0e-6);
        assertEquals(-33.0, context.z(), 1.0e-6);
        assertEquals(0.5F, context.partialTicks());
        assertEquals(1.0F, context.limbSwing());
        assertEquals(2.0F, context.limbSwingAmount());
        assertEquals(3.0F, context.ageInTicks());
        assertEquals(4.0F, context.netHeadYaw());
        assertEquals(5.0F, context.headPitch());
        assertEquals(0.0625F, context.scale());
    }

    @Test
    void appendedLayersRunMostSpecificClassFirst() {
        installApi(frameWithCamera());
        installTransform();
        List<String> order = new ArrayList<>();
        ApiEntityLayer base = (context, entity, stack) -> order.add("base");
        ApiEntityLayer sub = (context, entity, stack) -> order.add("sub");
        EntityLayerRegistry.registerAppended(TestLiving.class, base);
        EntityLayerRegistry.registerAppended(SubLiving.class, sub);

        assertTrue(EntityLayerRegistry.hasAppended(TestLiving.class));
        assertTrue(renderAppendedInWorld(new SubLiving()));
        assertEquals(List.of("sub", "base"), order);

        order.clear();
        assertTrue(renderAppendedInWorld(new TestLiving()));
        assertEquals(List.of("base"), order);

        order.clear();
        assertFalse(renderAppendedInWorld(new OtherLiving()));
        assertTrue(order.isEmpty());
    }

    @Test
    void anAppendedLayerIsRegisteredOncePerClassAndUnregisteredFromExactlyThatClass() {
        installApi(frameWithCamera());
        installTransform();
        ApiEntityLayer layer = (context, entity, stack) -> {};
        EntityLayerRegistry.registerAppended(TestLiving.class, layer);

        assertThrows(IllegalArgumentException.class,
                () -> EntityLayerRegistry.registerAppended(TestLiving.class, layer));

        assertTrue(EntityLayerRegistry.anyRegistered());
        assertTrue(EntityLayerRegistry.unregisterAppended(TestLiving.class, layer));
        assertFalse(EntityLayerRegistry.anyRegistered());
        assertFalse(EntityLayerRegistry.unregisterAppended(TestLiving.class, layer));
        assertFalse(renderAppendedInWorld(new SubLiving()),
                "a layer removed from the base class no longer reaches its subclasses");
    }

    @Test
    void nothingIsDispatchedWithoutTheTransformTheLayerWouldFollow() {
        installApi(frameWithCamera());
        Item boots = new Item();
        EntityLayerRegistry.registerArmor(boots, (context, entity, stack) -> {
            throw new AssertionError("a layer without a transform would be drawn at the origin");
        });
        EntityLayerRegistry.registerAppended(TestLiving.class, (context, entity, stack) -> {
            throw new AssertionError("a layer without a transform would be drawn at the origin");
        });

        TestLiving entity = new TestLiving();
        assertTrue(EntityLayerRegistry.hasArmor(boots));
        try (RenderView.LayerScope ignored = RenderView.layers(entity, worldView())) {
            assertFalse(EntityLayerRegistry.renderArmor(entity, new ItemStack(boots), EntityEquipmentSlot.FEET,
                    0, 0, 0, 0, 0, 0, 0));
        }
        assertFalse(renderAppendedInWorld(new TestLiving()));
    }

    @Test
    void contextCarriesTheTransformTheBackendReported() {
        FrameView frame = frameWithCamera();
        installApi(frame);
        installTransform();
        AtomicReference<EntityLayerContext> seen = new AtomicReference<>();
        EntityLayerRegistry.registerAppended(TestLiving.class, (context, entity, stack) -> seen.set(context));

        assertTrue(renderAppendedInWorld(new TestLiving()));

        EntityLayerContext context = seen.get();
        assertNull(context.slot(), "an appended layer replaces no slot");
        // The fake view translates by (1, 2, 3) and (4, 5, 6); the two answers differ so a context that used the
        // wrong one could not pass.
        assertEquals(1.0F, context.modelView().m30(), 0.0F);
        assertEquals(2.0F, context.modelView().m31(), 0.0F);
        assertEquals(3.0F, context.modelView().m32(), 0.0F);
        assertEquals(4.0F, context.modelViewProjection().m30(), 0.0F);
        assertEquals(5.0F, context.modelViewProjection().m31(), 0.0F);
        assertEquals(6.0F, context.modelViewProjection().m32(), 0.0F);

        Matrix4f modelView = new Matrix4f();
        Matrix4f modelViewProjection = new Matrix4f();
        assertSame(modelView, context.modelView(modelView));
        assertSame(modelViewProjection, context.modelViewProjection(modelViewProjection));
        assertEquals(1.0F, modelView.m30(), 0.0F);
        assertEquals(4.0F, modelViewProjection.m30(), 0.0F);
        assertThrows(NullPointerException.class, () -> context.modelView(null));
        assertThrows(NullPointerException.class, () -> context.modelViewProjection(null));
    }

    @Test
    void nonPlayerArmorCanPassOrHideButNeitherDecisionConsumesOtherAppendedLayers() {
        installApi(frameWithCamera());
        installTransform();
        TestLiving wearer = new TestLiving();
        Item boots = new Item();
        ItemStack stack = new ItemStack(boots);
        AtomicReference<RenderDecision> choice = new AtomicReference<>(RenderDecision.PASS);
        ApiEntityLayer layer = new ApiEntityLayer() {
            @Override
            public RenderDecision select(EntityLayerContext context, EntityLivingBase entity, ItemStack item) {
                assertSame(wearer, entity);
                return choice.get();
            }

            @Override
            public void render(EntityLayerContext context, EntityLivingBase entity, ItemStack item) {
                throw new AssertionError("PASS and HIDE never draw");
            }
        };
        EntityLayerRegistry.registerArmor(boots, layer);
        EntityLayerRegistry.registerAppended(TestLiving.class, layer);
        try (RenderView.LayerScope ignored = RenderView.layers(wearer, worldView())) {
            for (RenderDecision skip : List.of(RenderDecision.PASS, RenderDecision.HIDE)) {
                choice.set(skip);
                assertEquals(skip == RenderDecision.HIDE, EntityLayerRegistry.renderArmor(wearer, stack,
                        EntityEquipmentSlot.FEET, 0, 0, 0, 0, 0, 0, 0));
                assertFalse(EntityLayerRegistry.renderAppended(wearer, 0, 0, 0, 0, 0, 0, 0));
            }
            List<EntityLivingBase> draws = new ArrayList<>();
            EntityLayerRegistry.registerAppended(TestLiving.class, (c, e, s) -> draws.add(e));
            assertTrue(EntityLayerRegistry.renderAppended(wearer, 0, 0, 0, 0, 0, 0, 0));
            assertEquals(List.of(wearer), draws);
        }
        installApi(null);
        for (RenderView view : List.of(RenderView.PREVIEW, RenderView.OUTLINE, RenderView.OTHER)) {
            try (RenderView.LayerScope ignored = RenderView.layers(wearer, view)) {
                assertFalse(EntityLayerRegistry.renderArmor(wearer, stack, EntityEquipmentSlot.FEET,
                        0, 0, 0, 0, 0, 0, 0));
                assertFalse(EntityLayerRegistry.renderAppended(wearer, 0, 0, 0, 0, 0, 0, 0));
            }
        }
    }

    @Test
    void registrationRejectsNullsAndNonLivingClasses() {
        installApi(frameWithCamera());

        assertThrows(NullPointerException.class, () -> EntityLayerRegistry.registerArmor(null, (c, e, s) -> {}));
        assertThrows(NullPointerException.class, () -> EntityLayerRegistry.registerArmor(new Item(), null));
        assertThrows(NullPointerException.class,
                () -> EntityLayerRegistry.registerAppended(null, (c, e, s) -> {}));
        assertThrows(NullPointerException.class, () -> EntityLayerRegistry.registerAppended(TestLiving.class, null));
        assertThrows(IllegalArgumentException.class,
                () -> EntityLayerRegistry.registerAppended((Class) String.class, (c, e, s) -> {}));
    }

    private static boolean renderAppendedInWorld(EntityLivingBase entity) {
        try (RenderView.LayerScope ignored = RenderView.layers(entity, worldView())) {
            return EntityLayerRegistry.renderAppended(entity, 0, 0, 0, 0, 0, 0, 0);
        }
    }

    private static void installTransform() {
        RenderState.installLegacyTransform(new LegacyTransformView() {
            @Override
            public Matrix4f modelView(Matrix4f destination) {
                return destination.identity().setTranslation(1.0F, 2.0F, 3.0F);
            }

            @Override
            public Matrix4f modelViewProjection(Matrix4f destination) {
                return destination.identity().setTranslation(4.0F, 5.0F, 6.0F);
            }
        });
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

    /** The parts every living entity in this test needs; the classes below differ only in who they extend. */
    private abstract static class BaseLiving extends EntityLivingBase {
        private BaseLiving() {
            super(null);
        }

        @Override
        protected void entityInit() {
            super.entityInit();
        }

        @Override
        public void readEntityFromNBT(NBTTagCompound tag) {}

        @Override
        public void writeEntityToNBT(NBTTagCompound tag) {}

        @Override
        public Iterable<ItemStack> getArmorInventoryList() {
            return java.util.Collections.emptyList();
        }

        @Override
        public ItemStack getItemStackFromSlot(EntityEquipmentSlot slotIn) {
            return ItemStack.EMPTY;
        }

        @Override
        public void setItemStackToSlot(EntityEquipmentSlot slotIn, ItemStack stack) {}

        @Override
        public EnumHandSide getPrimaryHand() {
            return EnumHandSide.RIGHT;
        }
    }

    private static class TestLiving extends BaseLiving {}

    private static final class SubLiving extends TestLiving {}

    /** Not a subclass of {@link TestLiving}, so a layer registered there must not reach it. */
    private static final class OtherLiving extends BaseLiving {}
}
