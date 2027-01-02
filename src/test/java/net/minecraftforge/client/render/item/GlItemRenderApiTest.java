package net.minecraftforge.client.render.item;

import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.block.model.ItemOverride;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
import net.minecraft.client.renderer.block.model.ItemTransformVec3f;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.init.Enchantments;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.testing.ItemRenderFixture;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import net.minecraftforge.common.model.TRSRTransformation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.lwjgl.util.vector.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The fixture makes itself Minecraft.getMinecraft(); this runner keeps that singleton out of the shared test JVM.
@RunWith(ForgeTestRunner.class)
public class GlItemRenderApiTest {

    @Test
    public void guiProjectionMapsTopLeftToMinusOneAndBottomRightToPlusOne() {
        Matrix4f projection = GlItemRenderApi.guiProjection(800, 600, new Matrix4f());

        assertPoint(projection, 0.0f, 0.0f, -1000.0f, -1.0f, -1.0f, 0.0f);
        assertPoint(projection, 800.0f, 600.0f, -3000.0f, 1.0f, 1.0f, 1.0f);
        assertPoint(projection, 0.0f, 600.0f, -1000.0f, -1.0f, 1.0f, 0.0f);
        assertPoint(projection, 800.0f, 0.0f, -1000.0f, 1.0f, -1.0f, 0.0f);
        assertPoint(projection, 400.0f, 300.0f, -1900.0f, 0.0f, 0.0f, 0.45f);
    }

    @Test
    public void guiTransformMatchesVanillaClipSpaceIncludingDepthOrder() {
        float width = 427.0f;
        float height = 240.0f;
        float x = 194.0f;
        float y = 150.0f;
        float scale = 1.0f;
        ItemTransformVec3f transform = new ItemTransformVec3f(
                new Vector3f(30.0f, 225.0f, 0.0f), new Vector3f(),
                new Vector3f(0.625f, 0.625f, 0.625f));
        Matrix4f perspective = GlItemRenderApi.toJoml(TRSRTransformation.from(transform).getMatrix());

        Matrix4f vanillaProjection = new Matrix4f().setOrtho(0.0f, width, height, 0.0f, 1000.0f, 3000.0f, false);
        Matrix4f vanillaModel = new Matrix4f().translate(0.0f, 0.0f, -2000.0f)
                .translate(x, y, 100.0f).scale(scale, scale, 1.0f)
                .translate(8.0f, 8.0f, 0.0f).scale(1.0f, -1.0f, 1.0f).scale(16.0f, 16.0f, 16.0f)
                .mul(perspective).translate(-0.5f, -0.5f, -0.5f);

        Matrix4f apiProjection = GlItemRenderApi.guiProjection((int) width, (int) height, new Matrix4f());
        Matrix4f apiModel = new Matrix4f().translate(x, y, -1900.0f).scale(scale, scale, 1.0f)
                .translate(8.0f, 8.0f, 0.0f).scale(1.0f, -1.0f, 1.0f).scale(16.0f, 16.0f, 16.0f)
                .mul(perspective).translate(-0.5f, -0.5f, -0.5f);

        for (float cornerX : new float[] {0.0f, 1.0f}) {
            for (float cornerY : new float[] {0.0f, 1.0f}) {
                for (float cornerZ : new float[] {0.0f, 1.0f}) {
                    Vector4f vanilla = new Vector4f(cornerX, cornerY, cornerZ, 1.0f)
                            .mul(vanillaModel).mul(vanillaProjection);
                    Vector4f api = new Vector4f(cornerX, cornerY, cornerZ, 1.0f)
                            .mul(apiModel).mul(apiProjection);
                    api.y = -api.y;
                    api.z = 2.0f * api.z - api.w;
                    assertEquals(vanilla.x, api.x, 0.0001f);
                    assertEquals(vanilla.y, api.y, 0.0001f);
                    assertEquals(vanilla.z, api.z, 0.0001f);
                }
            }
        }
    }

