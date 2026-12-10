package net.minecraftforge.fml.relauncher.libraries;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import javax.annotation.Nullable;

/**
 * Serves a jar that is bundled inside another jar straight to the class loader, so it never has to be written to disk.
 *
 * <p>Bundled libraries used to be extracted next to the mods and then referenced as files. That worked, but it left a
 * copy of somebody else's library on the player's disk, which then had to be matched to the mod that bundled it, kept in
 * step with it, and cleaned up when it changed - and every one of those steps is a place where the two can disagree.
 * A jar inside a jar is already a readable archive; the only thing missing was a URL scheme that can address it.
 *
 * <p>The scheme is {@code fmlnested:<outer jar>!/<entry>!/} - a base URL that ends in {@code !/}, exactly like
 * {@code jar:file:...!/} does, so the ordinary {@code URLClassLoader} can append resource names to it without knowing
 * anything about this class. Two things it cannot do, and neither matters for a library:
 *
 * <ul>
 *   <li><b>Directory listing.</b> A lookup by name works; {@code getResource("some/package/")} does not, because the
 *       generic URL loader appends names rather than listing them. Code that scans its own package would see nothing.</li>
 *   <li><b>{@code CodeSource} of the form {@code file:}.</b> {@code getProtectionDomain().getCodeSource().getLocation()}
 *       returns this URL, so a library that turns its own location into a {@link File} will fail. That is the one
 *       behaviour worth knowing about, and it is why extraction is still reachable via
 *       {@code -Doutlands.nestedJars=extract}.</li>
 * </ul>
 *
 * <p>File systems are cached per jar and never closed: a {@link Path} keeps working after its file system is closed only
 * until something reads it, at which point it throws {@link java.nio.file.ClosedFileSystemException}. Class loaders hold
 * URLs for the life of the process, so "the life of the process" is the only lifetime that cannot produce that.
 */
public final class NestedLibraryJars {

    /** The scheme of the URLs this class produces. */
    public static final String PROTOCOL = "fmlnested";

    /** Set to {@code extract} to go back to writing bundled libraries next to the mods. */
    private static final String MODE_PROPERTY = "outlands.nestedJars";

    private static final Handler HANDLER = new Handler();
    /** Entry lookups, keyed by jar and declared path. Content cannot change under a running game. */
    private static final Map<String, String> ENTRIES = new ConcurrentHashMap<>();

    /** Every jar that has been opened, by the key that names it: an outer jar, or an outer jar and the entry in it. */
    private static final Map<String, Opened> JARS = new ConcurrentHashMap<>();
    /** One lock per jar, so that two threads after the same jar open it once. */
    private static final Map<String, Object> OPENING = new ConcurrentHashMap<>();
    /** Jars may be opened at the same time; closing all of them has to wait until none is being opened. */
    private static final ReadWriteLock LIFECYCLE = new ReentrantReadWriteLock();

    private NestedLibraryJars() {}

    /** @return whether bundled libraries should be served from inside their parent jar rather than extracted */
    public static boolean enabled() {
        return !"extract".equalsIgnoreCase(System.getProperty(MODE_PROPERTY, "zipfs").trim());
    }

    /**
     * Builds the class path URL for a jar bundled inside {@code outerJar}.
     *
     * @param declaredPath the entry the declaration names; the {@code META-INF/libraries/} spelling of the same file is
     *                     tried too, because a manifest may name the entry either way
     * @return the URL, or {@code null} when {@code outerJar} does not contain that entry
     */
    @Nullable
    public static URL urlFor(File outerJar, String declaredPath) {
        String entry = entryInside(outerJar, declaredPath);
        if (entry == null) {
            return null;
        }
        try {
            String outerPath = outerJar.toURI().getRawPath();
            if (outerPath.length() >= 3 && outerPath.charAt(0) == '/' && outerPath.charAt(2) == ':') {
                outerPath = outerPath.substring(1);
            }
            return new URL(null, PROTOCOL + ":" + outerPath + "!/" + entry + "!/", HANDLER);
        } catch (MalformedURLException e) {
            return null;
        }
    }

    /**
     * @return the entry name inside {@code outerJar} for a declared path, or {@code null} when the jar has no such entry
     */
    @Nullable
    public static String entryInside(File outerJar, String declaredPath) {
        String key = outerJar.getAbsolutePath() + '|' + declaredPath;
        String cached = ENTRIES.get(key);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }

