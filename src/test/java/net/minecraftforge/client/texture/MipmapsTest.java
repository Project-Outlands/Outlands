package net.minecraftforge.client.texture;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraftforge.client.textures.Mipmaps;

/**
 * The mip levels are made on worker threads now, so what has to hold is that they come out the same whichever thread
 * makes them, and that a level somebody already made is not made again.
 */
public class MipmapsTest
{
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
        int[][] levels = Mipmaps.generate(4, 8, new int[][]{pixels});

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
        int[][] levels = Mipmaps.generate(2, 4, new int[][]{pixels, made});

        Assertions.assertSame(made, levels[1]);
        Assertions.assertEquals(1, levels[2].length);
    }

    @Test
    public void fourOpaqueCornersOfOneColourBlendToThatColour()
    {
        int colour = 0xFF204060;
        int[][] levels = Mipmaps.generate(1, 2, new int[][]{new int[]{colour, colour, colour, colour}});
        int blended = levels[1][0];

        for (int shift = 0; shift <= 24; shift += 8)
        {
            int channel = (blended >> shift) & 0xFF;
            int expected = (colour >> shift) & 0xFF;
            Assertions.assertTrue(Math.abs(channel - expected) <= 1,
                "channel " + (shift / 8) + " is " + channel + ", expected about " + expected);
        }
    }

    @Test
    public void aTransparentCornerIsLeftOutOfTheBlend()
    {
        int opaque = 0xFF204060;
        int[][] levels = Mipmaps.generate(1, 2, new int[][]{new int[]{opaque, opaque, opaque, 0}});
        int alpha = (levels[1][0] >> 24) & 0xFF;

        // Three corners of four count, and the blend is done in linear light, so the result is neither the alpha of
        // the opaque corners nor the plain average of four.
        Assertions.assertTrue(alpha > 0 && alpha < 255, "alpha of a three-corner blend is " + alpha);
    }

    @Test
    public void theLevelsAreTheSameWhicheverThreadMakesThem() throws Exception
    {
        // A transparent image is the case that used to park its four colours in a static array on the way through the
        // blend, which two threads would have overwritten for each other.
        int[] pixels = image(64, 64, 0x80204060);
        pixels[0] = 0;
        pixels[1000] = 0;
        int[][] expected = Mipmaps.generate(4, 64, new int[][]{pixels});

        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Callable<int[][]>> work = new ArrayList<>();

        for (int i = 0; i < 64; i++)
        {
            work.add(() -> Mipmaps.generate(4, 64, new int[][]{pixels}));
        }

        try
        {
            for (Future<int[][]> result : pool.invokeAll(work))
            {
                int[][] levels = result.get();

                for (int level = 0; level < expected.length; level++)
                {
                    Assertions.assertArrayEquals(expected[level], levels[level], "level " + level + " differs");
                }
            }
        }
        finally
        {
            pool.shutdownNow();
        }
    }
}
