package net.minecraftforge.client.textures;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nullable;

import net.minecraft.client.renderer.texture.PngSizeInfo;import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Turns sprite PNGs into ARGB arrays on worker threads while the main thread does the rest of the
 * per-sprite work.
 *
 * <p>Decoding is the largest single block of texture loading and it is pure CPU on private data: a
 * measured start spent about 3.7 s of the main thread decoding and converting 7k sprites while
 * eleven cores sat idle. What has to stay on the main thread is the resource stack, so the
 * compressed bytes are read here and the workers only turn them into pixels.
 *
 * <p>The mip levels are made here too, for the same reason and from the same pixels: on a later
 * measured start they were another 0.3 s of the main thread.
 *
 * <p>The window is what keeps this honest. Decoded pixels are far larger than the PNGs they came
 * from, so only a bounded number of them may exist ahead of the main thread - bounded both in
 * count and in pixels, because one animated strip can be bigger than a hundred ordinary sprites.
 *
 * <p>The window walks the listed order and never turns back. A sprite that is asked for before the
 * window has reached it is left to the caller and remembered, so that the window does not later
 * decode a file nobody will ask for again: those would hold the pixel budget forever.
 */
@SideOnly(Side.CLIENT)
public final class SpritePrefetch implements AutoCloseable
{
    /** How many sprites may be decoded ahead of the main thread. */
    private static final int WINDOW = 256;

    /** ...and how many pixels those may hold together: 16M pixels is 64 MB of ARGB, a third again with their mip levels. */
    private static final long WINDOW_PIXELS = 16L << 20;

    /** Set while an atlas is loading; the sprite code asks this for its pixels. */
    private static SpritePrefetch current;

    /** Not FML's logger: its lines stop once log4j is reconfigured, which is before the atlas loads. */
    private static final Logger LOGGER = LogManager.getLogger();

    /**
     * What a worker hands back.
     *
     * @param mipmaps the levels below the first one of every frame of the image, or {@code null} when there are none
     *                to make; the first level is {@code pixels} itself
     */
    public record Prefetched(int width, int height, int[] pixels, int[][][] mipmaps)
    {
    }

    private record Pending(Future<Prefetched> future, int pixels)
    {
    }

    private final IResourceManager manager;
    private final List<ResourceLocation> order;
    private final int mipmapLevels;
    private final Mipmaps.Blend blend;
    /** The size of every sprite whose file was read, so the caller does not have to ask for the file again. */
    private final Map<ResourceLocation, PngSizeInfo> sizes = new HashMap<>();
    private final Map<ResourceLocation, Pending> inFlight = new HashMap<>();
    /** Sprites the caller decoded itself because the window had not reached them; the window must not read them again. */
    private final Set<ResourceLocation> consumed = new HashSet<>();
    private final ExecutorService pool;
    private int cursor;
    private long inFlightPixels;
    private int submitted;
    private int unreadable;
    private int failed;
    private int hits;
    private int misses;

