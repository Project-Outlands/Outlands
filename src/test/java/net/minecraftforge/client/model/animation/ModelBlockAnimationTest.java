package net.minecraftforge.client.model.animation;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

/**
 * The armature cache exists to stop asking for a file that is not there, once per model. What has to
 * hold is that a missing armature is remembered without inventing one, and that a reload forgets
 * every answer so a pack added in between is seen.
 */
public class ModelBlockAnimationTest
{
    private static final class FakeManager implements IResourceManager
    {
        final Map<ResourceLocation, String> files = new HashMap<>();
        final AtomicInteger lookups = new AtomicInteger();

        @Override
        public Set<String> getResourceDomains()
        {
            return Set.of("test");
        }

        @Override
        public IResource getResource(ResourceLocation location) throws IOException
        {
            this.lookups.incrementAndGet();
            String json = this.files.get(location);

            if (json == null)
            {
                throw new FileNotFoundException(location.toString());
            }

            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);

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
                }
            };
        }

        @Override
        public List<IResource> getAllResources(ResourceLocation location) throws IOException
        {
            return List.of(getResource(location));
        }
    }

    @BeforeEach
    public void reset()
    {
        ModelBlockAnimation.clearVanillaAnimationCache();
    }

    @Test
    public void aMissingArmatureIsAskedForOnce()
    {
        FakeManager manager = new FakeManager();
        ResourceLocation location = new ResourceLocation("test", "armatures/block/stone.json");

        ModelBlockAnimation first = ModelBlockAnimation.loadVanillaAnimation(manager, location);
        ModelBlockAnimation second = ModelBlockAnimation.loadVanillaAnimation(manager, location);

        Assertions.assertNotNull(first, "a model without an armature still gets an animation to use");
        Assertions.assertSame(first, second, "the answer should be the same object, not a fresh lookup");
        Assertions.assertEquals(1, manager.lookups.get(), "the resource stack should be walked once");
    }

    @Test
    public void anExistingArmatureIsReadOnce()
    {
        FakeManager manager = new FakeManager();
        ResourceLocation location = new ResourceLocation("test", "armatures/block/rune.json");
        manager.files.put(location, "{}");

        ModelBlockAnimation first = ModelBlockAnimation.loadVanillaAnimation(manager, location);
        ModelBlockAnimation second = ModelBlockAnimation.loadVanillaAnimation(manager, location);

        Assertions.assertNotNull(first);
        Assertions.assertSame(first, second);
        Assertions.assertEquals(1, manager.lookups.get());
    }

    @Test
    public void aReloadForgetsWhatWasMissing()
    {
        FakeManager manager = new FakeManager();
        ResourceLocation location = new ResourceLocation("test", "armatures/block/stone.json");

        Assertions.assertNotNull(ModelBlockAnimation.loadVanillaAnimation(manager, location));

        // The reload brings a pack that has the armature.
        manager.files.put(location, "{}");
        ModelBlockAnimation.clearVanillaAnimationCache();

        ModelBlockAnimation afterReload = ModelBlockAnimation.loadVanillaAnimation(manager, location);

        Assertions.assertEquals(2, manager.lookups.get(), "the reload has to look again");
        Assertions.assertSame(afterReload, ModelBlockAnimation.loadVanillaAnimation(manager, location));
    }
}
