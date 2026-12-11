package net.minecraftforge.client.textures;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * The mip levels of an ARGB image - the last thing done to a sprite before it is uploaded.
 *
 * <p>Kept apart from {@link net.minecraft.client.renderer.texture.TextureUtil} because that class touches GL while it
 * initialises, and this is the part worth running on a worker thread and worth testing on its own. The blend of four
 * colours is not here: it is {@code TextureUtil.blendColors}, which the caller passes in, so that whatever a mod put
 * there is what runs.
 */
@SideOnly(Side.CLIENT)
public final class Mipmaps
{
    /** Four colours into one; a corner that is fully transparent is left out when the image has any of those. */
    @FunctionalInterface
    public interface Blend
    {
        int blend(int c0, int c1, int c2, int c3, boolean transparent);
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
     * @param blend  what four colours of a level blend into, called once for every pixel of every level made
     * @return {@code levels + 1} levels, the first of which is {@code data[0]} itself
     */
    public static int[][] generate(int levels, int width, int[][] data, Blend blend)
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
                            target[x + y * levelWidth] = blend.blend(source[i], source[i + 1], source[i + stride], source[i + stride + 1], transparent);
                        }
                    }
                }

                result[level] = target;
            }
        }

        return result;
    }
}