    private SpritePrefetch(IResourceManager manager, Collection<ResourceLocation> order, int mipmapLevels, Mipmaps.Blend blend)
    {
        this.manager = manager;
        this.order = new ArrayList<>(order);
        this.mipmapLevels = mipmapLevels;
        this.blend = blend;
        int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() - 2));
        this.pool = Executors.newFixedThreadPool(threads, new ThreadFactory()
        {
            private final AtomicInteger count = new AtomicInteger();

            @Override
            public Thread newThread(Runnable runnable)
            {
                Thread thread = new Thread(runnable, "Sprite decode #" + this.count.incrementAndGet());
                // A decode still queued when the game dies must not keep the JVM alive.
                thread.setDaemon(true);
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                return thread;
            }
        });
    }

    /**
     * Starts prefetching for an atlas load, in the order the sprites will be asked for.
     *
     * @param mipmapLevels how many levels below the first one the atlas wants
     * @param blend        what four colours of a mip level blend into, which is TextureUtil's: the workers make the
     *                     levels of several sprites at once, so it has to be safe to call from several threads
     */
    public static void start(IResourceManager manager, Collection<ResourceLocation> order, int mipmapLevels, Mipmaps.Blend blend)
    {
        stop();
        current = new SpritePrefetch(manager, order, mipmapLevels, blend);
        current.fill();
    }

    public static void stop()
    {
        SpritePrefetch previous = current;
        current = null;

        if (previous != null)
        {
            previous.close();
            // Worth one line: a prefetch that read nothing looks exactly like a prefetch that helped and is far
            // harder to explain from the outside.
            if (!previous.order.isEmpty())
            {
                LOGGER.info("Sprite prefetch: {} of {} sprites decoded ahead, {} hits, {} misses, {} unreadable, {} failed",
                    previous.submitted, previous.order.size(), previous.hits, previous.misses, previous.unreadable,
                    previous.failed);
            }
        }
    }

    /**
     * The size of a sprite whose file was read already.
     *
     * @return the size, or {@code null} when the file was not read yet
     */
    @Nullable
    public static PngSizeInfo size(ResourceLocation location)
    {
        SpritePrefetch prefetch = current;
        return prefetch == null ? null : prefetch.sizes.get(location);
    }

    /**
     * @return the pixels of {@code location} and the mip levels made from them if they were prefetched, or
     *         {@code null} when the caller should decode them itself - which is also what happens when decoding
     *         failed, so the error surfaces from the same place it always did.
     */
    @Nullable
    public static Prefetched take(ResourceLocation location)
    {
        SpritePrefetch prefetch = current;
        return prefetch == null ? null : prefetch.poll(location);
    }

    @Nullable
    private Prefetched poll(ResourceLocation location)
    {
        Pending pending = this.inFlight.remove(location);

        if (pending == null)
        {
            // The window has not reached this one - a sprite is asked for after the sprites that depend on it,
            // whatever the order they were listed in. The caller decodes it, and it is remembered here so the
            // window does not read and decode a file nobody will ask for again: those would sit in the window
            // holding the pixel budget, and the prefetch would stop submitting altogether.
            this.misses++;
            this.consumed.add(location);
            fill();
            return null;
        }

        this.hits++;
        this.inFlightPixels -= pending.pixels;
        // Refill before waiting: the bytes for the next sprites are read on this thread, so blocking first would
        // leave the workers idle for the duration of this decode.
        fill();

        try
        {
            return pending.future.get();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return null;
        }
        catch (ExecutionException e)
        {
            this.failed++;
            return null;
        }
    }

    /** Keeps the window full, reading the bytes here so the resource stack stays single threaded. */
    private void fill()
    {
        while (this.inFlight.size() < WINDOW && this.cursor < this.order.size())
        {
            ResourceLocation location = this.order.get(this.cursor);

            if (this.consumed.contains(location) || this.inFlight.containsKey(location))
            {
                this.cursor++;
                continue;
            }

            final byte[] png = read(location);

            if (png == null)
            {
                this.cursor++;
                this.unreadable++;
                continue; // the synchronous path will read it again and report whatever went wrong
            }

            int width = pngDimension(png, 16);
            int height = pngDimension(png, 20);
            long pixels = (long) width * height;

            if (width > 0 && height > 0)
            {
                // The size is in the header of the bytes that were read anyway, so the caller does not have to
                // ask for the file a second time to learn it.
                try
                {
                    this.sizes.put(location, new PngSizeInfo(new ByteArrayInputStream(png)));
                }
                catch (IOException e)
                {
                    // Not a PNG the size can be read from: the caller asks for the file itself.
                }
            }

            if (pixels > 0 && !this.inFlight.isEmpty() && this.inFlightPixels + pixels > WINDOW_PIXELS)
            {
                return; // wait for the main thread to consume some before taking this one on
            }

            this.cursor++;
            this.submitted++;
            this.inFlightPixels += pixels;
            this.inFlight.put(location, new Pending(this.pool.submit(() -> decode(png, this.mipmapLevels, this.blend)),
                (int) Math.min(pixels, Integer.MAX_VALUE)));
        }
    }

    /** Decodes the bytes and makes the mip levels, both on the calling thread. */
    private static Prefetched decode(byte[] png, int mipmapLevels, Mipmaps.Blend blend) throws IOException
    {
        PngDecoder.Decoded decoded = PngDecoder.decode(png);
        return new Prefetched(decoded.width(), decoded.height(), decoded.pixels(), mipmaps(decoded, mipmapLevels, blend));
    }

    /**
     * The levels below the first one for every frame of an image.
     *
     * <p>A sprite is square and an animation is a column of squares, so an image holds as many frames as it is tall
     * in widths. The first level of a frame is not kept: it is the pixels themselves, which the caller slices out of
     * the image on its own.
     */
    @Nullable
    private static int[][][] mipmaps(PngDecoder.Decoded decoded, int mipmapLevels, Mipmaps.Blend blend)
    {
        int width = decoded.width();
        int height = decoded.height();

        if (mipmapLevels <= 0 || width <= 0 || height < width)
        {
            return null;
        }

        int frames = height / width;
        int[][][] mipmaps = new int[frames][][];
        int[] pixels = decoded.pixels();

        for (int frame = 0; frame < frames; frame++)
        {
            int[] square = pixels;

            if (frames > 1)
            {
                square = new int[width * width];
                System.arraycopy(pixels, frame * square.length, square, 0, square.length);
            }

            int[][] levels = Mipmaps.generate(mipmapLevels, width, new int[][]{square}, blend);
            mipmaps[frame] = java.util.Arrays.copyOfRange(levels, 1, levels.length);
        }

        return mipmaps;
    }

    /** One dimension from the PNG header, or 0 when these bytes are not a PNG. */
    private static int pngDimension(byte[] png, int offset)
    {
        if (png.length < 24 || png[0] != (byte) 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G')
        {
            return 0;
        }

        int value = readInt(png, offset);
        return value > 0 ? value : 0;
    }

    private static int readInt(byte[] bytes, int offset)
    {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
            | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    @Nullable
    private byte[] read(ResourceLocation location)
    {
        IResource resource = null;

        try
        {
            resource = this.manager.getResource(location);
            InputStream stream = resource.getInputStream();

            try
            {
                return IOUtils.toByteArray(stream);
            }
            finally
            {
                stream.close();
            }
        }
        catch (IOException e)
        {
            return null;
        }
        finally
        {
            if (resource != null)
            {
                try
                {
                    resource.close();
                }
                catch (IOException ignored)
                {
                    // nothing is read from it any more
                }
            }
        }
    }

    @Override
    public void close()
    {
        this.inFlight.clear();
        this.consumed.clear();
        this.inFlightPixels = 0;
        this.pool.shutdownNow();
    }
}