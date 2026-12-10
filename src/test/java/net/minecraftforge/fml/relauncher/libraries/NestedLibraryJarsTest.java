package net.minecraftforge.fml.relauncher.libraries;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URISyntaxException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import top.outlands.foundation.boot.ClassPathIndex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers reading a bundled library straight out of its parent jar.
 *
 * <p>The alternative - extracting to disk first - works, but leaves a second copy of somebody else's library that has to
 * be matched to its bundler and kept in step with it. These cases pin the properties that make the substitute usable:
 * the URL behaves like a class path root, both spellings of the entry resolve, and a closed file system fails loudly
 * instead of returning stale bytes.
 */
class NestedLibraryJarsTest {

    @AfterEach
    void release() {
        NestedLibraryJars.closeAll();
        System.clearProperty("outlands.nestedJars");
        System.clearProperty("outlands.nestedJars.prewarm");
    }

    /** Builds {@code outer.jar} containing {@code inner.jar}, which itself contains {@code entries}. */
    private static Path outerWithInner(Path dir, String innerEntry, String... entries) throws IOException {
        Path inner = dir.resolve("inner.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(inner))) {
            for (int i = 0; i < entries.length; i += 2) {
                out.putNextEntry(new JarEntry(entries[i]));
                out.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }

        Path outer = dir.resolve("outer.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(outer))) {
            out.putNextEntry(new JarEntry(innerEntry));
            out.write(Files.readAllBytes(inner));
            out.closeEntry();
        }
        return outer;
    }

    @Test
    void aResourceInsideABundledJarIsReadable(@TempDir Path dir) throws IOException, URISyntaxException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");

        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");
        assertNotNull(base);
        assertTrue(base.toURI().getScheme().equals(NestedLibraryJars.PROTOCOL));
        assertTrue(base.toString().endsWith("!/"), "a class path root has to end in !/ so names can be appended: " + base);

        try (var in = new URL(base, "hello.txt").openStream()) {
            assertEquals("hi", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /**
     * A declaration may name the entry without the directory the jar actually uses, because the manifest and the
     * declaration do not have to agree on the spelling. Both have to reach the same bytes.
     */
    @Test
    void theEntryIsFoundUnderEitherSpelling(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");

        assertEquals("META-INF/libraries/inner.jar", NestedLibraryJars.entryInside(outer.toFile(), "inner.jar"));
        assertNotNull(NestedLibraryJars.urlFor(outer.toFile(), "inner.jar"));
    }

    @Test
    void aMissingEntryResolvesToNothing(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");

        assertNull(NestedLibraryJars.entryInside(outer.toFile(), "absent.jar"));
        assertNull(NestedLibraryJars.urlFor(outer.toFile(), "absent.jar"));
    }

    /** The point of the URL shape: a plain class loader has to be able to use it unchanged. */
    @Test
    void theUrlIsUsableAsAClasspathRoot(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "pkg/deep.txt", "deep");

        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {base}, null);
             var in = loader.getResourceAsStream("pkg/deep.txt")) {
            assertNotNull(in);
            assertEquals("deep", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /**
     * The cache is a cache, not a lifetime: releasing it and reading again has to work.
     *
     * <p>The game never releases it, because a class loader holds these URLs for the whole process and a file system
     * closed underneath a {@link java.nio.file.Path} someone kept makes that path throw instead of read. Tests need a
     * reset, so the reset has to leave the URLs usable.
     */
    @Test
    void releasingTheFileSystemsLeavesTheUrlsUsable(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        byte[] before = new URL(base, "hello.txt").openStream().readAllBytes();
        NestedLibraryJars.closeAll();
        byte[] after = new URL(base, "hello.txt").openStream().readAllBytes();

        assertEquals(new String(before, StandardCharsets.UTF_8), new String(after, StandardCharsets.UTF_8));
    }

    @Test
    void aResourceThatIsNotInTheBundledJarIsAnIOException(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        assertThrows(IOException.class, () -> new URL(base, "nope.txt").openStream());
    }

    /** The escape hatch has to work in both directions, or a broken launch has no way back. */
    @Test
    void extractModeTurnsMountingOff() {
        assertTrue(NestedLibraryJars.enabled(), "serving from inside the jar is the default");

        System.setProperty("outlands.nestedJars", "extract");
        assertFalse(NestedLibraryJars.enabled());
        assertEquals("extract", NestedLibraryJars.mode());

        System.setProperty("outlands.nestedJars", "zipfs");
        assertTrue(NestedLibraryJars.enabled());
    }

    @Test
    void theSameJarIsOnlyOpenedOnce(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "a.txt", "a", "b.txt", "b");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        byte[] first = new URL(base, "a.txt").openStream().readAllBytes();
        byte[] second = new URL(base, "b.txt").openStream().readAllBytes();
        byte[] again = new URL(base, "a.txt").openStream().readAllBytes();

        assertEquals("a", new String(first, StandardCharsets.UTF_8));
        assertEquals("b", new String(second, StandardCharsets.UTF_8));
        assertEquals("a", new String(again, StandardCharsets.UTF_8), "a cached file system still reads correctly");
    }

    /**
     * A class path walk asks every bundled library for names most of them do not have, so a miss has to stay cheap -
     * and the stack trace is what makes one expensive at this depth.
     */
    @Test
    void aMissDoesNotBuildAStackTrace(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        IOException miss = assertThrows(IOException.class, () -> new URL(base, "nope.txt").openStream());

        assertEquals(0, miss.getStackTrace().length);
        assertTrue(miss.getMessage().contains("nope.txt"), "the message still says what was missing: " + miss);
    }

    /** Only files are resources: the names are read once, and a directory among them would be handed out as bytes. */
    @Test
    void aDirectoryIsNotAResource(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "pkg/", "", "pkg/deep.txt", "deep");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        assertThrows(IOException.class, () -> new URL(base, "pkg").openStream());
        assertThrows(IOException.class, () -> new URL(base, "pkg/").openStream());
        try (var in = new URL(base, "pkg/deep.txt").openStream()) {
            assertEquals("deep", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** Enough entries that the name table has to grow, in more than one directory. */
    @Test
    void aJarWithManyEntriesIsIndexed(@TempDir Path dir) throws IOException {
        String[] entries = new String[600];
        for (int i = 0; i < 300; i++) {
            entries[i * 2] = "dir" + (i % 7) + "/e" + i + ".txt";
            entries[i * 2 + 1] = "v" + i;
        }
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", entries);
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        for (int i = 0; i < 300; i++) {
            try (var in = new URL(base, entries[i * 2]).openStream()) {
                assertEquals("v" + i, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertThrows(IOException.class, () -> new URL(base, "dir0/e300.txt").openStream());
        assertThrows(IOException.class, () -> new URL(base, "dir0/e1.txt.bak").openStream());
    }

    /**
     * Loading models and textures in parallel means many threads asking for the same jar at once. Opening it twice
     * would fail - a second file system on the same file is an error - so the readers have to agree on one.
     */
    @Test
    void lookupsFromManyThreadsShareOneFileSystem(@TempDir Path dir) throws Exception {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "a.txt", "a", "b.txt", "b");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        int readers = 16;
        var ready = new CyclicBarrier(readers);
        var results = new ConcurrentLinkedQueue<String>();
        var failures = new ConcurrentLinkedQueue<Throwable>();
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < readers; i++) {
            String name = i % 2 == 0 ? "a.txt" : "b.txt";
            var thread = new Thread(() -> {
                try {
                    ready.await();
                    try (var in = new URL(base, name).openStream()) {
                        results.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                } catch (Throwable t) {
                    failures.add(t);
                }
            });
            thread.start();
            threads.add(thread);
        }
        for (var thread : threads) {
            thread.join();
        }

        assertTrue(failures.isEmpty(), "every reader has to succeed: " + failures);
        assertEquals(readers, results.size());
        assertTrue(results.stream().allMatch(r -> r.equals("a") || r.equals("b")), "unexpected contents: " + results);
    }

    /** A walk over the class path asks every bundled library for names it does not have; that has to cost a probe. */
    @Test
    void aMissDoesNotOpenTheJar(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        assertThrows(IOException.class, () -> new URL(base, "nope.txt").openStream());
        assertEquals(0, NestedLibraryJars.openFileSystems(), "a name the jar does not have must not open anything");

        try (var in = new URL(base, "hello.txt").openStream()) {
            assertEquals("hi", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals(2, NestedLibraryJars.openFileSystems(), "reading it opens the outer jar and the one inside");
    }

    @Test
    void theClassPathIndexAnswersFromTheBundledJar(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "pkg/deep.txt", "deep", "top.txt", "top");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        assertEquals(Set.of("", "pkg/"), Set.copyOf(NestedLibraryJars.source(base).packages()));

        ClassPathIndex index = new ClassPathIndex(new URL[] {base});
        assertEquals(-1, index.unknownFrom(), "an entry the index can open is not a barrier");
        assertEquals(
                new URL(base, "pkg/deep.txt").toExternalForm(),
                ((URL) index.lookup("pkg/deep.txt")).toExternalForm());
        assertNull(index.lookup("pkg/missing.txt"));
        assertNull(index.lookup("missing.txt"));
        assertEquals("deep", new String((byte[]) index.read("pkg/deep.txt"), StandardCharsets.UTF_8));
        assertNull(index.read("pkg/missing.txt"));
    }

    /** The index has to answer what the class loader would, for a class path that mixes jars and bundled libraries. */
    @Test
    void theIndexAgreesWithTheClassLoader(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "shared/a.txt", "nested", "shared/b.txt", "nested");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");
        URL[] classpath = {
                jar(dir, "before.jar", "shared/a.txt", "before", "only-before.txt", "before"),
                base,
                jar(dir, "after.jar", "shared/b.txt", "after", "only-after.txt", "after")};

        ClassPathIndex index = new ClassPathIndex(classpath);
        assertEquals(-1, index.unknownFrom());
        try (URLClassLoader loader = new URLClassLoader(classpath, null)) {
            for (String path : List.of("shared/a.txt", "shared/b.txt", "only-before.txt", "only-after.txt",
                    "missing.txt", "shared/missing.txt")) {
                URL expected = loader.findResource(path);
                Object actual = index.lookup(path);
                if (expected == null) {
                    assertNull(actual, path);
                } else {
                    assertEquals(expected.toExternalForm(), ((URL) actual).toExternalForm(), path);
                }
            }
        }
    }

    /** Opening a bundled library ahead of time is what keeps the first lookup for one off the main thread. */
    @Test
    void prewarmingOpensTheJarsBeforeAnythingAsks(@TempDir Path dir) throws Exception {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        NestedLibraryJars.prewarm(List.of(base));

        await(() -> NestedLibraryJars.openFileSystems() == 2);
        assertEquals(2, NestedLibraryJars.openFileSystems(), "both file systems are open before anything asked");
        try (var in = new URL(base, "hello.txt").openStream()) {
            assertEquals("hi", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void prewarmingCanBeTurnedOff(@TempDir Path dir) throws IOException {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");
        System.setProperty("outlands.nestedJars.prewarm", "0");

        NestedLibraryJars.prewarm(List.of(base));

        assertEquals(0, NestedLibraryJars.openFileSystems());
    }

    /** A library that is not there is logged and left alone; the ones that are there still open. */
    @Test
    void prewarmingSomethingThatIsNotThereIsIgnored(@TempDir Path dir) throws Exception {
        Path outer = outerWithInner(dir, "META-INF/libraries/inner.jar", "hello.txt", "hi");
        URL base = NestedLibraryJars.urlFor(outer.toFile(), "META-INF/libraries/inner.jar");

        NestedLibraryJars.prewarm(List.of(
                new URL("file:/not/a/bundled/library"),
                new URL(base, "../absent.jar!/"),
                base));

        await(() -> NestedLibraryJars.openFileSystems() == 2);
        assertEquals(2, NestedLibraryJars.openFileSystems(), "only the library that is there was opened");
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }

    /** Writes a plain jar with the given name/content pairs. */
    private static URL jar(Path dir, String name, String... entries) throws IOException {
        Path file = dir.resolve(name);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < entries.length; i += 2) {
                out.putNextEntry(new JarEntry(entries[i]));
                out.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file.toUri().toURL();
    }
}
