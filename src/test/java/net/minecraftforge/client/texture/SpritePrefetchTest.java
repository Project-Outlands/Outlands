package net.minecraftforge.client.texture;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraftforge.client.textures.Mipmaps;
import net.minecraftforge.client.textures.PngDecoder;
import net.minecraftforge.client.textures.SpritePrefetch;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

/**
 * The prefetch is plumbing around a thread pool: what has to hold is that every sprite it read
 * comes back, in the order it was asked for, and that anything it could not read falls back to the
 * caller instead of hanging or returning nothing.
 */
public class SpritePrefetchTest
{
    /** Not the game's blend: the levels are checked against the same loop run here with the same blend. */
    private static final Mipmaps.Blend BLEND = (c0, c1, c2, c3, transparent) -> (c0 + c1 + c2 + c3) / 4;

    /** A resource manager that serves sprites from memory and counts what was asked of it. */
    private static final class FakeManager implements IResourceManager
    {
        final Map<ResourceLocation, byte[]> sprites = new HashMap<>();
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger closes = new AtomicInteger();

        @Override
        public Set<String> getResourceDomains()
        {
            return Set.of("test");
        }

        @Override
        public IResource getResource(ResourceLocation location) throws IOException
        {
            this.reads.incrementAndGet();
            byte[] bytes = this.sprites.get(location);

            if (bytes == null)
            {
                throw new IOException("no such resource: " + location);
            }

            return new IResource()
            {
                @Override
                public ResourceLocation getResourceLocation()
                {
                    return location;
                }

                @Override
                public InputStream getInputStream()
                {
                    return new ByteArrayInputStream(bytes);
                }

                @Override
                public boolean hasMetadata()
                {
                    return false;
                }

                @Override
                public <T extends net.minecraft.client.resources.data.IMetadataSection> T getMetadata(String sectionName)
                {
                    return null;
                }

                @Override
                public String getResourcePackName()
                {
                    return "fake";
                }

                @Override
                public void close()
                {
                    closes.incrementAndGet();
                }
            };
        }

        @Override
        public List<IResource> getAllResources(ResourceLocation location) throws IOException
        {
            return List.of(getResource(location));
        }
    }

    private static byte[] png(int size, int colour) throws IOException
    {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);

        for (int y = 0; y < size; y++)
        {
            for (int x = 0; x < size; x++)
            {
                image.setRGB(x, y, colour + x * 3 + y * 5);
            }
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    private static List<ResourceLocation> fill(FakeManager manager, int count) throws IOException
    {
        List<ResourceLocation> locations = new ArrayList<>();

        for (int i = 0; i < count; i++)
        {
            ResourceLocation location = new ResourceLocation("test", "textures/sprite" + i);
            manager.sprites.put(location, png(8 + i % 5, 0x7F000000 + i));
            locations.add(location);
        }

        return locations;
    }

    @Test
    public void everySpriteComesBackInTheOrderItWasAskedFor() throws Exception
    {
        FakeManager manager = new FakeManager();
        List<ResourceLocation> locations = fill(manager, 200);

        SpritePrefetch.start(manager, locations, 4, BLEND);

        try
        {
            for (ResourceLocation location : locations)
            {
                SpritePrefetch.Prefetched prefetched = SpritePrefetch.take(location);

                Assertions.assertNotNull(prefetched, "prefetched sprite was not served: " + location);
                Assertions.assertArrayEquals(PngDecoder.decode(manager.sprites.get(location)).pixels(), prefetched.pixels());
            }
        }
        finally
        {
            SpritePrefetch.stop();
        }

        Assertions.assertEquals(locations.size(), manager.reads.get(), "each sprite should be read exactly once");
        Assertions.assertEquals(locations.size(), manager.closes.get(), "every resource the prefetch opened is closed");
    }

    @Test
    public void theMipLevelsComeBackWithThePixels() throws Exception
    {
        FakeManager manager = new FakeManager();
        List<ResourceLocation> locations = fill(manager, 8);

        SpritePrefetch.start(manager, locations, 4, BLEND);

        try
        {
            for (ResourceLocation location : locations)
            {
                SpritePrefetch.Prefetched prefetched = SpritePrefetch.take(location);

                Assertions.assertNotNull(prefetched);
                Assertions.assertNotNull(prefetched.mipmaps(), "no mip levels were made for " + location);
                Assertions.assertEquals(1, prefetched.mipmaps().length, "a square sprite is one frame");

                int[][] expected = net.minecraftforge.client.textures.Mipmaps.generate(4, prefetched.width(),
                    new int[][]{prefetched.pixels()}, BLEND);

                for (int level = 1; level <= 4; level++)
                {
                    Assertions.assertArrayEquals(expected[level], prefetched.mipmaps()[0][level - 1],
                        "level " + level + " of " + location);
                }
            }
        }
        finally
        {
            SpritePrefetch.stop();
        }
    }

    @Test
    public void aSpriteThePrefetchCouldNotReadFallsBack() throws Exception
    {
        FakeManager manager = new FakeManager();
        List<ResourceLocation> locations = fill(manager, 8);
        ResourceLocation broken = new ResourceLocation("test", "textures/broken");
        manager.sprites.put(broken, new byte[]{1, 2, 3});
        locations.add(2, broken);

        SpritePrefetch.start(manager, locations, 4, BLEND);

        try
        {
            Assertions.assertNull(SpritePrefetch.take(broken), "an undecodable sprite must be left to the caller");

            for (ResourceLocation location : locations)
            {
                if (!location.equals(broken))
                {
                    Assertions.assertNotNull(SpritePrefetch.take(location));
                }
            }
        }
        finally
        {
            SpritePrefetch.stop();
        }
    }

    @Test
    public void aSpriteAskedForBeforeTheWindowReachedItIsNotReadTwice() throws Exception
    {
        FakeManager manager = new FakeManager();
        List<ResourceLocation> locations = fill(manager, 400); // more than the window holds

        SpritePrefetch.start(manager, locations, 4, BLEND);

        try
        {
            // A sprite is asked for after the sprites that depend on it, so the loader can ask for one far ahead of
            // where the window is. The caller decodes that one.
            ResourceLocation dependency = locations.get(350);
            Assertions.assertNull(SpritePrefetch.take(dependency), "a sprite the window has not reached is left to the caller");

            for (ResourceLocation location : locations)
            {
                if (!location.equals(dependency))
                {
                    Assertions.assertNotNull(SpritePrefetch.take(location), "the window should be ahead of the caller: " + location);
                }
            }
        }
        finally
        {
            SpritePrefetch.stop();
        }

        Assertions.assertEquals(locations.size() - 1, manager.reads.get(),
                "the file of the sprite the caller decoded must not be read again");
    }

    @Test
    public void spritesThatWereNeverPrefetchedAreNotInvented() throws Exception
    {
        FakeManager manager = new FakeManager();
        SpritePrefetch.start(manager, fill(manager, 4), 4, BLEND);

        try
        {
            Assertions.assertNull(SpritePrefetch.take(new ResourceLocation("test", "textures/unknown")));
        }
        finally
        {
            SpritePrefetch.stop();
        }

        Assertions.assertNull(SpritePrefetch.take(new ResourceLocation("test", "textures/unknown")),
                "outside a load there is nothing to ask");
    }
}