    @Test
    public void eachHolderGetsTheMeshOfTheModelItsOverrideSelects() throws Exception {
        ItemOverride entry = new ItemOverride(new ResourceLocation("test", "unused"), Map.of());
        for (List<ItemOverride> reported : List.<List<ItemOverride>>of(List.of(), List.of(entry))) {
            try (Fixture fixture = new Fixture()) {
                IBakedModel first = fixture.leaf(0.0f);
                IBakedModel second = fixture.leaf(2.0f);
                EntityLivingBase holderA = new EntityArmorStand(null);
                EntityLivingBase holderB = new EntityArmorStand(null);
                // The reported entries say nothing about what handleItemState returns.
                fixture.register(fixture.dynamic(first, second, holderB, reported));

                assertEquals(List.of(0.0f, 2.0f, 0.0f),
                        List.of(fixture.draw(holderA), fixture.draw(holderB), fixture.draw(holderA)));
                assertEquals(3, fixture.selections, "one model selection per draw");
                assertEquals(3, fixture.api.meshes.size(), "a holder-dependent model is not kept between draws");
                for (RecordingRenderApi.RecordingMesh mesh : fixture.api.meshes) assertEquals(1, mesh.closes);
            }
        }
    }

    @Test
    public void aStaticModelSharesOneMeshUntilTheResourcesReload() throws Exception {
        try (Fixture fixture = new Fixture()) {
            EntityLivingBase holder = new EntityArmorStand(null);
            fixture.register(fixture.leaf(0.0f));

            assertEquals(0.0f, fixture.draw(holder));
            assertEquals(0.0f, fixture.draw(holder));
            assertEquals(1, fixture.api.meshes.size());
            assertEquals(0, fixture.api.meshes.getFirst().closes);

            fixture.effect.onResourceManagerReload(fixture.resources);
            assertEquals(1, fixture.api.meshes.getFirst().closes);
            assertEquals(0.0f, fixture.draw(holder));
            assertEquals(2, fixture.api.meshes.size());
            assertEquals(0, fixture.api.meshes.getLast().closes);
        }
    }

    @Test
    public void aDifferentStaticModelObjectIsNeverServedFromTheCache() throws Exception {
        try (Fixture fixture = new Fixture()) {
            EntityLivingBase holder = new EntityArmorStand(null);
            fixture.register(fixture.leaf(0.0f));
            assertEquals(0.0f, fixture.draw(holder));

            // Same item, metadata, NBT and transform, another model object for the same location.
            fixture.register(fixture.leaf(2.0f));
            assertEquals(2.0f, fixture.draw(holder));
            assertEquals(2, fixture.api.meshes.size());
            for (RecordingRenderApi.RecordingMesh mesh : fixture.api.meshes) assertEquals(0, mesh.closes);

            fixture.effect.onResourceManagerReload(fixture.resources);
            for (RecordingRenderApi.RecordingMesh mesh : fixture.api.meshes) assertEquals(1, mesh.closes);
        }
    }

    @Test
    public void declinedStacksSelectNoModelAndBuildNoMesh() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.register(fixture.leaf(0.0f));
            ItemStack glinted = new ItemStack(Items.STICK);
            glinted.addEnchantment(Enchantments.UNBREAKING, 1);

