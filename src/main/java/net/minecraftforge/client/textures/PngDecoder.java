package net.minecraftforge.client.textures;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.imageio.ImageIO;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * Turns the bytes of a sprite PNG into the ARGB array every uploader and animator here works with.
 *
 * <p>Kept apart from {@link net.minecraft.client.renderer.texture.TextureUtil} because that class touches GL while it initialises, and this
 * is the part of texture loading worth testing on its own - it is the last half of decoding.
 */
@SideOnly(Side.CLIENT)
public final class PngDecoder
{
    /** Pixels together with the size they were decoded at, which is not always the size the sprite ends up. */
    public record Decoded(int width, int height, int[] pixels)
    {
    }

    private PngDecoder()
    {
    }

    /**
     * @throws IOException when the bytes are not an image ImageIO can read, which is what the callers already handle
     *                     as a broken or missing texture
     */
    public static Decoded decode(byte[] png) throws IOException
    {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));

        if (image == null)
        {
            throw new IOException("Not a readable image");
        }

        int width = image.getWidth();
        int height = image.getHeight();
        int[] argb = new int[width * height];
        image.getRGB(0, 0, width, height, argb, 0, width);
        return new Decoded(width, height, argb);
    }
}