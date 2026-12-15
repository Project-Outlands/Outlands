package net.minecraftforge.fml.common.cache;

import net.minecraft.launchwrapper.Launch;

import javax.annotation.Nullable;
import java.io.File;
import java.nio.file.Path;
import java.util.Locale;

/**
 * The two roots every on-disk cache is allowed to use.
 *
 * <p><b>Instance caches</b> live below {@code <gameDir>/.outlands/cache} and may be deleted with the instance.
 * <b>User caches</b> live below the operating system's cache directory and are shared by every instance on the
 * machine. A namespace owns its format, key, verification and sweep policy; this class only owns paths.</p>
 */
public final class CacheLayout {

    public static final String INSTANCE_ROOT_PROPERTY = "outlands.cache.root.instance";
    public static final String GLOBAL_ROOT_PROPERTY = "outlands.cache.root.global";

    private static final String INSTANCE_DIR = ".outlands/cache";
    private static final String USER_DIR = "outlands";

    private final Path root;

    private CacheLayout(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** The cache of {@code gameDir}, or the current launch's game directory when it is available. */
    public static CacheLayout instance() {
        return instance(Launch.minecraftHome);
    }

    /** The cache of one instance, unless {@value #INSTANCE_ROOT_PROPERTY} overrides the root. */
    public static CacheLayout instance(@Nullable File gameDir) {
        String override = System.getProperty(INSTANCE_ROOT_PROPERTY);
        if (override != null && !override.isBlank()) {
            return at(Path.of(override));
        }
        Path base = gameDir == null ? Path.of("") : gameDir.toPath();
        return new CacheLayout(base.resolve(INSTANCE_DIR));
    }

    /** The cache shared by every instance on this machine, unless {@value #GLOBAL_ROOT_PROPERTY} overrides it. */
    public static CacheLayout user() {
        String override = System.getProperty(GLOBAL_ROOT_PROPERTY);
        if (override != null && !override.isBlank()) {
            return at(Path.of(override));
        }
        return new CacheLayout(userCacheHome().resolve(USER_DIR));
    }

    /** Explicit root for tests and tools that must not consult system properties. */
    static CacheLayout at(Path root) {
        return new CacheLayout(root);
    }

    /** A child namespace. The name is relative and may contain nested namespace segments. */
    public CacheLayout namespace(String name) {
        return new CacheLayout(resolve(name));
    }

    /** The absolute directory all entry names resolve against. */
    public Path root() {
        return root;
    }

    /**
     * Resolves one entry below this root.
     *
     * <p>The check is lexical. Callers performing I/O must also run
     * {@link CacheFiles#checkNoSymlinks(Path, Path)} so an existing link cannot redirect the write.</p>
     */
    public Path resolve(String name) {
        if (name == null || name.isEmpty() || name.indexOf('\0') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf(':') >= 0) {
            throw new IllegalArgumentException("Not a valid cache path: " + name);
        }
        Path path = root.resolve(name).normalize();
        if (!path.startsWith(root) || path.equals(root)) {
            throw new IllegalArgumentException("Cache path escapes its root or names the root itself: " + name);
        }
        for (Path segment : root.relativize(path)) {
            String part = segment.toString();
            if (part.endsWith(".meta") || part.endsWith(".lock") || part.endsWith(".versions")
                    || part.endsWith(".tmp") || part.endsWith(".part")) {
                throw new IllegalArgumentException("Cache path uses a reserved suffix: " + name);
            }
        }
        return path;
    }

    private static Path userCacheHome() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String local = System.getenv("LOCALAPPDATA");
            if (local != null && !local.isBlank()) {
                return Path.of(local);
            }
        } else if (os.contains("mac") || os.contains("darwin")) {
            return Path.of(System.getProperty("user.home", "."), "Library", "Caches");
        } else {
            String xdg = System.getenv("XDG_CACHE_HOME");
            if (xdg != null && !xdg.isBlank()) {
                return Path.of(xdg);
            }
        }
        return Path.of(System.getProperty("user.home", "."), ".cache");
    }

    @Override
    public String toString() {
        return root.toString();
    }
}
