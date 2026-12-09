package net.minecraftforge.client.textures;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * The mip levels of an ARGB image - the last thing done to a sprite before it is uploaded.
 *
 * <p>Kept apart from {@link net.minecraft.client.renderer.texture.TextureUtil} because that class touches GL while it
 * initialises, and this is the part worth running on a worker thread and worth testing on its own. It used to live
 * there, where the four colours of a blend were parked in a static array that a second thread would have overwritten
 * halfway through.
 */
@SideOnly(Side.CLIENT)
public final class Mipmaps
{
    private static final float[] COLOR_GAMMAS = new float[256];

    static
    {
        for (int i = 0; i < COLOR_GAMMAS.length; i++)
        {
            COLOR_GAMMAS[i] = (float) Math.pow(i / 255.0F, 2.2);
        }
    }

    private Mipmaps()
    {
    }

    /**
     * Makes the levels below the first one.
     *
     * @param levels how many levels below the first one to make
     * @param width  the width of the image at the first level
     * @param data   the pixels of the first level, and any level that is made already; it may hold fewer than
     *               {@code levels + 1} entries, and the missing ones are made
     * @return {@code levels + 1} levels, the first of which is {@code data[0]} itself
     */
    public static int[][] generate(int levels, int width, int[][] data)
    {
        int[][] result = new int[levels + 1][];
        result[0] = data[0];

        if (levels > 0)
        {
            boolean transparent = false;

            for (int i = 0; i < data[0].length; i++)
            {
                if (data[0][i] >> 24 == 0)
                {
                    transparent = true;
                    break;
                }
            }

            for (int level = 1; level <= levels; level++)
            {
                if (level < data.length && data[level] != null)
                {
                    result[level] = data[level];
                    continue;
                }

                int[] source = result[level - 1];
                int[] target = new int[source.length >> 2];
                int levelWidth = width >> level;

                if (levelWidth > 0)
                {
                    // A level that is forced past the size the image supports has no columns left to fill.
                    int levelHeight = target.length / levelWidth;
                    int stride = levelWidth << 1;

                    for (int y = 0; y < levelHeight; y++)
                    {
                        for (int x = 0; x < levelWidth; x++)
                        {
                            int i = 2 * (x + y * stride);
                            target[x + y * levelWidth] = blend(source[i], source[i + 1], source[i + stride], source[i + stride + 1], transparent);
                        }
                    }
                }

                result[level] = target;
            }
        }

        return result;
    }

    /** Four colours into one; a corner that is fully transparent is left out when the image has any of those. */
    private static int blend(int c0, int c1, int c2, int c3, boolean transparent)
    {
        if (transparent)
        {
            float alpha = 0.0F;
            float red = 0.0F;
            float green = 0.0F;
            float blue = 0.0F;

            if (c0 >> 24 != 0)
            {
                alpha += gamma(c0 >> 24);
                red += gamma(c0 >> 16);
                green += gamma(c0 >> 8);
                blue += gamma(c0);
            }

            if (c1 >> 24 != 0)
            {
                alpha += gamma(c1 >> 24);
                red += gamma(c1 >> 16);
                green += gamma(c1 >> 8);
                blue += gamma(c1);
            }

            if (c2 >> 24 != 0)
            {
                alpha += gamma(c2 >> 24);
                red += gamma(c2 >> 16);
                green += gamma(c2 >> 8);
                blue += gamma(c2);
            }

            if (c3 >> 24 != 0)
            {
                alpha += gamma(c3 >> 24);
                red += gamma(c3 >> 16);
                green += gamma(c3 >> 8);
                blue += gamma(c3);
            }

            alpha /= 4.0F;
            red /= 4.0F;
            green /= 4.0F;
            blue /= 4.0F;

            int a = (int) (Math.pow(alpha, 0.45454545454545453) * 255.0);
            int r = (int) (Math.pow(red, 0.45454545454545453) * 255.0);
            int g = (int) (Math.pow(green, 0.45454545454545453) * 255.0);
            int b = (int) (Math.pow(blue, 0.45454545454545453) * 255.0);

            if (a < 96)
            {
                a = 0;
            }

            return a << 24 | r << 16 | g << 8 | b;
        }

        return blendComponent(c0, c1, c2, c3, 24) << 24
            | blendComponent(c0, c1, c2, c3, 16) << 16
            | blendComponent(c0, c1, c2, c3, 8) << 8
            | blendComponent(c0, c1, c2, c3, 0);
    }

    /** One channel of four colours, blended in linear light. */
    private static int blendComponent(int c0, int c1, int c2, int c3, int shift)
    {
        float sum = gamma(c0 >> shift) + gamma(c1 >> shift) + gamma(c2 >> shift) + gamma(c3 >> shift);
        return (int) ((float) Math.pow(sum * 0.25, 0.45454545454545453) * 255.0);
    }

    private static float gamma(int component)
    {
        return COLOR_GAMMAS[component & 0xFF];
    }
}
