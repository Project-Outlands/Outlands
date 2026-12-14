package net.minecraft.client.resources;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;


import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import top.outlands.foundation.boot.ActualClassLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The class path lookup of the default pack has to answer what the class loader answers, whichever way it gets there:
 * the index for the loader's own entries, the parent first, and the plain walk for what the index cannot model.
 */
class DefaultResourcePackClasspathTest {

    @Test
    void theIndexAnswersWhatTheClassLoaderAnswers(@TempDir Path dir) throws Exception {
        URL before = jar(dir, "before.jar", "assets/one/a.txt", "before", "assets/shared/s.txt", "before");
        URL middle = jar(dir, "middle.jar", "assets/one/b.txt", "middle", "assets/shared/s.txt", "middle");
        URL after = jar(dir, "after.jar", "assets/two/c.txt", "after");

        try (ActualClassLoader loader = new ActualClassLoader(
                new URL[] {before, middle, after}, new URLClassLoader(new URL[0], null))) {
            for (String path : List.of("/assets/one/a.txt", "/assets/one/b.txt", "/assets/two/c.txt",
                    "/assets/shared/s.txt", "/assets/one/missing.txt", "/assets/missing.txt")) {
                assertEquals(
                        form(loader.getResource(path.substring(1))),
                        form(DefaultResourcePack.classpathResource(loader, path)),
                        path);
            }
        }
    }

    @Test
    void theParentIsAskedBeforeTheIndex(@TempDir Path dir) throws Exception {
        URL parentJar = jar(dir, "parent.jar", "assets/one/a.txt", "parent", "assets/parent-only.txt", "parent");
        URL own = jar(dir, "own.jar", "assets/one/a.txt", "own", "assets/own-only.txt", "own");

        try (URLClassLoader parent = new URLClassLoader(new URL[] {parentJar}, null);
             ActualClassLoader loader = new ActualClassLoader(new URL[] {own}, parent)) {
            assertEquals(
                    form(parent.getResource("assets/one/a.txt")),
                    form(DefaultResourcePack.classpathResource(loader, "/assets/one/a.txt")),
                    "the parent's copy wins, as it does for Class.getResource");
            assertEquals(
                    form(parent.getResource("assets/parent-only.txt")),
                    form(DefaultResourcePack.classpathResource(loader, "/assets/parent-only.txt")));
            assertEquals(
                    form(loader.findResource("assets/own-only.txt")),
                    form(DefaultResourcePack.classpathResource(loader, "/assets/own-only.txt")),
                    "what only the loader has comes from the index");
            assertNull(DefaultResourcePack.classpathResource(loader, "/assets/missing.txt"));
        }
    }

    @Test
    void anEntryTheIndexCannotModelFallsBackToTheWalk(@TempDir Path dir) throws Exception {
        URL own = jar(dir, "own.jar", "assets/one/a.txt", "own");

        try (ActualClassLoader loader = new ActualClassLoader(
                new URL[] {new URL("jar:file:/nonexistent-" + dir.getFileName() + ".jar!/"), own},
                new URLClassLoader(new URL[0], null))) {
            assertEquals(
                    form(loader.getResource("assets/one/a.txt")),
                    form(DefaultResourcePack.classpathResource(loader, "/assets/one/a.txt")));
            assertNull(DefaultResourcePack.classpathResource(loader, "/assets/missing.txt"));
        }
    }

    @Test
    void aLoaderWithoutAnIndexIsAskedThePlainWay(@TempDir Path dir) throws Exception {
        URL own = jar(dir, "own.jar", "assets/one/a.txt", "own");

        try (URLClassLoader loader = new URLClassLoader(new URL[] {own}, null)) {
            assertEquals(
                    form(loader.getResource("assets/one/a.txt")),
                    form(DefaultResourcePack.classpathResource(loader, "/assets/one/a.txt")));
            assertNull(DefaultResourcePack.classpathResource(loader, "/assets/missing.txt"));
        }
    }

    private static String form(URL url) {
        return url == null ? null : url.toExternalForm();
    }

    /** Writes a plain jar with the given name/content pairs. */
    private static URL jar(Path dir, String name, String... entries) throws IOException {
        Path file = dir.resolve(name);
        write(file, entries);
        return file.toUri().toURL();
    }

    private static void write(Path file, String... entries) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < entries.length; i += 2) {
                out.putNextEntry(new JarEntry(entries[i]));
                out.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
    }
}
