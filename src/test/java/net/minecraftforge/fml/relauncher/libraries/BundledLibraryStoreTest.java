package net.minecraftforge.fml.relauncher.libraries;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import net.minecraftforge.common.ForgeEarlyConfig;
import net.minecraftforge.fml.common.discovery.JarDeclaration;
import net.minecraftforge.fml.common.discovery.JarDeclaration.ContainedDep;
import net.minecraftforge.fml.common.discovery.JarDeclaration.ContainedDepKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers a bundled library as a file in a directory shared by every instance.
 *
 * <p>What has to hold is what makes sharing safe: the same bytes are one file however many jars bundle them, different
 * bytes under the same coordinates are not, a file that is already there is used rather than rewritten, and a reader
 * never sees half a jar.
 */
class BundledLibraryStoreTest {

    private static final String ENTRY = "META-INF/libraries/inner.jar";

    @TempDir
    Path store;

    /** Where the bundling jars are built; kept apart from the store so that counting what was stored counts only that. */
    @TempDir
    Path work;

    @BeforeEach
    void useTheTemporaryStore() {
        System.setProperty(BundledLibraryStore.DIRECTORY_PROPERTY, store.toString());
    }

    @AfterEach
    void restoreProperties() {
        System.clearProperty(BundledLibraryStore.DIRECTORY_PROPERTY);
        System.clearProperty(BundledLibraryStore.MODE_PROPERTY);
        ForgeEarlyConfig.sharedBundledLibraries = true;
    }

    @Test
    void aBundledLibraryIsStoredUnderItsCoordinatesAndChecksum() throws IOException {
        Path outer = outerWithInner(work, "outer.jar", ENTRY, "hello.txt", "hi");
        byte[] inner = entryBytes(outer, ENTRY);

        File stored;
        try (JarFile jar = new JarFile(outer.toFile())) {
            JarEntry entry = jar.getJarEntry(ENTRY);
            stored = BundledLibraryStore.materialize(jar, entry, dep());
            assertEquals("com.example_inner-1.2.3-" + Long.toHexString(entry.getCrc()) + "-" + entry.getSize() + ".jar",
                    stored.getName(), "the coordinates say what it is, the checksum and size say which bytes");
        }

        assertEquals(store.toFile(), stored.getParentFile());
        assertArrayEquals(inner, Files.readAllBytes(stored.toPath()));
        try (JarFile read = new JarFile(stored)) {
            assertEquals("hi", new String(read.getInputStream(read.getJarEntry("hello.txt")).readAllBytes(), StandardCharsets.UTF_8),
                    "what was stored is the jar that was bundled");
        }
    }

    @Test
    void theSameBytesAreStoredOnceAndAnExistingFileIsUsedAsItIs() throws IOException {
        Path first = outerWithInner(work, "first.jar", ENTRY, "hello.txt", "hi");
        Path second = outerWithInner(work, "second.jar", ENTRY, "hello.txt", "hi");

        File stored = materialize(first, dep());
        // a file of the right size is taken as complete; marking it proves the second call did not write over it
        byte[] tampered = Files.readAllBytes(stored.toPath());
        tampered[0] ^= 0xFF;
        Files.write(stored.toPath(), tampered);

        assertEquals(stored, materialize(first, dep()));
        assertEquals(stored, materialize(second, dep()), "another jar bundling the same bytes gets the same file");
        assertArrayEquals(tampered, Files.readAllBytes(stored.toPath()), "an existing file is used, not rewritten");
        assertEquals(1, storedFiles().size(), "one file for one set of bytes");
    }

    @Test
    void differentBytesUnderTheSameCoordinatesAreStoredSeparately() throws IOException {
        Path one = outerWithInner(work, "one.jar", ENTRY, "hello.txt", "one");
        Path two = outerWithInner(work, "two.jar", ENTRY, "hello.txt", "two");

        File first = materialize(one, dep());
        File second = materialize(two, dep());

        assertFalse(first.equals(second), "the coordinates alone do not say which bytes a jar carries");
        assertArrayEquals(entryBytes(one, ENTRY), Files.readAllBytes(first.toPath()));
        assertArrayEquals(entryBytes(two, ENTRY), Files.readAllBytes(second.toPath()));
    }

    @Test
    void aLibraryWithoutCoordinatesIsNamedAfterItsEntry() throws IOException {
        Path outer = outerWithInner(work, "outer.jar", ENTRY, "hello.txt", "hi");

        File stored = materialize(outer, null);

        assertTrue(stored.getName().startsWith("inner-"), stored.getName());
        assertArrayEquals(entryBytes(outer, ENTRY), Files.readAllBytes(stored.toPath()));
    }

    @Test
    void aFileOfTheWrongSizeIsReplaced() throws IOException {
        Path outer = outerWithInner(work, "outer.jar", ENTRY, "hello.txt", "hi");
        File stored = materialize(outer, dep());
        Files.write(stored.toPath(), new byte[] {1, 2, 3});

        assertEquals(stored, materialize(outer, dep()));
        assertArrayEquals(entryBytes(outer, ENTRY), Files.readAllBytes(stored.toPath()),
                "a leftover that is not the library is not kept");
    }

