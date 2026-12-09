package net.minecraft.client.renderer.texture;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Applying a cached layout has to be stricter than producing one: a layout that does not describe
 * this exact set of sprites must be refused, because half a match means sprites drawn over each
 * other.
 */
public class StitcherLayoutTest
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

    private static Map<String, int[]> layout()
    {
        Map<String, int[]> positions = new HashMap<>();
        positions.put("a", new int[]{0, 0, 16, 16});
        positions.put("b", new int[]{16, 0, 32, 32});
        return positions;
    }

    private static Stitcher stitcher()
    {
        Stitcher stitcher = new Stitcher(128, 128, 0, 0);
        stitcher.addSprite(new TestSprite("a", 16, 16));
        stitcher.addSprite(new TestSprite("b", 32, 32));
        return stitcher;
    }

    @Test
    public void aMatchingLayoutIsApplied()
    {
        Stitcher stitcher = stitcher();

        Assertions.assertTrue(stitcher.applyLayout(layout(), 64, 64));
        Assertions.assertEquals(64, stitcher.getCurrentWidth());
        Assertions.assertEquals(64, stitcher.getCurrentHeight());

        Map<String, int[]> placed = new HashMap<>();
        for (TextureAtlasSprite sprite : stitcher.getStichSlots())
        {
            placed.put(sprite.getIconName(), new int[]{sprite.getOriginX(), sprite.getOriginY()});
        }

        Assertions.assertArrayEquals(new int[]{0, 0}, placed.get("a"));
        Assertions.assertArrayEquals(new int[]{16, 0}, placed.get("b"));
    }

    @Test
    public void whatStitchingRecordsCanBeAppliedAgainWithMipmaps()
    {
        // Sizes that are not a whole mipmap edge: the packing pads 20x12 up to 32x16 at four levels. Recording the
        // sprite's own size here made every launch repack, because applyLayout compared the padded size.
        Stitcher first = new Stitcher(128, 128, 0, 4);
        first.addSprite(new TestSprite("odd", 20, 12));
        first.addSprite(new TestSprite("even", 16, 16));
        first.doStitch();

        Map<String, int[]> recorded = first.layout();
        Assertions.assertEquals(2, recorded.size());
        Assertions.assertTrue(recorded.get("odd")[2] == 32 || recorded.get("odd")[3] == 32,
                "the recorded rectangle is the padded one");
        Assertions.assertTrue(recorded.get("even")[2] == 16 || recorded.get("even")[3] == 16);

        Stitcher second = new Stitcher(128, 128, 0, 4);
        second.addSprite(new TestSprite("odd", 20, 12));
        second.addSprite(new TestSprite("even", 16, 16));

        Assertions.assertTrue(second.applyLayout(recorded, first.getCurrentWidth(), first.getCurrentHeight()),
                "the layout a stitched atlas records has to describe that atlas");
    }

    @Test
    public void aLayoutForOtherSpritesIsRefused()
    {
        Map<String, int[]> wrongSize = layout();
        wrongSize.put("b", new int[]{16, 0, 16, 16});
        Assertions.assertFalse(stitcher().applyLayout(wrongSize, 64, 64), "a sprite changed size");

        Map<String, int[]> missing = layout();
        missing.remove("b");
        Assertions.assertFalse(stitcher().applyLayout(missing, 64, 64), "a sprite is missing");
    }

    @Test
    public void aLayoutWithSpritesThatAreGoneLeavesHoles()
    {
        // A mod that registered a sprite last launch and not this one: the holes are wasted space, not a reason
        // to pack everything again, as long as the waste is bounded.
        Map<String, int[]> extra = layout();
        extra.put("c", new int[]{48, 0, 16, 16});
        Assertions.assertTrue(stitcher().applyLayout(extra, 64, 64));

        Map<String, int[]> mostlyWaste = layout();
        mostlyWaste.put("c", new int[]{48, 0, 16, 16});
        mostlyWaste.put("d", new int[]{32, 32, 32, 32});
        mostlyWaste.put("e", new int[]{0, 32, 32, 32});
        Assertions.assertFalse(stitcher().applyLayout(mostlyWaste, 64, 64),
            "a layout that wastes most of the atlas keeps a bigger atlas than this run needs");
    }

    @Test
    public void aLayoutThatDoesNotFitIsRefused()
    {
        Map<String, int[]> outside = layout();
        outside.put("b", new int[]{48, 0, 32, 32});
        Assertions.assertFalse(stitcher().applyLayout(outside, 64, 64), "the sprite ends past the atlas");

        Map<String, int[]> negative = layout();
        negative.put("a", new int[]{-1, 0, 16, 16});
        Assertions.assertFalse(stitcher().applyLayout(negative, 64, 64));

        Assertions.assertFalse(stitcher().applyLayout(layout(), 48, 64), "the atlas is not a power of two");
        Assertions.assertFalse(stitcher().applyLayout(layout(), 0, 64));
    }
}
