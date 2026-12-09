package net.minecraftforge.client.textures;

import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * The ARGB pixels of an image, taken the cheap way for the types ImageIO hands out.
 *
 * <p>ImageIO reads PNGs into 4BYTE_ABGR, 3BYTE_BGR or indexed images, and {@link BufferedImage#getRGB} goes through
 * the colour model once per pixel for those: half a second of a measured start, on the main thread, converting the
 * textures of one mod. What is known about each type is used here instead, and {@code getRGB} is the fallback for
 * everything else - grey among it, because its colour space is not sRGB and the conversion is not a plain copy.
 */
@SideOnly(Side.CLIENT)
public final class ImagePixels
{
    private ImagePixels()
    {
    }

    /**
     * The pixels of an image as ARGB, one int per pixel, row after row.
     *
     * <p>For an image whose pixels are ints already the array is the image's own, so a caller that keeps it must not
     * write to it.
     */
    public static int[] of(BufferedImage image)
    {
        switch (image.getType())
        {
            case BufferedImage.TYPE_INT_ARGB:
                return packed(image, false);

            case BufferedImage.TYPE_INT_RGB:
                return packed(image, true);

            case BufferedImage.TYPE_4BYTE_ABGR:
                return interleaved(image, 4);

            case BufferedImage.TYPE_3BYTE_BGR:
                return interleaved(image, 3);

            case BufferedImage.TYPE_BYTE_INDEXED:
                return indexed(image);

            default:
                return throughColorModel(image);
        }
    }

    /** An image that keeps its pixels in an int per pixel: the ints are ARGB already, or RGB that needs an alpha. */
    private static int[] packed(BufferedImage image, boolean opaque)
    {
        if (!coversTheImage(image))
        {
            return throughColorModel(image);
        }

        int[] data = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();

        if (data.length != image.getWidth() * image.getHeight())
        {
            return throughColorModel(image);
        }

        if (!opaque)
        {
            return data;
        }

        int[] argb = new int[data.length];

        for (int i = 0; i < data.length; i++)
        {
            argb[i] = data[i] | 0xFF000000;
        }

        return argb;
    }

    /** An image that keeps its pixels in three or four bytes, blue first: a loop over the bytes is all it takes. */
    private static int[] interleaved(BufferedImage image, int bands)
    {
        ColorModel model = image.getColorModel();

        if (!coversTheImage(image) || !(model instanceof ComponentColorModel) || model.isAlphaPremultiplied()
            || !((ComponentColorModel) model).getColorSpace().isCS_sRGB())
        {
            return throughColorModel(image);
        }

        byte[] data = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        int[] argb = new int[image.getWidth() * image.getHeight()];

        if (data.length != argb.length * bands)
        {
            return throughColorModel(image);
        }

        if (bands == 4)
        {
            for (int i = 0, p = 0; i < argb.length; i++, p += 4)
            {
                argb[i] = (data[p] << 24) | ((data[p + 3] & 0xFF) << 16) | ((data[p + 2] & 0xFF) << 8) | (data[p + 1] & 0xFF);
            }
        }
        else
        {
            for (int i = 0, p = 0; i < argb.length; i++, p += 3)
            {
                argb[i] = 0xFF000000 | ((data[p + 2] & 0xFF) << 16) | ((data[p + 1] & 0xFF) << 8) | (data[p] & 0xFF);
            }
        }

        return argb;
    }

    /** An image that keeps one byte per pixel and a palette: every pixel is one lookup. */
    private static int[] indexed(BufferedImage image)
    {
        ColorModel model = image.getColorModel();

        if (!coversTheImage(image) || !(model instanceof IndexColorModel))
        {
            return throughColorModel(image);
        }

        IndexColorModel palette = (IndexColorModel) model;
        byte[] data = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        int[] argb = new int[image.getWidth() * image.getHeight()];

        if (data.length != argb.length)
        {
            return throughColorModel(image);
        }

        int[] colors = new int[256];
        int size = Math.min(palette.getMapSize(), colors.length);
        palette.getRGBs(colors);

        for (int i = 0; i < argb.length; i++)
        {
            int index = data[i] & 0xFF;
            argb[i] = index < size ? colors[index] : 0;
        }

        return argb;
    }

    /** Whether the image's buffer starts at the image's first pixel and is not a window into a bigger one. */
    private static boolean coversTheImage(BufferedImage image)
    {
        Raster raster = image.getRaster();
        return raster.getMinX() == 0 && raster.getMinY() == 0
            && raster.getSampleModelTranslateX() == 0 && raster.getSampleModelTranslateY() == 0;
    }

    private static int[] throughColorModel(BufferedImage image)
    {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] argb = new int[width * height];
        image.getRGB(0, 0, width, height, argb, 0, width);
        return argb;
    }
}