    @Test
    void twoThreadsStoringTheSameBytesAgreeOnOneFile() throws Exception {
        Path outer = outerWithInner(work, "outer.jar", ENTRY, "hello.txt", "hi");
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<File>> tasks = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                tasks.add(() -> {
                    together.await();
                    return materialize(outer, dep());
                });
            }
            List<Future<File>> results = pool.invokeAll(tasks);
            assertEquals(results.get(0).get(), results.get(1).get());
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, storedFiles().size(), "one file, and nothing of the two temporary ones");
        assertArrayEquals(entryBytes(outer, ENTRY), Files.readAllBytes(storedFiles().get(0).toPath()));
    }

    @Test
    void filesNobodyUsesAndLeftoversOfDeadProcessesAreRemoved() throws IOException {
        Path unused = Files.write(store.resolve("unused.jar"), new byte[] {1});
        Path fresh = Files.write(store.resolve("fresh.jar"), new byte[] {2});
        Path leftover = Files.write(store.resolve("leftover.jar.123.tmp"), new byte[] {3});
        Path recent = Files.write(store.resolve("recent.jar.123.tmp"), new byte[] {4});
        Files.setLastModifiedTime(unused, FileTime.from(Instant.now().minus(Duration.ofDays(40))));
        Files.setLastModifiedTime(leftover, FileTime.from(Instant.now().minus(Duration.ofDays(2))));

        BundledLibraryStore.prune(store);

        assertFalse(Files.exists(unused), "a jar nobody has asked for in a month");
        assertFalse(Files.exists(leftover), "a temporary file of a process that died");
        assertTrue(Files.exists(fresh));
        assertTrue(Files.exists(recent));
    }

    @Test
    void theConfigDecidesAndTheCommandLineOverridesIt() {
        assertTrue(BundledLibraryStore.shared(), "a library is stored rather than unpacked next to the mods");
        assertEquals("shared", BundledLibraryStore.mode());

        ForgeEarlyConfig.sharedBundledLibraries = false;
        assertFalse(BundledLibraryStore.shared(), "the config is what turns the shared directory off");
        assertEquals("extract", BundledLibraryStore.mode());

        System.setProperty(BundledLibraryStore.MODE_PROPERTY, "shared");
        assertTrue(BundledLibraryStore.shared(), "an explicit property wins over the config");

        System.setProperty(BundledLibraryStore.MODE_PROPERTY, " EXTRACT ");
        assertFalse(BundledLibraryStore.shared(), "the value is read the way a command line writes it");
    }

    @Test
    void theCommandLineAloneStillTurnsTheSharedDirectoryOff() {
        System.setProperty(BundledLibraryStore.MODE_PROPERTY, "extract");

        assertFalse(BundledLibraryStore.shared());
        assertEquals("extract", BundledLibraryStore.mode());
    }

    @Test
    void eitherSpellingOfTheEntryResolves() throws IOException {
        Path outer = outerWithInner(work, "outer.jar", ENTRY, "hello.txt", "hi");
        try (JarFile jar = new JarFile(outer.toFile())) {
            assertEquals(ENTRY, BundledLibraryStore.entryInside(jar, ENTRY));
            assertEquals(ENTRY, BundledLibraryStore.entryInside(jar, "inner.jar"), "a manifest may name the file alone");
            assertNull(BundledLibraryStore.entryInside(jar, "absent.jar"));
        }
        assertEquals(ENTRY, BundledLibraryStore.entryInside(outer.toFile(), "inner.jar"));
        assertNull(BundledLibraryStore.entryInside(outer.toFile(), "absent.jar"));
    }

    private static ContainedDep dep() {
        return new ContainedDep("com.example:inner", "1.2.3", ENTRY, ContainedDepKind.LIB);
    }

    private static File materialize(Path outer, ContainedDep dep) throws IOException {
        try (JarFile jar = new JarFile(outer.toFile())) {
            return BundledLibraryStore.materialize(jar, jar.getJarEntry(ENTRY), dep);
        }
    }

    private List<File> storedFiles() throws IOException {
        try (var files = Files.list(store)) {
            return files.map(Path::toFile).filter(file -> file.getName().endsWith(".jar")).toList();
        }
    }

    /** Builds {@code name} in {@code dir} containing {@code innerEntry}, which itself contains {@code entries}. */
    private static Path outerWithInner(Path dir, String name, String innerEntry, String... entries) throws IOException {
        Path inner = dir.resolve("inner-" + name);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(inner))) {
            for (int i = 0; i < entries.length; i += 2) {
                // a fixed time, so that two jars with the same entries are the same bytes
                JarEntry entry = new JarEntry(entries[i]);
                entry.setTime(1_000_000_000_000L);
                out.putNextEntry(entry);
                out.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }

        Path outer = dir.resolve(name);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(outer))) {
            out.putNextEntry(new JarEntry(innerEntry));
            out.write(Files.readAllBytes(inner));
            out.closeEntry();
        }
        Files.delete(inner);
        return outer;
    }

    private static byte[] entryBytes(Path outer, String entry) throws IOException {
        try (JarFile jar = new JarFile(outer.toFile())) {
            return jar.getInputStream(jar.getJarEntry(entry)).readAllBytes();
        }
    }
}
