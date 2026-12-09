package net.minecraftforge.client.textures;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The layout cache is only worth having if a key is a key: the same sprites in a different order
 * must hit, and anything that changes a size must miss. A file that was truncated or edited has to
 * read as a miss too - the alternative is sprites uploaded on top of each other.
 */
public class SpriteLayoutTest
{
    private static final class TestSprite extends TextureAtlasSprite
    {
        TestSprite(String name, int width, int height)
        {
            super(name);
            this.setIconWidth(width);
            this.setIconHeight(height);
        }
    }

    private static Map<String, int[]> positions()
    {
        Map<String, int[]> positions = new HashMap<>();
        positions.put("minecraft:blocks/stone", new int[]{0, 0, 16, 16});
        positions.put("minecraft:blocks/dirt", new int[]{16, 0, 16, 16});
        positions.put("minecraft:blocks/log_oak", new int[]{0, 16, 32, 32});
        return positions;
    }

    @Test
    public void theSameSpritesInAnotherOrderAreTheSameKey()
    {
        TestSprite stone = new TestSprite("minecraft:blocks/stone", 16, 16);
        TestSprite dirt = new TestSprite("minecraft:blocks/dirt", 16, 16);
        TestSprite log = new TestSprite("minecraft:blocks/log_oak", 32, 32);

        long one = SpriteLayout.key("textures", List.of(stone, dirt, log), 4096, 4096, 4);
        long other = SpriteLayout.key("textures", List.of(log, stone, dirt), 4096, 4096, 4);

        Assertions.assertEquals(one, other, "packing does not depend on the order the sprites are held in");
    }

    @Test
    public void aDifferentSizeOrAtlasIsADifferentKey()
    {
        TestSprite stone = new TestSprite("minecraft:blocks/stone", 16, 16);
        TestSprite bigger = new TestSprite("minecraft:blocks/stone", 32, 32);

        long base = SpriteLayout.key("textures", List.of(stone), 4096, 4096, 4);

        Assertions.assertNotEquals(base, SpriteLayout.key("textures", List.of(bigger), 4096, 4096, 4));
        Assertions.assertNotEquals(base, SpriteLayout.key("items", List.of(stone), 4096, 4096, 4));
        Assertions.assertNotEquals(base, SpriteLayout.key("textures", List.of(stone), 8192, 4096, 4));
        Assertions.assertNotEquals(base, SpriteLayout.key("textures", List.of(stone), 4096, 4096, 0));
    }

    @Test
    public void aStoredLayoutReadsBack(@TempDir Path dir) throws IOException
    {
        File cache = dir.toFile();
        Map<String, int[]> positions = positions();

        SpriteLayout.store(cache, 0x1234L, 128, 64, positions);
        SpriteLayout loaded = SpriteLayout.load(cache, 0x1234L);

        Assertions.assertNotNull(loaded);
        Assertions.assertEquals(128, loaded.width());
        Assertions.assertEquals(64, loaded.height());
        Assertions.assertEquals(positions.keySet(), loaded.positions().keySet());

        for (String name : positions.keySet())
        {
            Assertions.assertArrayEquals(positions.get(name), loaded.positions().get(name), name);
        }
    }

    @Test
    public void candidatesComeNewestFirstAndKnowTheirKey(@TempDir Path dir) throws IOException
    {
        SpriteLayout.store(dir.toFile(), 1L, 64, 64, positions());
        SpriteLayout.store(dir.toFile(), 2L, 64, 64, positions());
        Files.setLastModifiedTime(dir.resolve(Long.toHexString(1L) + ".layout"), java.nio.file.attribute.FileTime.fromMillis(1_000));
        Files.setLastModifiedTime(dir.resolve(Long.toHexString(2L) + ".layout"), java.nio.file.attribute.FileTime.fromMillis(2_000));

        List<Path> candidates = SpriteLayout.candidates(dir.toFile());

        Assertions.assertEquals(2, candidates.size());
        Assertions.assertEquals(2L, SpriteLayout.keyOf(candidates.get(0)), "the newest layout is tried first");
        Assertions.assertEquals(1L, SpriteLayout.keyOf(candidates.get(1)));
        Assertions.assertEquals(-1L, SpriteLayout.keyOf(dir.resolve("not-a-layout.txt")));
    }

    @Test
    public void aMissingOrDamagedFileIsAMiss(@TempDir Path dir) throws IOException
    {
        Assertions.assertNull(SpriteLayout.load(dir.toFile(), 7L), "nothing was stored for this key");

        SpriteLayout.store(dir.toFile(), 7L, 64, 64, positions());
        Path file = dir.resolve(Long.toHexString(7L) + ".layout");
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length / 2] ^= 0x5A;
        Files.write(file, bytes);

        Assertions.assertNull(SpriteLayout.load(dir.toFile(), 7L), "a damaged file must not be used");

        Files.write(file, new byte[]{1, 2, 3});
        Assertions.assertNull(SpriteLayout.load(dir.toFile(), 7L));
    }
}
