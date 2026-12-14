package net.minecraftforge.client.texture;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.util.Random;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraftforge.client.textures.ImagePixels;
import net.minecraftforge.client.textures.PngDecoder;

/**
 * Whatever the cheap path is for a type, it has to give what the colour model would have given: the reference is
 * BufferedImage.getRGB on the same image.
 */
public class ImagePixelsTest
{
    private static final int WIDTH = 37;
    private static final int HEIGHT = 23;

    private static int[] reference(BufferedImage image)
    {
        int[] argb = new int[image.getWidth() * image.getHeight()];
        image.getRGB(0, 0, image.getWidth(), image.getHeight(), argb, 0, image.getWidth());
        return argb;
    }

    private static BufferedImage filled(int type, Random random)
    {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, type);

        for (int y = 0; y < HEIGHT; y++)
        {
            for (int x = 0; x < WIDTH; x++)
            {
                image.setRGB(x, y, random.nextInt());
            }
        }

        return image;
    }

    private static void sameAsColorModel(BufferedImage image)
    {
        Assertions.assertArrayEquals(reference(image), ImagePixels.of(image),
            "type " + image.getType() + " differs from what getRGB returns");
    }

    @Test
    public void everyTypeImageIoHandsOutMatchesTheColorModel()
    {
        Random random = new Random(1234);

        for (int type : new int[]{BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_4BYTE_ABGR,
            BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_INT_ARGB_PRE,
            BufferedImage.TYPE_USHORT_565_RGB, BufferedImage.TYPE_3BYTE_BGR})
        {
            sameAsColorModel(filled(type, random));
        }
    }

    @Test
    public void anIndexedImageMatchesTheColorModel()
    {
        Random random = new Random(99);
        byte[] reds = new byte[256];
        byte[] greens = new byte[256];
        byte[] blues = new byte[256];
        byte[] alphas = new byte[256];
        random.nextBytes(reds);
        random.nextBytes(greens);
        random.nextBytes(blues);
        random.nextBytes(alphas);
        alphas[0] = 0;

        IndexColorModel palette = new IndexColorModel(8, 256, reds, greens, blues, alphas);
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_INDEXED, palette);

        for (int y = 0; y < HEIGHT; y++)
        {
            for (int x = 0; x < WIDTH; x++)
            {
                image.getRaster().setSample(x, y, 0, random.nextInt(256));
            }
        }

        sameAsColorModel(image);
    }

    @Test
    public void aPngReadBackThroughTheDecoderMatchesTheImageItWasWrittenFrom() throws Exception
    {
        Random random = new Random(7);
        BufferedImage image = filled(BufferedImage.TYPE_INT_ARGB, random);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);

        PngDecoder.Decoded decoded = PngDecoder.decode(bytes.toByteArray());

        Assertions.assertEquals(WIDTH, decoded.width());
        Assertions.assertEquals(HEIGHT, decoded.height());
        Assertions.assertArrayEquals(reference(image), decoded.pixels());
    }
}
