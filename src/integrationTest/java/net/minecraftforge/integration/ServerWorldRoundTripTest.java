package net.minecraftforge.integration;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.block.Block;
import net.minecraft.block.BlockColored;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyInteger;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.profiler.Profiler;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.datafix.DataFixer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilSaveHandler;
import net.minecraft.world.chunk.storage.RegionFileCache;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraft.world.storage.ThreadedFileIOBase;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.MinecraftTestHarness;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.test.TestSidedHandler;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.GameData;
import net.minecraftforge.registries.RegistryManager;
import net.minecraftforge.registries.WideTestRegistrations;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * The one test that drives the whole chain: a real {@link net.minecraft.server.MinecraftServer}, a real
 * {@link AnvilSaveHandler}, real chunk generation, a real save into region files and a real reload from them.
 *
 * <p>Unit tests cannot cover that path - a release once shipped with 675 green tests and a world that saved
 * zero chunks, because {@code ChunkProviderServer.provideChunk} had lost its {@code loadedChunks.put},
 * {@code onLoad} and {@code populate} calls. Everything here is asserted against the files on disk, not
 * against the in-memory objects the test just built.
 *
 * <p>No window is created: this runs on a headless CI runner as {@code ./gradlew integrationTest}.
 */
@RunWith(ForgeTestRunner.class)
@ForgeTestRunner.Isolated
public class ServerWorldRoundTripTest
{
    private static final PropertyInteger TEST_STATE = PropertyInteger.create("test_state", 0, 15);
    private static final int WIDE_ID = 5000;
    private static final int WIDE_BIOME_ID = 300;

    private static File saveDirectory;
    private static Block wideBlock;
    private static Map<ResourceLocation, ForgeRegistry.Snapshot> originalSnapshots;

    @BeforeClass
    public static void bootstrap() throws IOException
    {
        MinecraftTestHarness.bootstrap();
        saveDirectory = new File(System.getProperty("outlands.integration.worlds", "build/integration-worlds"));
        deleteRecursively(saveDirectory);
        saveDirectory.mkdirs();
        originalSnapshots = RegistryManager.ACTIVE.takeSnapshot(false);

        wideBlock = new MetadataBlock(new ResourceLocation("test", "wide_integration"));
        WideTestRegistrations.registerBlock(WIDE_ID, wideBlock);
        GameData.freezeData();

        FMLLaunchHandler.setSide(Side.SERVER);
        TestSidedHandler sidedHandler = new TestSidedHandler();
        try
        {
            FMLCommonHandler.instance().beginLoading(sidedHandler);
        }
        catch (net.minecraftforge.fml.relauncher.ReflectionHelper.UnableToAccessFieldException deobfMismatch)
        {
            // ForgeHooks.initTools resolves SRG names because this JVM is not flagged as a deobf launcher; the
            // sided delegate (and with it the data fixer AnvilChunkLoader needs) is installed before that point.
            assertSame(sidedHandler, FMLCommonHandler.instance().getSidedDelegate());
        }
        DimensionManager.init();
    }

    @AfterClass
    public static void tearDown() throws Exception
    {
        try
        {
            ThreadedFileIOBase.getThreadedIOInstance().shutdown();
        }
        finally
        {
            RegionFileCache.clearRegionFileReferences();
            GameData.injectSnapshot(originalSnapshots, false, true);
        }
    }

