package net.minecraftforge.fml.common.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.abort;

class CacheLayoutTest {

    @Test
    void instanceCacheLivesBelowTheGameDirectory(@TempDir Path gameDir) {
        CacheLayout cache = CacheLayout.instance(gameDir.toFile());

        assertEquals(gameDir.resolve(".outlands/cache").toAbsolutePath().normalize(), cache.root());
        assertEquals(cache.root().resolve("scan/jar.bin"), cache.namespace("scan").resolve("jar.bin"));
        assertEquals(cache.root().resolve("assets/models/x"), cache.namespace("assets/models").resolve("x"));
    }

    @Test
    void pathsCannotEscapeOrUseReservedNames(@TempDir Path dir) {
        CacheLayout cache = CacheLayout.at(dir.resolve("cache"));

        for (String name : new String[]{"", ".", "..", "../x", "a/../../x", "/abs", "C:/x",
                "\\\\server\\share", "a\0b", "x.meta", "x.lock", "x.versions", "x.tmp", "x.part", "a.lock/x"}) {
            assertThrows(IllegalArgumentException.class, () -> cache.resolve(name), name);
        }
        assertThrows(IllegalArgumentException.class, () -> cache.namespace(".."));
    }

    @Test
    void interiorParentSegmentsNormalizeInsideTheRoot(@TempDir Path dir) {
        CacheLayout cache = CacheLayout.at(dir.resolve("cache"));

        assertEquals(cache.resolve("a/b"), cache.resolve("a/../a/b"));
    }

    @Test
    void symbolicLinksAreRejectedBeforeIo(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("cache"));
        Path elsewhere = Files.createDirectories(dir.resolve("elsewhere"));
        Path link;
        try {
            link = Files.createSymbolicLink(root.resolve("link"), elsewhere);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            abort("Symbolic links unavailable: " + e);
            return;
        }

        CacheException failure = assertThrows(CacheException.class,
                () -> CacheFiles.checkNoSymlinks(link.resolve("x"), root));
        assertEquals(CacheException.Kind.UNSAFE_PATH, failure.kind());
        assertTrue(failure.getMessage().contains("Symbolic link"));
    }

    @Test
    void systemPropertiesOverrideBothRoots(@TempDir Path dir) {
        String instance = System.getProperty(CacheLayout.INSTANCE_ROOT_PROPERTY);
        String global = System.getProperty(CacheLayout.GLOBAL_ROOT_PROPERTY);
        try {
            Path instanceRoot = dir.resolve("instance-cache");
            Path globalRoot = dir.resolve("global-cache");
            System.setProperty(CacheLayout.INSTANCE_ROOT_PROPERTY, instanceRoot.toString());
            System.setProperty(CacheLayout.GLOBAL_ROOT_PROPERTY, globalRoot.toString());

            assertEquals(instanceRoot.toAbsolutePath().normalize(), CacheLayout.instance(dir.toFile()).root());
            assertEquals(globalRoot.toAbsolutePath().normalize(), CacheLayout.user().root());
        } finally {
            restore(CacheLayout.INSTANCE_ROOT_PROPERTY, instance);
            restore(CacheLayout.GLOBAL_ROOT_PROPERTY, global);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