            assertFalse(fixture.effect.canRender(glinted, null, null));
            assertFalse(fixture.effect.canRender(new ItemStack(Items.AIR), null, null));
            assertFalse(fixture.effect.drawWorld(fixture.pass, glinted, Fixture.IDENTITY, Fixture.IDENTITY,
                    ItemCameraTransforms.TransformType.GROUND, null, null));
            assertTrue(fixture.api.meshes.isEmpty());
            assertTrue(fixture.api.draws.isEmpty());
        }
    }

    @Test
    public void aThreeDimensionalOverrideIsDeclinedBeforeBuildingAMeshOnAColourOnlyTarget() throws Exception {
        try (Fixture fixture = new Fixture();
             Texture color = fixture.api.texture(TextureDesc.of(16, 16, TextureFormat.RGBA8_UNORM));
             Target target = fixture.api.target(TargetDesc.color(color));
             Pass pass = fixture.api.pass(PassDesc.clearing(target, color, 0, 0, 0, 0, null))) {
            IBakedModel solid = fixture.model(true, fixture.quad(0, 0.5f, -1));
            fixture.register(fixture.dynamic(fixture.leaf(0), solid, null, List.of()));
            assertFalse(fixture.effect.drawGui(pass, fixture.stack, 16, 16, 0, 0, 1, null));
            assertEquals(1, fixture.selections);
            assertTrue(fixture.api.meshes.isEmpty());
            assertTrue(fixture.api.draws.isEmpty());
        }
    }

    @Test
    public void aFailedDrawReleasesAMeshThatIsNotCached() throws Exception {
        RecordingRenderApi failing = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.ITEM_EFFECT,
                CapabilityGroup.VANILLA_TEXTURES) {
            @Override public void draw(Pass pass, DrawCall call) { throw new IllegalStateException("draw failed"); }
        };
        try (Fixture fixture = new Fixture(failing)) {
            EntityLivingBase holder = new EntityArmorStand(null);
            fixture.register(fixture.dynamic(fixture.leaf(0.0f), fixture.leaf(2.0f), holder, List.of()));
            assertThrows(IllegalStateException.class, () -> fixture.effect.drawWorld(fixture.pass, fixture.stack,
                    Fixture.IDENTITY, Fixture.IDENTITY, ItemCameraTransforms.TransformType.GROUND, null, holder));
            assertEquals(1, failing.meshes.size());
            assertEquals(1, failing.meshes.getFirst().closes);
        }
    }

    private static void assertPoint(Matrix4f matrix, float x, float y, float z,
                                    float expectedX, float expectedY, float expectedZ) {
        Vector4f point = new Vector4f(x, y, z, 1.0f).mul(matrix);
        assertEquals(expectedX, point.x, 0.0001f);
        assertEquals(expectedY, point.y, 0.0001f);
        assertEquals(expectedZ, point.z, 0.0001f);
        assertEquals(1.0f, point.w, 0.0001f);
    }

    private static final class Fixture extends ItemRenderFixture {
        static final Matrix4f IDENTITY = new Matrix4f();
        final RecordingRenderApi api;
        final Pass pass;
        final GlItemRenderApi effect;
        int selections;

        Fixture() throws Exception {
            this(new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.ITEM_EFFECT,
                    CapabilityGroup.VANILLA_TEXTURES));
        }

        Fixture(RecordingRenderApi api) throws Exception {
            this.api = api;
            pass = api.pass(PassDesc.current());
            effect = new GlItemRenderApi(api);
        }

        IBakedModel leaf(float x) {
            return model(false, quad(x, 0.5f, -1));
        }

        /** A model whose override list resolves to another model for one holder, whatever entries it reports. */
        IBakedModel dynamic(IBakedModel ordinary, IBakedModel forAlternate, EntityLivingBase alternate,
                            List<ItemOverride> reported) {
            ItemOverrideList overrides = new ItemOverrideList(reported) {
                @Override
                public IBakedModel handleItemState(IBakedModel original, ItemStack stack, World world,
                                                   EntityLivingBase entity) {
                    selections++;
                    return entity == alternate ? forAlternate : ordinary;
                }
            };
            return model(false, overrides);
        }

        /** @return the first x coordinate of the mesh the draw actually submitted */
        float draw(EntityLivingBase holder) {
            assertTrue(effect.drawWorld(pass, stack, IDENTITY, IDENTITY,
                    ItemCameraTransforms.TransformType.GROUND, null, holder));
            Mesh submitted = api.draws.getLast().call().mesh();
            byte[] vertices = ((RecordingRenderApi.RecordingMesh) submitted).uploads.getFirst();
            return ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder()).getFloat(0);
        }

        @Override
        public void close() throws Exception {
            effect.close();
            pass.close();
            super.close();
        }
    }
}
