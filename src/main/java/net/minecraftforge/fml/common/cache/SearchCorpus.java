package net.minecraftforge.fml.common.cache;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import javax.annotation.Nullable;

/**
 * The strings the creative search indexes, remembered between launches.
 *
 * <p>A search tree indexes every item's tooltip, and a tooltip is not free: the search pass is a tooltip pass over
 * every item, and mods hang work off {@code ItemTooltipEvent} - on a measured pack, TheBetweenlands scans its
 * steeping pot recipes there for every stack. That pass only has to happen when the strings it produces could have
 * changed, which is what the key covers: the items, the language, and the versions of the mods that provide the
 * strings.
 *
 * <p>The file is the one entry of the cache that is not per jar and not per atlas generation, so it is written to a
 * fixed name under the cache root and simply replaced when the key no longer matches.
 */
public final class SearchCorpus {

    public static final String FILE = "search.corpus";

    private static final int MAGIC = 0x5343; // 'SC'
    private static final int REV = 1;

    private SearchCorpus() {
    }

    /** The instance-local corpus file; {@code null} when there is no game directory to cache under. */
    @Nullable
    public static Path file(@Nullable File gameDir) {
        return gameDir == null ? null : CacheLayout.instance(gameDir).namespace("search").resolve(FILE);
    }

    /**
     * A fingerprint of what a tooltip is made of: the language it is written in, and the versions of the mods that
     * write it.
     *
     * <p>The items themselves are not part of it, on purpose. The set of items a pack has is not the same from one
     * launch to the next - the client asks for the search trees twice, and more items are registered between the two
     * asks - so a key that covered them would miss on every launch and the corpus would never be used. A tooltip
     * says what the item and the mods say, and neither changes with the rest of the pack.
     *
     * @param language the language code the client is running in
     * @param mods     {@code modid@version} of every installed mod
     */
    public static long key(String language, List<String> mods) {
        List<String> versions = new ArrayList<>(mods);
        Collections.sort(versions);

        long hash = 0xCBF29CE484222325L;
        hash = fnv(hash, REV + "|" + language + "|" + versions.size());

        for (String version : versions) {
            hash = fnv(hash, version);
        }

        return hash;
    }

    private static long fnv(long hash, String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            hash = (hash ^ (c & 0xFF)) * 0x100000001B3L;
            hash = (hash ^ ((c >>> 8) & 0xFF)) * 0x100000001B3L;
        }
        return (hash ^ '|') * 0x100000001B3L;
    }

    /** The strings for each element, or {@code null} when there is no file, it was written for another key, or it
     *  cannot be read. */
    @Nullable
    public static Map<String, List<String>> load(Path file, long key) {
        if (!Files.isRegularFile(file)) {
            return null;
        }

        try {
            byte[] bytes = Files.readAllBytes(file);
            try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes)))) {
                if (in.readUnsignedShort() != MAGIC || in.readUnsignedByte() != REV || in.readLong() != key) {
                    return null;
                }

                int count = in.readInt();
                Map<String, List<String>> corpus = new HashMap<>(count * 2);

                for (int i = 0; i < count; i++) {
                    String element = in.readUTF();
                    int strings = in.readUnsignedShort();
                    List<String> lines = new ArrayList<>(strings);
                    for (int j = 0; j < strings; j++) {
                        lines.add(in.readUTF());
                    }
                    corpus.put(element, lines);
                }

                return corpus;
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    public static void store(Path file, long key, Map<String, List<String>> corpus) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 * 1024);
            try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
                out.writeShort(MAGIC);
                out.writeByte(REV);
                out.writeLong(key);
                out.writeInt(corpus.size());

                for (Map.Entry<String, List<String>> entry : corpus.entrySet()) {
                    out.writeUTF(cut(entry.getKey()));
                    out.writeShort(Math.min(entry.getValue().size(), 0xFFFF));
                    int written = 0;
                    for (String line : entry.getValue()) {
                        if (written++ == 0xFFFF) {
                            break;
                        }
                        out.writeUTF(cut(line));
                    }
                }
            }

            Files.createDirectories(file.toAbsolutePath().getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(temp, bytes.toByteArray());
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            // A cache that cannot be written is not a reason to fail anything.
        }
    }

    /** {@code writeUTF} takes 64k; a longer tooltip line carries nothing a search could use. */
    private static String cut(String text) {
        return text.length() <= 16384 ? text : text.substring(0, 16384);
    }
}
