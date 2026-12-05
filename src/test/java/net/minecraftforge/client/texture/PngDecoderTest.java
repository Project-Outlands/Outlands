package net.minecraftforge.client.texture;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.ToIntFunction;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraft.client.renderer.texture.PngDecoder;

/**
 * The prefetched pixels have to be the ones the old two-step path produced, for every PNG type a
 * resource pack can contain - a cache of the wrong pixels would look like a texture bug in some mod
 * and nowhere near this code.
 */
public class PngDecoderTest
{
    private static byte[] png(int type, ToIntFunction<Integer> colour, int width, int height) throws IOException
    {
        BufferedImage image = new BufferedImage(width, height, type);

        for (int y = 0; y < height; y++)
        {
            for (int x = 0; x < width; x++)
            {
                image.setRGB(x, y, colour.applyAsInt(y * width + x));
            }
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    private static int[] reference(byte[] png) throws IOException
    {
        BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(png));
        int[] argb = new int[image.getWidth() * image.getHeight()];
        image.getRGB(0, 0, image.getWidth(), image.getHeight(), argb, 0, image.getWidth());
        return argb;
    }

    private static void assertSameAsReference(byte[] png) throws IOException
    {
        PngDecoder.Decoded decoded = PngDecoder.decode(png);
        Assertions.assertArrayEquals(reference(png), decoded.pixels(), "pixels differ from the reference decode");
    }

    @Test
    public void argbImagesDecode() throws IOException
    {
        byte[] png = png(BufferedImage.TYPE_INT_ARGB, i -> 0x80010203 + i * 7, 16, 16);
        PngDecoder.Decoded decoded = PngDecoder.decode(png);

        Assertions.assertEquals(16, decoded.width());
        Assertions.assertEquals(16, decoded.height());
        Assertions.assertEquals(256, decoded.pixels().length);
        assertSameAsReference(png);
    }

    @Test
    public void opaqueAndIndexedImagesGetAnAlphaChannel() throws IOException
    {
        // The two types modded packs are mostly made of: 3 byte RGB and 8 bit palette.
        assertSameAsReference(png(BufferedImage.TYPE_3BYTE_BGR, i -> 0xFF000000 | (i * 1234567), 8, 8));
        assertSameAsReference(png(BufferedImage.TYPE_BYTE_INDEXED, i -> 0xFF000000 | (i * 977), 16, 16));
        assertSameAsReference(png(BufferedImage.TYPE_BYTE_GRAY, i -> 0xFF000000 | (i * 31), 16, 16));
    }

    @Test
    public void halfTransparentPixelsSurvive() throws IOException
    {
        byte[] png = png(BufferedImage.TYPE_INT_ARGB, i -> (i * 13) << 24 | (i * 3), 32, 32);
        assertSameAsReference(png);
    }

    @Test
    public void nonImagesAreRejected() {
        Assertions.assertThrows(IOException.class, () -> PngDecoder.decode(new byte[]{1, 2, 3, 4}));
    }
}