    /**
     * Generated chunk, placed blocks, a wide biome id, saved to disk, read back from disk - all of it through
     * the same objects the game uses.
     */
    @Test
    public void worldSurvivesSaveAndReload() throws Exception
    {
        BlockPos vanillaPos = new BlockPos(1, 4, 1);   // section 0, with the flat terrain
        BlockPos widePos = new BlockPos(2, 68, 1);     // section 4, on its own
        IBlockState vanillaState = Blocks.WOOL.getDefaultState().withProperty(BlockColored.COLOR, EnumDyeColor.RED);
        IBlockState wideState = wideBlock.getStateFromMeta(15);

        try (TestWorld world = TestWorld.open(saveDirectory))
        {
            ChunkProviderServer provider = world.chunkProvider();

            Chunk chunk = provider.provideChunk(0, 0);
            assertNotNull("the provider must hand out a chunk", chunk);
            assertSame("a second call must not regenerate", chunk, provider.provideChunk(0, 0));
            assertTrue("the chunk must be marked loaded", chunk.isLoaded());

            // Population only runs once a chunk's neighbours are loaded, so generate a 3x3 area around it:
            // that is the path that also lost its populate() call, and it is what flips IsTerrainPopulated.
            for (int x = 0; x < 3; x++)
            {
                for (int z = 0; z < 3; z++)
                {
                    provider.provideChunk(x, z);
                }
            }
            assertTrue("the centre chunk must be populated", chunk.isTerrainPopulated());

            world.world().setBlockState(vanillaPos, vanillaState);
            world.world().setBlockState(widePos, wideState);

            // A biome id a byte cannot hold: the chunk has to save as ints and come back that way.
            int[] biomeIds = chunk.getBiomeIds();
            biomeIds[5 << 4 | 5] = WIDE_BIOME_ID;
            chunk.setBiomeIds(biomeIds);
            assertTrue(chunk.hasWideBiomes());

            world.save();

            assertTrue("saving must produce a region file", regionFile(0, 0).length() > 8192L);
            assertEquals("level.dat must carry the format marker", "1.13-JEID", levelVersionName());
        }

        // Every section of the freshly generated chunk was rewritten: the vanilla section stays readable by
        // unmodified 1.12, only the one holding a block id of 5000 needs the palette.
        NBTTagCompound wideSection = sectionAt(0, 0, 4);
        assertTrue("a section with a wide block id needs the palette", wideSection.hasKey("Palette", 11));
        assertTrue("... and the names that make it survive a changed mod list", wideSection.hasKey("PaletteNames", 9));

        NBTTagCompound vanillaSection = sectionAt(0, 0, 0);
        assertFalse("a plain section must stay in the vanilla format", vanillaSection.hasKey("Palette"));

        try (TestWorld world = TestWorld.reopen(TestWorld.loadInfo(saveDirectory), saveDirectory))
        {
            Chunk reloaded = world.chunkProvider().provideChunk(0, 0);
            assertEquals(vanillaState, reloaded.getBlockState(vanillaPos));
            assertEquals(wideState, reloaded.getBlockState(widePos));
            assertEquals("the wide biome id must survive the round trip", WIDE_BIOME_ID, reloaded.peekBiomeId(5, 5));
            assertTrue(reloaded.hasWideBiomes());
            assertTrue("terrain must have been populated before saving", reloaded.isTerrainPopulated());
        }
    }

