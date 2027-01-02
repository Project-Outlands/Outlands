package net.minecraftforge.client.render.testing;

import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.main.GameConfiguration;
import net.minecraft.client.renderer.RenderItem;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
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
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Session;
import net.minecraft.util.registry.RegistrySimple;

import java.io.File;
import java.net.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;

/**
 * Real item selection with a replaceable baked model. No game loop, atlas stitching or GL required.
 *
 * <p><b>The client it installs stays installed.</b> A fixture makes itself {@code Minecraft.getMinecraft()} and
 * cannot put the previous instance back without reaching into a private field. Every test class that builds one
 * therefore runs through {@code ForgeTestRunner}, which loads {@code net.minecraft} and {@code net.minecraftforge}
 * in a class loader of its own: the singleton dies with that loader and never reaches the rest of the test JVM.
 * The GL pixel checks are a process of their own and need no such care.</p>
 */
public class ItemRenderFixture implements AutoCloseable {
    public final SimpleReloadableResourceManager resources = new SimpleReloadableResourceManager(new MetadataSerializer());
    private final RegistrySimple<ModelResourceLocation, IBakedModel> models = new RegistrySimple<>();
    private final RenderItem renderItem;
    private final Client client;
    private final Path directory;
    private final TextureAtlasSprite sprite;
    public final TextureManager textures = new TextureManager(resources);
    public final ItemStack stack;

    public ItemRenderFixture() throws Exception {
        Bootstrap.register();
        stack = new ItemStack(Items.STICK);
        TextureMap atlas = new TextureMap("textures");
        sprite = atlas.registerSprite(new ResourceLocation("test", "tex"));
        // The mesher asks its manager for every model it registers, so this override is the registry.
        ModelManager manager = new ModelManager(atlas) {
            @Override
            public IBakedModel getModel(ModelResourceLocation location) {
                return models.getObject(location);
            }
        };
        renderItem = new RenderItem(textures, manager, new ItemColors());
        directory = Files.createTempDirectory("outlands-item-test");
        client = new Client(directory.toFile(), resources, renderItem, textures); // becomes Minecraft.getMinecraft()
    }

    /**
     * What the test client reports as the legacy timer's interpolation and as the one the renderer is to use.
     * A test that reads either getter through the real pause fields would have to reach into private state.
     */
    public void setTicks(float raw, float frame) {
        client.rawTicks = raw;
        client.frameTicks = frame;
    }

    public void register(IBakedModel model) {
        ModelResourceLocation location = new ModelResourceLocation("test:item", "inventory");
        models.putObject(location, model);
        renderItem.getItemModelMesher().register(stack.getItem(), stack.getMetadata(), location);
    }

    public IBakedModel model(boolean gui3d, BakedQuad... quads) {
        return model(gui3d, ItemOverrideList.NONE, quads);
    }

    public IBakedModel model(boolean gui3d, ItemOverrideList overrides, BakedQuad... quads) {
        EnumMap<EnumFacing, List<BakedQuad>> faces = new EnumMap<>(EnumFacing.class);
        for (EnumFacing side : EnumFacing.values()) faces.put(side, List.of());
        return new SimpleBakedModel(List.of(quads), faces, false, gui3d, sprite, ItemCameraTransforms.DEFAULT, overrides);
    }

    /** A unit square parallel to the screen, in the actual baked ITEM vertex format. */
    public BakedQuad quad(float x, float z, int abgr) {
        ByteBuffer gpu = ByteBuffer.allocate(DefaultVertexFormats.ITEM.getSize() * 4).order(ByteOrder.nativeOrder());
        for (int[] xy : new int[][] {{0, 1}, {0, 0}, {1, 0}, {1, 1}}) {
            gpu.putFloat(xy[0] + x).putFloat(xy[1]).putFloat(z).putInt(abgr);
            gpu.putFloat(0.5f).putFloat(0.5f).putInt(0); // centre of the test atlas; normal comes from the face
        }
        int[] data = new int[gpu.capacity() / 4];
        gpu.flip().asIntBuffer().get(data);
        return new BakedQuad(data, -1, EnumFacing.SOUTH, sprite, false, DefaultVertexFormats.ITEM);
    }

    @Override
    public void close() throws Exception {
        textures.deleteTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
        try (var files = Files.walk(directory)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    private static final class Client extends Minecraft {
        private final IResourceManager resources;
        private final RenderItem renderItem;
        private final TextureManager textures;
        private final ItemColors colors = new ItemColors();
        float rawTicks;
        float frameTicks;

        Client(File directory, IResourceManager resources, RenderItem renderItem, TextureManager textures) {
            super(new GameConfiguration(
                    new GameConfiguration.UserInformation(new Session("ItemTest", "0", "", "legacy"),
                            new PropertyMap(), new PropertyMap(), Proxy.NO_PROXY),
                    new GameConfiguration.DisplayInformation(640, 480, false, false),
                    new GameConfiguration.FolderInformation(directory, directory, directory, null),
                    new GameConfiguration.GameInformation(false, "test", "test"),
                    new GameConfiguration.ServerInformation(null, 0)));
            this.resources = resources;
            this.renderItem = renderItem;
            this.textures = textures;
            gameSettings = new GameSettings();
        }

        @Override public float getRenderPartialTicks() { return rawTicks; }
        @Override public float getFramePartialTicks() { return frameTicks; }
        @Override public IResourceManager getResourceManager() { return resources; }
        @Override public TextureManager getTextureManager() { return textures; }
        @Override public RenderItem getRenderItem() { return renderItem; }
        @Override public ItemColors getItemColors() { return colors; }
    }
}
