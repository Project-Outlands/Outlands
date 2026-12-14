package net.minecraftforge.client.texture;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraftforge.client.textures.Mipmaps;

/**
 * The levels are made by a loop that belongs to no class in particular: what has to hold is that it fills the levels
 * the image supports and no more, keeps a level somebody already made, and blends through what it was given.
 */
public class MipmapsTest
{
    /** Not the game's blend: these tests are about the loop, and the blend is TextureUtil's. */
    private static final Mipmaps.Blend AVERAGE = (c0, c1, c2, c3, transparent) -> (c0 + c1 + c2 + c3) / 4;

    private static int[] image(int width, int height, int colour)
    {
        int[] pixels = new int[width * height];

        for (int i = 0; i < pixels.length; i++)
        {
            pixels[i] = colour + i;
        }

        return pixels;
    }

    @Test
    public void everyLevelIsAQuarterOfTheOneAbove()
    {
        int[] pixels = image(8, 8, 0xFF102030);
        int[][] levels = Mipmaps.generate(4, 8, new int[][]{pixels}, AVERAGE);

        Assertions.assertSame(pixels, levels[0], "the first level is the pixels themselves");
        Assertions.assertEquals(16, levels[1].length);
        Assertions.assertEquals(4, levels[2].length);
        Assertions.assertEquals(1, levels[3].length);
        Assertions.assertEquals(0, levels[4].length, "a level past what the image supports is empty");
    }

    @Test
    public void aLevelThatIsThereAlreadyIsKept()
    {
        int[] pixels = image(4, 4, 0xFF102030);
        int[] made = new int[]{1, 2, 3, 4};
        int[][] levels = Mipmaps.generate(2, 4, new int[][]{pixels, made}, AVERAGE);

        Assertions.assertSame(made, levels[1]);
        Assertions.assertEquals(1, levels[2].length);
    }

    @Test
    public void theBlendItIsGivenIsTheOneThatRuns()
    {
        // The game passes TextureUtil's blend, which is the one a mod replaces: a level made without it would look
        // right to this loop and wrong to whoever replaced the blend.
        AtomicInteger calls = new AtomicInteger();
        int[][] levels = Mipmaps.generate(2, 4, new int[][]{image(4, 4, 0xFF102030)},
            (c0, c1, c2, c3, transparent) ->
            {
                calls.incrementAndGet();
                return 0x5A5A5A5A;
            });

        Assertions.assertEquals(5, calls.get(), "four pixels of the second level and one of the third");

        for (int level = 1; level <= 2; level++)
        {
            for (int pixel : levels[level])
            {
                Assertions.assertEquals(0x5A5A5A5A, pixel, "level " + level + " was not made by the blend it was given");
            }
        }
    }

    @Test
    public void theBlendIsToldWhetherTheImageHasATransparentPixel()
    {
        // Vanilla's blend leaves a fully transparent corner out when the image has one anywhere, and it learns that
        // from this flag.
        Mipmaps.Blend tells = (c0, c1, c2, c3, transparent) -> transparent ? 1 : 0;
        int[] opaque = image(2, 2, 0xFF204060);

        Assertions.assertEquals(0, Mipmaps.generate(1, 2, new int[][]{opaque}, tells)[1][0], "an opaque image");

        int[] withOne = opaque.clone();
        withOne[3] = 0;

        Assertions.assertEquals(1, Mipmaps.generate(1, 2, new int[][]{withOne}, tells)[1][0], "an image with one");
    }
}