    private static void deleteRecursively(File file)
    {
        File[] children = file.listFiles();
        if (children != null)
        {
            for (File child : children)
            {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    private static File regionFile(int chunkX, int chunkZ)
    {
        return new File(saveDirectory, "world/region/r." + (chunkX >> 5) + "." + (chunkZ >> 5) + ".mca");
    }

    private static String levelVersionName() throws IOException
    {
        NBTTagCompound level;
        try (java.io.InputStream input = new java.io.FileInputStream(new File(saveDirectory, "world/level.dat")))
        {
            level = CompressedStreamTools.readCompressed(input);   // level.dat is gzipped
        }
        return level.getCompoundTag("Data").getCompoundTag("Version").getString("Name");
    }

    private static NBTTagCompound sectionAt(int chunkX, int chunkZ, int sectionY) throws IOException
    {
        NBTTagCompound chunk;
        try (DataInputStream input = RegionFileCache.getChunkInputStream(new File(saveDirectory, "world"), chunkX, chunkZ))
        {
            assertNotNull("the chunk must be on disk", input);
            chunk = CompressedStreamTools.read(input);
        }

        NBTTagList sections = chunk.getCompoundTag("Level").getTagList("Sections", 10);
        for (int i = 0; i < sections.tagCount(); i++)
        {
            NBTTagCompound section = sections.getCompoundTagAt(i);
            if ((section.getByte("Y") & 255) == sectionY)
            {
                return section;
            }
        }
        throw new AssertionError("no section " + sectionY + " in chunk " + chunkX + "," + chunkZ);
    }

    /**
     * A world server plus the little bit of {@link MinecraftServer} it insists on having: the player list, the
     * world array {@code saveLevel} walks, and the directory the save handler writes into.
     */
    private static final class TestWorld implements AutoCloseable
    {
        private final MinecraftServer server;
        private final AnvilSaveHandler saveHandler;
        private final net.minecraft.world.WorldServer world;

        private TestWorld(MinecraftServer server, AnvilSaveHandler saveHandler, net.minecraft.world.WorldServer world)
        {
            this.server = server;
            this.saveHandler = saveHandler;
            this.world = world;
        }

        static TestWorld open(File directory) throws IOException
        {
            AnvilSaveHandler handler = new AnvilSaveHandler(directory, "world", true, new DataFixer(1343));
            WorldInfo info = new WorldInfo(flatSettings(), "world");
            return create(handler, info, directory);
        }

        static WorldInfo loadInfo(File directory)
        {
            return new AnvilSaveHandler(directory, "world", true, new DataFixer(1343)).loadWorldInfo();
        }

        static TestWorld reopen(WorldInfo info, File directory) throws IOException
        {
            AnvilSaveHandler handler = new AnvilSaveHandler(directory, "world", true, new DataFixer(1343));
            return create(handler, info, directory);
        }

        private static TestWorld create(AnvilSaveHandler handler, WorldInfo info, File directory) throws IOException
        {
            MinecraftServer server = new HeadlessServer(directory);
            server.setPlayerList(new PlayerList(server)
            {
            });
            net.minecraft.world.WorldServer world = new net.minecraft.world.WorldServer(server, handler, info, 0, new Profiler());
            server.worlds = new net.minecraft.world.WorldServer[] { world };
            world.init();

            return new TestWorld(server, handler, world);
        }

        private static WorldSettings flatSettings()
        {
            WorldSettings settings = new WorldSettings(1234L, GameType.CREATIVE, false, false, WorldType.FLAT);
            settings.setGeneratorOptions("");
            return settings;
        }

        net.minecraft.world.WorldServer world()
        {
            return this.world;
        }

        ChunkProviderServer chunkProvider()
        {
            return this.world.getChunkProvider();
        }

        void save() throws Exception
        {
            this.world.saveAllChunks(true, null);
            this.world.flush();
        }

        @Override
        public void close()
        {
            DimensionManager.setWorld(0, null, this.server);
            this.saveHandler.flush();
        }
    }

    /** The parts of {@link MinecraftServer} a world server touches, with no dedicated server startup. */
    private static final class HeadlessServer extends MinecraftServer
    {
        private HeadlessServer(File directory)
        {
            super(directory, java.net.Proxy.NO_PROXY, new DataFixer(1343), null, null, null, null);
        }

        @Override
        public boolean init()
        {
            return true;
        }

        @Override
        public boolean canStructuresSpawn()
        {
            return false;
        }

        @Override
        public GameType getGameType()
        {
            return GameType.CREATIVE;
        }

        @Override
        public EnumDifficulty getDifficulty()
        {
            return EnumDifficulty.PEACEFUL;
        }

        @Override
        public boolean isHardcore()
        {
            return false;
        }

        @Override
        public int getOpPermissionLevel()
        {
            return 0;
        }

        @Override
        public boolean shouldBroadcastRconToOps()
        {
            return false;
        }

        @Override
        public boolean shouldBroadcastConsoleToOps()
        {
            return false;
        }

        @Override
        public boolean isDedicatedServer()
        {
            return true;
        }

        @Override
        public boolean getCanSpawnNPCs()
        {
            return false;
        }

        @Override
        public boolean getCanSpawnAnimals()
        {
            return false;
        }

        @Override
        public boolean isCommandBlockEnabled()
        {
            return false;
        }

        @Override
        public boolean shouldUseNativeTransport()
        {
            return false;
        }

        @Override
        public String shareToLAN(GameType type, boolean allowCheats)
        {
            return null;
        }

        @Override
        public boolean isSinglePlayer()
        {
            return false;
        }

        @Override
        public String getMinecraftVersion()
        {
            return "1.12.2";
        }

        @Override
        public int getMaxPlayers()
        {
            return 1;
        }

        @Override
        public String getServerOwner()
        {
            return null;
        }

        @Override
        public boolean isBlockProtected(net.minecraft.world.World worldIn, BlockPos pos, net.minecraft.entity.player.EntityPlayer playerIn)
        {
            return false;
        }

        @Override
        public void initialWorldChunkLoad()
        {
            // The test generates exactly the chunks it looks at.
        }
    }

    private static final class MetadataBlock extends Block
    {
        private MetadataBlock(ResourceLocation name)
        {
            super(Material.ROCK);
            setRegistryName(name);
        }

        @Override
        protected net.minecraft.block.state.BlockStateContainer createBlockState()
        {
            return new net.minecraft.block.state.BlockStateContainer(this, TEST_STATE);
        }

        @Override
        public int getMetaFromState(IBlockState state)
        {
            return state.getValue(TEST_STATE);
        }

        @Override
        public IBlockState getStateFromMeta(int meta)
        {
            return this.getDefaultState().withProperty(TEST_STATE, meta);
        }
    }
}
