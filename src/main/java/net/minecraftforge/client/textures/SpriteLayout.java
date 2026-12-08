package net.minecraftforge.client.textures;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32C;

import javax.annotation.Nullable;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * Where a previous run put the sprites of an atlas, so this run does not have to pack them again.
 *
 * <p>Packing is the expensive half of stitching: {@code Stitcher.Slot.addSlot} marks every cell of every sprite in
 * a grid, and on a measured pack that was 2.3 s of a 48 s start. The result it computes is not special - any
 * assignment that gives every sprite a free rectangle of its own size inside the atlas draws the same picture - so
 * the assignment is worth keeping.
 *
 * <p>The key covers exactly what the packing depends on: the atlas, the sprites and their sizes, and the two limits
 * they were packed under. Two runs with the same sprites in a different order produce different layouts, and both are
 * correct, so the key is order independent: what has to match is the set.
 */
@SideOnly(Side.CLIENT)
public final class SpriteLayout
{
    private static final int MAGIC = 0x534C; // 'SL'
    // 2: rectangles are the packed (mipmap padded, possibly turned) ones, not the sprite's own size
    private static final int REV = 2;

    private final int width;
    private final int height;
    private final Map<String, int[]> positions;

    private SpriteLayout(int width, int height, Map<String, int[]> positions)
    {
        this.width = width;
        this.height = height;
        this.positions = positions;
    }

    public int width()
    {
        return this.width;
    }

    public int height()
    {
        return this.height;
    }

    /** sprite name to {x, y, width, height}. */
    public Map<String, int[]> positions()
    {
        return this.positions;
    }

    /**
     * A fingerprint of what the packing depends on: the atlas, the sprites with their sizes, and the limits.
     *
     * <p>Not cryptographic on purpose - a collision can only produce a layout that {@code Stitcher.applyLayout}
     * rejects, because that checks every name and size again.
     */
    public static long key(String atlas, Collection<TextureAtlasSprite> sprites, int maxWidth, int maxHeight, int mipmapLevels)
    {
        String[] entries = new String[sprites.size()];
        int at = 0;

        for (TextureAtlasSprite sprite : sprites)
        {
            entries[at++] = sprite.getIconName() + '|' + sprite.getIconWidth() + 'x' + sprite.getIconHeight();
        }

        Arrays.sort(entries);

        // FNV-1a, 64 bit: nothing here needs to resist an adversary, and a collision only produces a layout that
        // Stitcher.applyLayout rejects after checking every name and size again.
        long hash = 0xCBF29CE484222325L;
        hash = fnv(hash, Integer.toString(maxWidth));
        hash = fnv(hash, "x");
        hash = fnv(hash, Integer.toString(maxHeight));
        hash = fnv(hash, "|");
        hash = fnv(hash, Integer.toString(mipmapLevels));
        hash = fnv(hash, "|");
        hash = fnv(hash, atlas);

        for (String entry : entries)
        {
            hash = fnv(hash, "|");
            hash = fnv(hash, entry);
        }

        return hash;
    }

    private static long fnv(long hash, String text)
    {
        for (int i = 0; i < text.length(); i++)
        {
            char c = text.charAt(i);
            hash = fnv(hash, (byte) (c >>> 8));
            hash = fnv(hash, (byte) c);
        }

        return hash;
    }

    private static long fnv(long hash, byte b)
    {
        return (hash ^ (b & 0xFF)) * 0x100000001B3L;
    }

    @Nullable
    public static SpriteLayout load(File dir, long key)
    {
        return load(dir.toPath().resolve(Long.toHexString(key) + ".layout"));
    }

    /**
     * The layouts that are still around, newest first. A run whose sprites changed only slightly can use the
     * previous one, so the caller tries them in order instead of looking up one key.
     */
    public static List<Path> candidates(File dir)
    {
        File[] files = dir.listFiles((d, name) -> name.endsWith(".layout"));

        if (files == null)
        {
            return List.of();
        }

        List<Path> paths = new java.util.ArrayList<>(files.length);

        for (File file : files)
        {
            paths.add(file.toPath());
        }

        paths.sort((a, b) -> Long.compare(lastModified(b), lastModified(a)));
        return paths;
    }

    private static long lastModified(Path path)
    {
        try
        {
            return Files.getLastModifiedTime(path).toMillis();
        }
        catch (IOException e)
        {
            return Long.MAX_VALUE;
        }
    }

    /** The key a stored layout was written under, or -1 when the name is not one this code wrote. */
    public static long keyOf(Path file)
    {
        String name = file.getFileName().toString();

        if (!name.endsWith(".layout"))
        {
            return -1;
        }

        try
        {
            return Long.parseUnsignedLong(name.substring(0, name.length() - ".layout".length()), 16);
        }
        catch (NumberFormatException e)
        {
            return -1;
        }
    }

    @Nullable
    public static SpriteLayout load(Path file)
    {
        if (!Files.isRegularFile(file))
        {
            return null;
        }

        try
        {
            byte[] bytes = Files.readAllBytes(file);

            if (bytes.length < 12)
            {
                return null;
            }

            CRC32C crc = new CRC32C();
            crc.update(bytes, 0, bytes.length - 4);
            int stored = (bytes[bytes.length - 4] & 0xFF) << 24 | (bytes[bytes.length - 3] & 0xFF) << 16
                | (bytes[bytes.length - 2] & 0xFF) << 8 | (bytes[bytes.length - 1] & 0xFF);

            if ((int) crc.getValue() != stored)
            {
                return null;
            }

            try (DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(bytes, 0, bytes.length - 4)))
            {
                if (in.readUnsignedShort() != MAGIC || in.readUnsignedByte() != REV)
                {
                    return null;
                }

                int width = in.readUnsignedShort();
                int height = in.readUnsignedShort();
                int count = in.readUnsignedShort();
                Map<String, int[]> positions = new HashMap<>(count * 2);

                for (int i = 0; i < count; i++)
                {
                    String name = in.readUTF();
                    positions.put(name, new int[]{in.readUnsignedShort(), in.readUnsignedShort(), in.readUnsignedShort(), in.readUnsignedShort()});
                }

                return new SpriteLayout(width, height, positions);
            }
        }
        catch (IOException | RuntimeException e)
        {
            return null;
        }
    }

    public static void store(File dir, long key, int width, int height, Map<String, int[]> positions)
    {
        try
        {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(positions.size() * 32 + 64);

            try (DataOutputStream out = new DataOutputStream(bytes))
            {
                out.writeShort(MAGIC);
                out.writeByte(REV);
                out.writeShort(width);
                out.writeShort(height);
                out.writeShort(positions.size());

                for (Map.Entry<String, int[]> entry : positions.entrySet())
                {
                    int[] position = entry.getValue();
                    out.writeUTF(entry.getKey());
                    out.writeShort(position[0]);
                    out.writeShort(position[1]);
                    out.writeShort(position[2]);
                    out.writeShort(position[3]);
                }
            }

            byte[] body = bytes.toByteArray();
            CRC32C crc = new CRC32C();
            crc.update(body, 0, body.length);

            Files.createDirectories(dir.toPath());
            Path file = dir.toPath().resolve(Long.toHexString(key) + ".layout");
            Path temp = dir.toPath().resolve(Long.toHexString(key) + ".layout.tmp");

            try (java.io.OutputStream out = Files.newOutputStream(temp))
            {
                out.write(body);
                int value = (int) crc.getValue();
                out.write(new byte[]{(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value});
            }

            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        catch (IOException | RuntimeException e)
        {
            // A cache that cannot be written is not a reason to fail a launch.
        }
    }
}