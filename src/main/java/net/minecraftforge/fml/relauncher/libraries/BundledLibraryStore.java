package net.minecraftforge.fml.relauncher.libraries;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;

import javax.annotation.Nullable;

import net.minecraftforge.common.ForgeEarlyConfig;
import net.minecraftforge.fml.common.discovery.JarDeclaration;

/**
 * Where a bundled library lives once it is a file: one directory outside every instance, named after what the
 * declaration says the library is and after what its bytes are.
 *
 * <p>A bundled library used to be either unpacked next to the mods - a copy per instance, in a directory the mods scan
 * reads - or served straight out of its parent jar through a class path entry of its own protocol, which made every
 * lookup that walked the class path ask about it and made the class path index depend on being able to model it. A
 * file in a directory nobody scans is neither: it reaches the class path the way any other jar does, and the index
 * reads it the way it reads any other jar.
 *
 * <p>The name carries the entry's checksum and size, both of which the parent jar's directory already holds, so the
 * same bytes are stored once however many instances or mods bundle them, and two jars that claim the same coordinates
 * for different bytes cannot end up sharing a file. Storing is a temporary file in the same directory followed by a
 * rename, so a reader never sees half a jar, and a file that is already there with the right size is used as it is.
 *
 * <p>Files nobody has asked for are removed: a jar that has not been used for {@value #UNUSED_DAYS} days, and a
 * temporary file left behind by a process that died, after a day.
 */
public final class BundledLibraryStore
{
    /**
     * {@code -Doutlands.nestedJars=extract} on the command line keeps the old behaviour of unpacking a library next to
     * the mods whatever the config says; without the property, {@code [early] sharedBundledLibraries} in
     * {@code forge.cfg} decides.
     */
    public static final String MODE_PROPERTY = "outlands.nestedJars";
    /** Where the store keeps its files; the user cache directory by default. */
    public static final String DIRECTORY_PROPERTY = "outlands.nestedJars.dir";

    private static final String EXTRACT = "extract";
    private static final int UNUSED_DAYS = 30;
    private static final Duration UNUSED_FOR = Duration.ofDays(UNUSED_DAYS);
    private static final Duration LEFTOVER_FOR = Duration.ofDays(1);
    private static final AtomicBoolean PRUNED = new AtomicBoolean();

    private BundledLibraryStore() {}

    /** @return whether bundled libraries are stored here rather than unpacked next to the mods */
    public static boolean shared()
    {
        String override = System.getProperty(MODE_PROPERTY);
        if (override != null && !override.isBlank())
        {
            return !EXTRACT.equalsIgnoreCase(override.trim());
        }
        return ForgeEarlyConfig.sharedBundledLibraries;
    }

    /** @return the mode this launch runs in, for a log line that says which one produced a report */
    public static String mode()
    {
        return shared() ? "shared" : EXTRACT;
    }

    /** @return the directory the files are kept in */
    public static File directory()
    {
        String override = System.getProperty(DIRECTORY_PROPERTY);
        if (override != null && !override.isBlank())
        {
            return new File(override.trim()).getAbsoluteFile();
        }
        return new File(cacheRoot(), "outlands/nested").getAbsoluteFile();
    }

    private static File cacheRoot()
    {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win"))
        {
            String local = System.getenv("LOCALAPPDATA");
            if (local != null && !local.isBlank())
            {
                return new File(local);
            }
        }
        else if (os.contains("mac") || os.contains("darwin"))
        {
            return new File(System.getProperty("user.home", "."), "Library/Caches");
        }
        else
        {
            String xdg = System.getenv("XDG_CACHE_HOME");
            if (xdg != null && !xdg.isBlank())
            {
                return new File(xdg);
            }
        }
        return new File(System.getProperty("user.home", "."), ".cache");
    }

    /**
     * @return the entry name inside {@code jar} for a declared path, or {@code null} when the jar has no such entry
     */
    @Nullable
    public static String entryInside(JarFile jar, String declaredPath)
    {
        if (jar.getJarEntry(declaredPath) != null)
        {
            return declaredPath;
        }
        String name = declaredPath.substring(declaredPath.lastIndexOf('/') + 1);
        for (String candidate : new String[] {"META-INF/libraries/" + name, "META-INF/jarjar/" + name})
        {
            if (jar.getJarEntry(candidate) != null)
            {
                return candidate;
            }
        }
        return null;
    }

    /**
     * @return the entry name inside {@code outerJar} for a declared path, or {@code null} when the jar has no such entry
     */
    @Nullable
    public static String entryInside(File outerJar, String declaredPath)
    {
        try (JarFile jar = new JarFile(outerJar))
        {
            return entryInside(jar, declaredPath);
        }
        catch (IOException e)
        {
            return null;
        }
    }

