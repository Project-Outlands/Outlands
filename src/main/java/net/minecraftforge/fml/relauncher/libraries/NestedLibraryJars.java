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
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.annotation.Nullable;

import net.minecraftforge.fml.common.FMLLog;

import top.outlands.foundation.boot.ArchiveIndex;
import top.outlands.foundation.boot.ArchiveSet;
import top.outlands.foundation.boot.ClassPathIndex;
import top.outlands.foundation.boot.ClassPathSource;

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

    /** How many threads prepare the bundled libraries ahead of the first lookup; zero leaves every jar to that lookup. */
    private static final String PREWARM_PROPERTY = "outlands.nestedJars.prewarm";

    private static final Handler HANDLER = new Handler();
    /** Entry lookups, keyed by jar and declared path. Content cannot change under a running game. */
    private static final Map<String, String> ENTRIES = new ConcurrentHashMap<>();

    /** Every jar that has been opened, by the key that names it: an outer jar, or an outer jar and the entry in it. */
    private static final Map<String, Opened> JARS = new ConcurrentHashMap<>();
    /** What the bundled jars hold, by the same key; read from the outer jar, so that a miss opens nothing. */
    private static final Map<String, NestedIndex> INDEXES = new ConcurrentHashMap<>();
    /** One lock per jar, so that two threads after the same jar open it once. */
    private static final Map<String, Object> OPENING = new ConcurrentHashMap<>();
    /** Jars may be opened at the same time; closing all of them has to wait until none is being opened. */
    private static final ReadWriteLock LIFECYCLE = new ReentrantReadWriteLock();

    static {
        // A class path index has to know how to open an entry of this protocol before the first one is added to a
        // class path, or everything after it becomes unknown. Nothing can add one before urlFor has built it, and
        // building it initializes this class, so registering here is early enough.
        ClassPathIndex.registerSourceFactory(PROTOCOL, NestedLibraryJars::source);
    }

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
            INDEXES.clear();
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
                    opened = new Opened(fileSystem, nested);
                    JARS.put(key, opened);
                }
                return opened;
            }
        } finally {
            LIFECYCLE.readLock().unlock();
        }
    }

    /**
     * @return the bundled jar {@code url} names, as the class path index sees it, or null when the URL is not one
     *
     * <p>The index asks this when a class path entry of this protocol is added. Null makes the index treat the entry
     * as unknown, which is the lookup it had before anything was registered.
     */
    @Nullable
    public static ClassPathSource source(URL url) {
        Location location = parse(url);
        if (location == null || location.entry.isEmpty()) {
            return null;
        }
        try {
            return new NestedSource(url, index(location.outerFile, location.entry));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** @return how many file systems are open, which only a test that wants to see what a lookup opened needs */
    static int openFileSystems() {
        return JARS.size();
    }

    /**
     * Starts reading and opening the bundled libraries {@code mounted} names, on background threads.
     *
     * <p>Nothing needs them until a class or an asset is looked up, and the first lookup otherwise pays for its jar on
     * the thread that asks - the main one, in the middle of loading mods, where a measured start spent 56 s opening
     * them. A lookup that arrives before its jar is ready waits for that jar and nothing else.
     *
     * <p>The thread count is {@code outlands.nestedJars.prewarm}, two by default; zero does nothing and leaves every
     * jar to the lookup that first needs it. That is the switch for a pack that bundles libraries it never reads:
     * opening one writes a copy of it to disk, and a library nobody asks for never has to be opened at all.
     *
     * <p>Failures are logged and otherwise ignored: a library that cannot be opened here fails the same way when
     * something asks for it.
     */
    public static void prewarm(Collection<URL> mounted)
    {
        int threads;
        try
        {
            threads = Math.min(Integer.getInteger(PREWARM_PROPERTY, 2), 8);
        }
        catch (NumberFormatException e)
        {
            threads = 2;
        }

        if (threads <= 0 || mounted.isEmpty())
        {
            return;
        }

        ExecutorService pool = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "nested-jar-prewarm");
            thread.setDaemon(true);
            return thread;
        });
        for (URL url : mounted)
        {
            Location location = parse(url);
            if (location == null || location.entry.isEmpty())
            {
                continue;
            }
            pool.execute(() -> {
                try
                {
                    index(location.outerFile, location.entry);
                    Opened outer = opened(location.outerFile, Path.of(location.outerFile), false);
                    opened(location.outerFile + "!/" + location.entry, outer.fileSystem.getPath("/" + location.entry), true);
                }
                catch (IOException | RuntimeException e)
                {
                    FMLLog.log.warn("Could not prepare the bundled library {} of {}", location.entry, location.outerFile, e);
                }
            });
        }
        pool.shutdown();
    }

    /**
     * @return what the bundled jar {@code entry} of {@code outerFile} holds
     *
     * <p>Read from the outer jar, entry by entry, the first time the jar is asked about. A lookup is then a probe in
     * a table, and a jar nobody reads is never opened - which a walk over the class path, that asks every bundled
     * library for names most of them do not have, would otherwise do to all of them.
     */
    private static NestedIndex index(String outerFile, String entry) throws IOException {
        String key = outerFile + "!/" + entry;
        NestedIndex index = INDEXES.get(key);
        if (index != null) {
            return index;
        }

        LIFECYCLE.readLock().lock();
        try {
            synchronized (OPENING.computeIfAbsent(key, k -> new Object())) {
                index = INDEXES.get(key);
                if (index == null) {
                    index = NestedIndex.read(outerFile, entry);
                    INDEXES.put(key, index);
                }
                return index;
            }
        } finally {
            LIFECYCLE.readLock().unlock();
        }
    }

    /** The three parts of {@code <outer jar>!/<entry>!/<resource>}; the resource is empty for the class path root. */
    private record Location(String outerFile, String entry, String resource) {}

    @Nullable
    private static Location parse(URL url) {
        String path = url.getPath();
        int entryAt = path.indexOf("!/");
        if (entryAt < 0) {
            return null;
        }
        int resourceAt = path.lastIndexOf("!/");
        if (resourceAt == entryAt) {
            return path.endsWith("!/")
                    ? new Location(path.substring(0, entryAt), path.substring(entryAt + 2, path.length() - 2), "")
                    : null;
        }
        return new Location(path.substring(0, entryAt), path.substring(entryAt + 2, resourceAt),
                path.substring(resourceAt + 2));
    }

    /**
     * Reads {@code <outer jar>!/<entry>!/<resource>}.
     *
     * <p>The names come from the index, which is read from the outer jar; zipfs is only opened for a jar whose bytes
     * are actually read, so both levels are still decompressed exactly as the jar reader would do it and nothing is
     * copied to a temporary file on the way.
     */
    private static InputStream open(URL url) throws IOException {
        Location location = parse(url);
        if (location == null) {
            throw new IOException("Not a nested jar URL: " + url);
        }

        String outerFile = location.outerFile;
        String entry = location.entry;
        String resource = location.resource;
        if (resource.isEmpty()) {
            throw new IOException("Not a file inside a nested jar: " + url);
        }

        try {
            if (!index(outerFile, entry).names.contains(resource)) {
                throw new NoEntry(resource, entry, outerFile);
            }

            Opened outer = opened(outerFile, Path.of(outerFile), false);
            Opened nested = opened(outerFile + "!/" + entry, outer.fileSystem.getPath("/" + entry), true);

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

    /** A jar that has been opened: its file system, and whether it is one that lives inside another. */
    private static final class Opened {
        private final FileSystem fileSystem;
        private final boolean nested;

        private Opened(FileSystem fileSystem, boolean nested) {
            this.fileSystem = fileSystem;
            this.nested = nested;
        }
    }

    /** A bundled jar as the class path index sees it: what it holds comes from the index, the bytes from the jar. */
    private static final class NestedSource implements ClassPathSource {
        private final URL base;
        private final NestedIndex index;

        private NestedSource(URL base, NestedIndex index) {
            this.base = base;
            this.index = index;
        }

        @Override
        public List<String> packages() {
            return index.packages;
        }

        @Override
        public URL find(String path) {
            if (!index.names.contains(path)) {
                return null;
            }
            try {
                return new URL(base, path);
            } catch (MalformedURLException e) {
                return null;
            }
        }

        @Override
        public byte[] read(String path) throws IOException {
            URL url = find(path);
            if (url == null) {
                return null;
            }
            try (InputStream in = open(url)) {
                return in.readAllBytes();
            }
        }
    }

    /**
     * What a bundled jar holds: its file names as hashes, and the package directories they are in.
     *
     * <p>It is read from the outer jar, one entry at a time, so that asking a bundled jar for a name it does not have
     * - which a walk over the class path does for every library it passes - neither opens a file system nor builds an
     * exception. The names are hashes because a pack holds hundreds of thousands of them and they are only ever
     * compared for equality; the package directories, which a lookup has to be able to enumerate, are kept.
     */
    private static final class NestedIndex {
        private final EntryNames names;
        private final List<String> packages;

        private NestedIndex(EntryNames names, List<String> packages) {
            this.names = names;
            this.packages = packages;
        }

        private static NestedIndex read(String outerFile, String entry) throws IOException {
            // the class loader's own handle when it has one, so the outer jar is not opened a second time
            ArchiveIndex shared = ArchiveSet.classPath().of(Path.of(outerFile));
            JarFile outer = shared != null ? shared.jarFile() : new JarFile(outerFile);
            try (JarFile owned = shared == null ? outer : null) {
                JarEntry nestedEntry = outer.getJarEntry(entry);
                if (nestedEntry == null) {
                    throw new IOException("No entry " + entry + " in " + outerFile);
                }
                try (InputStream in = outer.getInputStream(nestedEntry); ZipInputStream nested = new ZipInputStream(in)) {
                    long[] hashes = new long[64];
                    int size = 0;
                    Set<String> packages = new LinkedHashSet<>();
                    for (ZipEntry file; (file = nested.getNextEntry()) != null; ) {
                        if (file.isDirectory()) {
                            continue;
                        }
                        String name = file.getName();
                        if (size == hashes.length) {
                            hashes = Arrays.copyOf(hashes, size << 1);
                        }
                        hashes[size++] = EntryNames.hash(name);
                        packages.add(packageOf(name));
                    }
                    return new NestedIndex(EntryNames.of(hashes, size), List.copyOf(packages));
                }
            }
        }

        private static String packageOf(String name) {
            int slash = name.lastIndexOf('/');
            return slash < 0 ? "" : name.substring(0, slash + 1);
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
     * <p>A collision can only make the table claim an entry that is not there, which then fails in the read exactly
     * as it did before; an entry that is there is never hidden.
     */
    private static final class EntryNames {
        private static final long EMPTY = 0L;

        private final long[] table;
        private final int mask;

        private EntryNames(long[] table) {
            this.table = table;
            this.mask = table.length - 1;
        }

        /** @return the names whose hashes are the first {@code size} of {@code hashes} */
        private static EntryNames of(long[] hashes, int size) {
            int capacity = 16;
            while (capacity - (capacity >>> 2) < size) {
                capacity <<= 1;
            }
            long[] table = new long[capacity];
            int mask = capacity - 1;
            for (int i = 0; i < size; i++) {
                int at = (int) hashes[i] & mask;
                while (table[at] != EMPTY) {
                    at = (at + 1) & mask;
                }
                table[at] = hashes[i];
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