        String found = null;
        try (JarFile jar = new JarFile(outerJar)) {
            found = resolveEntry(jar, declaredPath);
        } catch (IOException e) {
            found = null;
        }
        ENTRIES.put(key, found == null ? "" : found);
        return found;
    }

    @Nullable
    private static String resolveEntry(JarFile jar, String declaredPath) {
        if (jar.getJarEntry(declaredPath) != null) {
            return declaredPath;
        }
        String name = declaredPath.substring(declaredPath.lastIndexOf('/') + 1);
        for (String candidate : new String[] {"META-INF/libraries/" + name, "META-INF/jarjar/" + name}) {
            if (jar.getJarEntry(candidate) != null) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Closes every cached file system, innermost first. Only a test needs this; the game keeps them for its whole life.
     *
     * <p>The order is not cosmetic: a nested jar's {@link Path} lives inside the parent's file system, so closing the
     * parent first makes zipfs throw {@link java.nio.file.ClosedFileSystemException} from {@code close()} itself, as it
     * tries to unregister a path it can no longer resolve. Bundled jars are therefore closed before the jars that hold
     * them, rather than in the order they were opened - which, now that jars are opened independently of each other,
     * is no longer an order that means anything.
     *
     * <p>A lookup that is already under way when this runs may fail on the file system it was using; the game never
     * calls it, and a test that does so while it is looking things up gets what it asked for.
     */
    public static void closeAll() {
        LIFECYCLE.writeLock().lock();
        try {
            for (boolean nested : new boolean[] {true, false}) {
                for (Opened opened : JARS.values()) {
                    if (opened.nested == nested) {
                        try {
                            opened.fileSystem.close();
                        } catch (IOException | RuntimeException ignored) {
                            // Best effort: nothing can be done about it here, and it must not hide the caller's own problem.
                        }
                    }
                }
            }
            JARS.clear();
            OPENING.clear();
            ENTRIES.clear();
        } finally {
            LIFECYCLE.writeLock().unlock();
        }
    }

    /**
     * @return the jar named by {@code key}, opening {@code jar} if this is the first time it is asked for
     *
     * <p>A jar that is open already costs a map lookup and nothing else. Every resource in every bundled library comes
     * through here, and a lock around the common case made the threads that load models and textures in parallel queue
     * behind each other - which is the whole point of loading them in parallel. Only the first caller for a jar waits,
     * and only for that jar.
     */
    private static Opened opened(String key, Path jar, boolean nested) throws IOException {
        Opened opened = JARS.get(key);
        if (opened != null) {
            return opened;
        }

        LIFECYCLE.readLock().lock();
        try {
            synchronized (OPENING.computeIfAbsent(key, k -> new Object())) {
                opened = JARS.get(key);
                if (opened == null) {
                    FileSystem fileSystem = FileSystems.newFileSystem(jar);
                    opened = new Opened(fileSystem, nested, nested ? EntryNames.of(fileSystem) : null);
                    JARS.put(key, opened);
                }
                return opened;
            }
        } finally {
            LIFECYCLE.readLock().unlock();
        }
    }

    /**
     * Reads {@code <outer jar>!/<entry>!/<resource>}.
     *
     * <p>Both levels go through zipfs, so the entry being read is decompressed exactly as the jar reader would do it and
     * nothing is copied to a temporary file on the way.
     */
    private static InputStream open(URL url) throws IOException {
        String path = url.getPath();
        int resourceAt = path.lastIndexOf("!/");
        int entryAt = path.indexOf("!/");
        if (resourceAt < 0 || entryAt < 0 || resourceAt == entryAt) {
            throw new IOException("Not a nested jar URL: " + url);
        }

        String outerFile = path.substring(0, entryAt);
        String entry = path.substring(entryAt + 2, resourceAt);
        String resource = path.substring(resourceAt + 2);
        if (resource.isEmpty()) {
            throw new IOException("Not a file inside a nested jar: " + url);
        }

        try {
            Opened outer = opened(outerFile, Path.of(outerFile), false);
            Path nestedJar = outer.fileSystem.getPath("/" + entry);
            Opened nested = opened(outerFile + "!/" + entry, nestedJar, true);

            if (!nested.entries.contains(resource)) {
                throw new NoEntry(resource, entry, outerFile);
            }

            // Read eagerly: the stream is handed to a class loader that may outlive this call and never close it, and a
            // FileSystem channel held open by an unclosed stream is worse than the bytes.
            return new java.io.ByteArrayInputStream(Files.readAllBytes(nested.fileSystem.getPath("/" + resource)));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // Anything else here means the file system layer refused the request - a corrupt jar, a provider that
            // cannot read this compression, or the ServiceLoader failure described in java.nio.file.FileSystem.
            throw new IOException("Could not read " + url, e);
        }
    }

    /** A handler instance is enough: {@link URL} resolves relative names against the base URL's own handler. */
    private static final class Handler extends URLStreamHandler {
        @Override
        protected URLConnection openConnection(URL url) {
            return new URLConnection(url) {
                @Override
                public void connect() {
                    connected = true;
                }

                @Override
                public InputStream getInputStream() throws IOException {
                    return open(url);
                }
            };
        }
    }

    /** A jar that has been opened: its file system, and - when it is a jar inside another - the names of its files. */
    private static final class Opened {
        private final FileSystem fileSystem;
        private final boolean nested;
        @Nullable
        private final EntryNames entries;

        private Opened(FileSystem fileSystem, boolean nested, @Nullable EntryNames entries) {
            this.fileSystem = fileSystem;
            this.nested = nested;
            this.entries = entries;
        }
    }

    /**
     * A lookup that found nothing in a bundled jar.
     *
     * <p>Walking a class path asks every bundled library for a name that most of them do not have, so this is the
     * common case rather than a fault, and it carries no stack trace: at the depth these are thrown from, filling one
     * in costs more than the lookup that led to it.
     */
    private static final class NoEntry extends IOException {
        private NoEntry(String resource, String entry, String outerFile) {
            super("No entry " + resource + " in " + entry + " inside " + outerFile);
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }

    /**
     * The names of the files in a bundled jar, as 64-bit hashes in an open-addressed table.
     *
     * <p>Asking the file system whether an entry is there costs an exception - zipfs builds a
     * {@link java.nio.file.NoSuchFileException} with the whole stack under it - and a class path walk asks every
     * bundled library for a name that most of them do not have. The names are read once, when the jar is opened, so
     * that such a miss is a probe in this table. Hashes rather than the names themselves: a pack holds hundreds of
     * thousands of these, and they are only ever compared for equality. A collision can only make the table claim an
     * entry that is not there, which then fails in the read exactly as it did before; an entry that is there is never
     * hidden.
     */
    private static final class EntryNames {
        private static final long EMPTY = 0L;

        private final long[] table;
        private final int mask;

        private EntryNames(long[] table) {
            this.table = table;
            this.mask = table.length - 1;
        }

        /** @return the names of the regular files in {@code fileSystem} */
        private static EntryNames of(FileSystem fileSystem) throws IOException {
            long[] names = new long[64];
            int size = 0;
            try (Stream<Path> files = Files.find(fileSystem.getPath("/"), Integer.MAX_VALUE, (path, attrs) -> attrs.isRegularFile())) {
                for (var it = files.iterator(); it.hasNext(); ) {
                    String name = it.next().toString();
                    if (size == names.length) {
                        names = Arrays.copyOf(names, size << 1);
                    }
                    names[size++] = hash(name.startsWith("/") ? name.substring(1) : name);
                }
            }

            int capacity = 16;
            while (capacity - (capacity >>> 2) < size) {
                capacity <<= 1;
            }
            long[] table = new long[capacity];
            int mask = capacity - 1;
            for (int i = 0; i < size; i++) {
                int at = (int) names[i] & mask;
                while (table[at] != EMPTY) {
                    at = (at + 1) & mask;
                }
                table[at] = names[i];
            }
            return new EntryNames(table);
        }

        /** @return whether the jar has a file called {@code name} */
        private boolean contains(String name) {
            long hash = hash(name);
            for (int at = (int) hash & mask; ; at = (at + 1) & mask) {
                long slot = table[at];
                if (slot == EMPTY) {
                    return false;
                }
                if (slot == hash) {
                    return true;
                }
            }
        }

        private static long hash(String name) {
            long hash = 0xcbf29ce484222325L;
            for (int i = 0, n = name.length(); i < n; i++) {
                hash = (hash ^ name.charAt(i)) * 0x100000001b3L;
            }
            hash ^= hash >>> 32;
            return hash == EMPTY ? 1L : hash;
        }
    }

    /** Exposed for the log line that names the mode, so a bug report says which one is in use. */
    public static String mode() {
        return enabled() ? "zipfs" : "extract";
    }
}