    /**
     * Stores the bundled jar {@code entry} of {@code jar}, unless the same bytes are there already.
     *
     * @param dep what the declaration says the library is, or {@code null} for a jar that only carries the legacy
     *            manifest flag and therefore names no coordinates
     * @return the file the library is stored as; the same bytes always give the same file
     * @throws IOException when the entry cannot be read, does not match what the parent jar's directory says about it,
     *                     or cannot be stored
     */
    public static File materialize(JarFile jar, JarEntry entry, @Nullable JarDeclaration.ContainedDep dep) throws IOException
    {
        Path directory = directory().toPath();
        Files.createDirectories(directory);

        long size = entry.getSize();
        long crc = entry.getCrc();
        byte[] preloaded = null;
        if (size < 0 || crc < 0)
        {
            // an entry the parent jar's directory says nothing about has to be read before it can be named
            preloaded = jar.getInputStream(entry).readAllBytes();
            size = preloaded.length;
            CRC32 computed = new CRC32();
            computed.update(preloaded);
            crc = computed.getValue();
        }

        Path target = directory.resolve(fileName(dep, entry, crc, size));
        if (isComplete(target, size))
        {
            touch(target);
            return target.toFile();
        }

        Path temp = Files.createTempFile(directory, target.getFileName().toString() + ".", ".tmp");
        try
        {
            CRC32 written = new CRC32();
            long bytes;
            try (InputStream in = preloaded == null ? jar.getInputStream(entry) : new ByteArrayInputStream(preloaded);
                 OutputStream out = new CheckedOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)), written))
            {
                bytes = in.transferTo(out);
            }
            if (bytes != size || written.getValue() != crc)
            {
                throw new IOException("Read " + bytes + " bytes with checksum " + Long.toHexString(written.getValue())
                        + " from " + entry.getName() + " of " + jar.getName() + ", expected " + size + " and "
                        + Long.toHexString(crc));
            }
            publish(temp, target, size);
        }
        catch (IOException | RuntimeException e)
        {
            Files.deleteIfExists(temp);
            throw e;
        }

        if (PRUNED.compareAndSet(false, true))
        {
            prune(directory);
        }
        return target.toFile();
    }

    /**
     * Moves a finished temporary file into place.
     *
     * <p>Another process storing the same bytes at the same time is not an error: the file it published is the file
     * this one would have published. A file that is there but has the wrong size is a leftover, and is replaced.
     */
    private static void publish(Path temp, Path target, long size) throws IOException
    {
        try
        {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        }
        catch (AtomicMoveNotSupportedException e)
        {
            Files.move(temp, target);
        }
        catch (FileAlreadyExistsException e)
        {
            if (!isComplete(target, size))
            {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                return;
            }
            Files.deleteIfExists(temp);
        }
    }

    private static boolean isComplete(Path target, long size)
    {
        try
        {
            return Files.isRegularFile(target) && Files.size(target) == size;
        }
        catch (IOException e)
        {
            return false;
        }
    }

    /** Marks a file as used, which is what keeps it out of the next sweep. */
    private static void touch(Path target)
    {
        try
        {
            Files.setLastModifiedTime(target, FileTime.from(Instant.now()));
        }
        catch (IOException ignored)
        {
            // a file that cannot be marked is still a file that can be used
        }
    }

    static String fileName(@Nullable JarDeclaration.ContainedDep dep, JarEntry entry, long crc, long size)
    {
        String base;
        if (dep != null && dep.id() != null && !dep.id().isBlank())
        {
            base = dep.id() + "-" + (dep.version() == null ? "" : dep.version());
        }
        else
        {
            String name = entry.getName();
            base = name.substring(name.lastIndexOf('/') + 1);
            if (base.endsWith(".jar"))
            {
                base = base.substring(0, base.length() - ".jar".length());
            }
        }

        StringBuilder safe = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++)
        {
            char c = base.charAt(i);
            boolean keep = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            safe.append(keep ? c : '_');
        }
        if (safe.length() > 96)
        {
            // long coordinates still have to fit a path; the checksum below is what keeps the name unique
            safe = new StringBuilder(safe.substring(0, 64) + "-" + Integer.toHexString(base.hashCode()));
        }
        return safe + "-" + Long.toHexString(crc) + "-" + size + ".jar";
    }

    /**
     * Removes what nobody uses: a jar that has not been asked for in {@value #UNUSED_DAYS} days, and a temporary file
     * older than a day. Best effort - a directory that cannot be swept is not a reason to fail a launch.
     */
    static void prune(Path directory)
    {
        Instant now = Instant.now();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory))
        {
            for (Path file : files)
            {
                String name = file.getFileName().toString();
                Duration age = Duration.between(Files.getLastModifiedTime(file).toInstant(), now);
                boolean unused = name.endsWith(".jar") && age.compareTo(UNUSED_FOR) > 0;
                boolean leftover = name.endsWith(".tmp") && age.compareTo(LEFTOVER_FOR) > 0;
                if (unused || leftover)
                {
                    Files.deleteIfExists(file);
                }
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // nothing here is worth a failed launch
        }
    }
}
