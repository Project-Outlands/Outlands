package net.minecraftforge.client.render.item;

import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.main.GameConfiguration;
import net.minecraft.client.renderer.RenderItem;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.block.model.ItemOverride;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
import net.minecraft.client.renderer.block.model.ItemTransformVec3f;
import net.minecraft.client.renderer.block.model.ModelManager;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.block.model.SimpleBakedModel;
import net.minecraft.client.renderer.color.ItemColors;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Enchantments;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Session;
import net.minecraft.util.registry.RegistrySimple;
import net.minecraft.world.World;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Caps;
import net.minecraftforge.client.render.api.Compute;
import net.minecraftforge.client.render.api.ComputeDesc;
import net.minecraftforge.client.render.api.DispatchSize;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.DrawIndirect;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.Sampler;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.SceneSource;
import net.minecraftforge.client.render.api.Storage;
import net.minecraftforge.client.render.api.StorageDesc;
import net.minecraftforge.client.render.api.Target;
import net.minecraftforge.client.render.api.TargetDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.Uniforms;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import net.minecraftforge.common.model.TRSRTransformation;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector3f;

import java.io.File;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlItemRenderApiTest {

    @Test
    void guiProjectionMapsTopLeftToMinusOneAndBottomRightToPlusOne() {
        Matrix4f projection = GlItemRenderApi.guiProjection(800, 600, new Matrix4f());

        assertPoint(projection, 0.0f, 0.0f, -1000.0f, -1.0f, -1.0f, 0.0f);
        assertPoint(projection, 800.0f, 600.0f, -3000.0f, 1.0f, 1.0f, 1.0f);
        assertPoint(projection, 0.0f, 600.0f, -1000.0f, -1.0f, 1.0f, 0.0f);
        assertPoint(projection, 800.0f, 0.0f, -1000.0f, 1.0f, -1.0f, 0.0f);
        assertPoint(projection, 400.0f, 300.0f, -1900.0f, 0.0f, 0.0f, 0.45f);
    }

    @Test
    void guiTransformMatchesVanillaClipSpaceIncludingDepthOrder() {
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
    void eachHolderGetsTheMeshOfTheModelItsOverrideSelects() throws Exception {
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
    void aStaticModelSharesOneMeshUntilTheResourcesReload() throws Exception {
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
    void aDifferentStaticModelObjectIsNeverServedFromTheCache() throws Exception {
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
    void declinedStacksSelectNoModelAndBuildNoMesh() throws Exception {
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
    void aFailedDrawReleasesAMeshThatIsNotCached() throws Exception {
        try (Fixture fixture = new Fixture()) {
            EntityLivingBase holder = new EntityArmorStand(null);
            fixture.register(fixture.dynamic(fixture.leaf(0.0f), fixture.leaf(2.0f), holder, List.of()));
            GlItemRenderApi failing = new GlItemRenderApi(new FailingDraw(fixture.api));

            assertThrows(IllegalStateException.class, () -> failing.drawWorld(fixture.pass, fixture.stack,
                    Fixture.IDENTITY, Fixture.IDENTITY, ItemCameraTransforms.TransformType.GROUND, null, holder));
            assertEquals(1, fixture.api.meshes.size());
            assertEquals(1, fixture.api.meshes.getFirst().closes);
            failing.close();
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

    /** One item whose baked model is whatever the test registers: no GL, no game loop, no user files. */
    private static final class Fixture implements AutoCloseable {
        static final Matrix4f IDENTITY = new Matrix4f();

        final RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE, CapabilityGroup.ITEM_EFFECT,
                CapabilityGroup.VANILLA_TEXTURES);
        final SimpleReloadableResourceManager resources = new SimpleReloadableResourceManager(new MetadataSerializer());
        final RegistrySimple<ModelResourceLocation, IBakedModel> models = new RegistrySimple<>();
        final ItemStack stack;
        final RenderItem renderItem;
        final Pass pass;
        final GlItemRenderApi effect;
        int selections;
        private final Field clientField;
        private final Object previousClient;
        private final Path directory;
        private final TextureAtlasSprite sprite;

        Fixture() throws Exception {
            Bootstrap.register();
            stack = new ItemStack(Items.STICK);
            clientField = Minecraft.class.getDeclaredField("instance");
            clientField.setAccessible(true);
            previousClient = clientField.get(null);
            directory = Files.createTempDirectory("outlands-item-test");
            TextureMap atlas = new TextureMap("textures");
            sprite = atlas.registerSprite(new ResourceLocation("test", "tex"));

            ModelManager manager = new ModelManager(atlas);
            Field registry = ModelManager.class.getDeclaredField("modelRegistry");
            registry.setAccessible(true);
            registry.set(manager, models);
            renderItem = new RenderItem(new TextureManager(resources), manager, new ItemColors());
            new Client(directory.toFile(), resources, renderItem); // becomes Minecraft.getMinecraft()
            pass = api.pass(PassDesc.current());
            effect = new GlItemRenderApi(api);
        }

        void register(IBakedModel model) {
            ModelResourceLocation location = new ModelResourceLocation("test:item", "inventory");
            models.putObject(location, model);
            renderItem.getItemModelMesher().register(stack.getItem(), stack.getMetadata(), location);
        }

        /** A model with one quad whose first vertex sits at {@code x}; no overrides. */
        IBakedModel leaf(float x) {
            ByteBuffer gpu = ByteBuffer.allocate(DefaultVertexFormats.ITEM.getSize() * 4).order(ByteOrder.nativeOrder());
            for (int[] xy : new int[][] {{0, 1}, {0, 0}, {1, 0}, {1, 1}}) {
                gpu.putFloat(xy[0] + x).putFloat(xy[1]).putFloat(0.5f).putInt(-1);
                gpu.putFloat(sprite.getInterpolatedU(xy[0] * 16)).putFloat(sprite.getInterpolatedV((1 - xy[1]) * 16));
                gpu.putInt(0);
            }
            int[] data = new int[gpu.capacity() / 4];
            gpu.flip().asIntBuffer().get(data);
            BakedQuad quad = new BakedQuad(data, -1, EnumFacing.SOUTH, sprite, false, DefaultVertexFormats.ITEM);
            return new SimpleBakedModel(List.of(quad), noFaces(), false, false, sprite, ItemCameraTransforms.DEFAULT,
                    ItemOverrideList.NONE);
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
            return new SimpleBakedModel(List.of(), noFaces(), false, false, sprite, ItemCameraTransforms.DEFAULT,
                    overrides);
        }

        /** @return the first x coordinate of the mesh the draw actually submitted */
        float draw(EntityLivingBase holder) {
            assertTrue(effect.drawWorld(pass, stack, IDENTITY, IDENTITY,
                    ItemCameraTransforms.TransformType.GROUND, null, holder));
            Mesh submitted = api.draws.getLast().call().mesh();
            byte[] vertices = ((RecordingRenderApi.RecordingMesh) submitted).uploads.getFirst();
            return ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder()).getFloat(0);
        }

        private static EnumMap<EnumFacing, List<BakedQuad>> noFaces() {
            EnumMap<EnumFacing, List<BakedQuad>> faces = new EnumMap<>(EnumFacing.class);
            for (EnumFacing side : EnumFacing.values()) faces.put(side, List.of());
            return faces;
        }

        @Override
        public void close() throws Exception {
            effect.close();
            pass.close();
            clientField.set(null, previousClient);
            try (var files = Files.walk(directory)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }

        private static final class Client extends Minecraft {
            private final IResourceManager resources;
            private final RenderItem renderItem;
            private final ItemColors colors = new ItemColors();

            Client(File directory, IResourceManager resources, RenderItem renderItem) {
                super(new GameConfiguration(
                        new GameConfiguration.UserInformation(new Session("ItemTest", "0", "", "legacy"),
                                new PropertyMap(), new PropertyMap(), Proxy.NO_PROXY),
                        new GameConfiguration.DisplayInformation(640, 480, false, false),
                        new GameConfiguration.FolderInformation(directory, directory, directory, null),
                        new GameConfiguration.GameInformation(false, "test", "test"),
                        new GameConfiguration.ServerInformation(null, 0)));
                this.resources = resources;
                this.renderItem = renderItem;
                gameSettings = new GameSettings();
            }

            @Override public IResourceManager getResourceManager() { return resources; }
            @Override public RenderItem getRenderItem() { return renderItem; }
            @Override public ItemColors getItemColors() { return colors; }
        }
    }

    /** A backend whose draw always fails, to see what a draw owns when it does not complete. */
    private static final class FailingDraw implements RenderApi {
        private final RenderApi delegate;

        FailingDraw(RenderApi delegate) {
            this.delegate = delegate;
        }

        @Override public Caps caps() { return delegate.caps(); }
        @Override public FrameView frameView() { return delegate.frameView(); }
        @Override public Texture texture(TextureDesc desc) { return delegate.texture(desc); }
        @Override public Texture importTexture(ResourceLocation location) { return delegate.importTexture(location); }
        @Override public Sampler sampler(SamplerDesc desc) { return delegate.sampler(desc); }
        @Override public Target target(TargetDesc desc) { return delegate.target(desc); }
        @Override public Program program(ProgramDesc desc) { return delegate.program(desc); }
        @Override public Compute compute(ComputeDesc desc) { return delegate.compute(desc); }
        @Override public Mesh mesh(MeshDesc desc) { return delegate.mesh(desc); }
        @Override public Storage storage(StorageDesc desc) { return delegate.storage(desc); }
        @Override public Pass pass(PassDesc desc) { return delegate.pass(desc); }
        @Override public Uniforms uniforms() { return delegate.uniforms(); }
        @Override public void captureScene(SceneSource source, Texture into) { delegate.captureScene(source, into); }
        @Override public void captureScene(Pass pass, SceneSource source, Texture into) {
            delegate.captureScene(pass, source, into);
        }
        @Override public void draw(Pass pass, DrawCall call) { throw new IllegalStateException("draw failed"); }
        @Override public void drawIndirect(Pass pass, DrawCall call, DrawIndirect commands) {
            delegate.drawIndirect(pass, call, commands);
        }
        @Override public void dispatch(Pass pass, Compute compute, DispatchSize groups) {
            delegate.dispatch(pass, compute, groups);
        }
        @Override public void fullscreenPass(Pass pass, DrawCall call) { delegate.fullscreenPass(pass, call); }
    }
}
