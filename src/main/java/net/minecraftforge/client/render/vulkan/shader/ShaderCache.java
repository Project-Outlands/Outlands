package net.minecraftforge.client.render.vulkan.shader;

import net.minecraftforge.fml.common.cache.CacheFiles;
import net.minecraftforge.fml.common.cache.CacheLayout;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.Sys;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;

import static org.lwjgl.util.shaderc.Shaderc.shaderc_env_version_vulkan_1_2;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_optimization_level_performance;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_target_env_vulkan;

/**
 * User-level, content-addressed GLSL compilation cache.
 *
 * <p>The key describes every input that can change the module: the rewritten source, preprocessor version, compiler
 * bundle, stage, target and options. The sidecar records the SHA-256 of the produced SPIR-V, so a hit proves both
 * that the file belongs to this key and that its bytes are intact.</p>
 */
final class ShaderCache {

    private static final Logger LOGGER = LogManager.getLogger("Outlands|render");
    private static final int VERSION = 1;
    private static final long DEFAULT_MAX_BYTES = 64L << 20;
    private static final String MAX_BYTES_PROPERTY = "outlands.cache.shaders.maxBytes";
    private static final Object SWEEP_LOCK = new Object();
    private static final ConcurrentHashMap<Path, CompletableFuture<byte[]>> INGESTING = new ConcurrentHashMap<>();

    private ShaderCache() {}

    /** Bump when the cache layout or the meaning of a key field changes. */
    static int version() {
        return VERSION;
    }

    static String key(String source, GlslCompiler.Stage stage, boolean withNames) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(stage, "stage");
        String canonical = String.join("\n",
                Integer.toString(VERSION),
                Integer.toString(GlslPreprocessor.VERSION),
                compilerVersion(),
                stage.name(),
                Integer.toString(shaderc_target_env_vulkan),
                Integer.toString(shaderc_env_version_vulkan_1_2),
                Integer.toString(shaderc_optimization_level_performance),
                Boolean.TRUE.toString(),
                Boolean.TRUE.toString(),
                Boolean.toString(withNames),
                "main",
                source);
        return CacheFiles.sha256(canonical.getBytes(StandardCharsets.UTF_8));
    }

    static Path root() {
        String namespace = "v" + VERSION + "-" + GlslPreprocessor.VERSION + "-" + compilerVersion();
        return CacheLayout.user().namespace("shaders").resolve(namespace);
    }

    static Path entry(String key) {
        if (key == null || !key.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Not a shader cache key: " + key);
        }
        return root().resolve(key + ".spv");
    }

    /**
     * Returns verified bytes or compiles once. Threads in this JVM share a future; other processes are serialized by
     * the entry lock and re-check the sidecar after acquiring it.
     */
    static byte[] getOrCompile(String key, Callable<byte[]> compiler) throws IOException {
        Path entry = entry(key);
        Path absolute = entry.toAbsolutePath().normalize();
        CompletableFuture<byte[]> running = INGESTING.get(absolute);
        if (running != null) {
            return await(running);
        }
        CompletableFuture<byte[]> created = new CompletableFuture<>();
        running = INGESTING.putIfAbsent(absolute, created);
        if (running != null) {
            return await(running);
        }
        try {
            byte[] bytes = CacheFiles.withEntryLock(entry, () -> {
                byte[] cached = readValid(entry);
                if (cached != null) {
                    touch(entry);
                    return cached;
                }
                byte[] compiled = compile(compiler, entry);
                String hash = CacheFiles.sha256(compiled);
                try {
                    CacheFiles.writeAtomic(entry, compiled);
                    CacheFiles.writeAtomic(sidecar(entry), (hash + "\n").getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    // The compile succeeded; a read-only or full cache must not fail the shader.
                    LOGGER.warn("Could not store shader cache entry {}, using it for this run only", entry, e);
                }
                sweep(maxBytes(), entry);
                return compiled;
            });
            created.complete(bytes);
            return bytes;
        } catch (Throwable t) {
            created.completeExceptionally(t);
            throw t;
        } finally {
            INGESTING.remove(absolute, created);
        }
    }

    private static byte[] compile(Callable<byte[]> compiler, Path entry) throws IOException {
        try {
            byte[] bytes = compiler.call();
            if (bytes == null) {
                throw new IOException("Shader compiler returned null for " + entry);
            }
            return bytes;
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Shader compiler failed for " + entry, e);
        }
    }

    private static byte[] readValid(Path entry) {
        Path sidecar = sidecar(entry);
        boolean validEntry = Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS);
        boolean validSidecar = Files.isRegularFile(sidecar, LinkOption.NOFOLLOW_LINKS);
        if (!validEntry || !validSidecar) {
            if (Files.exists(entry, LinkOption.NOFOLLOW_LINKS) || Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS)) {
                deletePair(entry);
            }
            return null;
        }
        try {
            String expected = Files.readString(sidecar).trim();
            return CacheFiles.readVerified(entry, expected);
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Discarding corrupt shader cache entry {}", entry, e);
            deletePair(entry);
            return null;
        }
    }

    /** Evicts oldest SPIR-V files across all compiler namespaces until the user shader cache fits. */
    static void sweep(long maxBytes, Path current) {
        if (maxBytes <= 0) {
            return;
        }
        synchronized (SWEEP_LOCK) {
            Path base = CacheLayout.user().namespace("shaders").root();
            long remaining = CacheFiles.sizeOf(base);
            if (remaining <= maxBytes) {
                return;
            }
            List<Path> candidates = new ArrayList<>();
            try (Stream<Path> paths = Files.walk(base)) {
                paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                        .filter(path -> path.getFileName().toString().endsWith(".spv"))
                        .forEach(candidates::add);
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Could not list shader cache {}", base, e);
                return;
            }
            candidates.sort(Comparator.comparingLong(ShaderCache::lastModified)
                    .thenComparing(path -> path.toAbsolutePath().normalize().toString()));
            for (Path candidate : candidates) {
                if (remaining <= maxBytes) {
                    break;
                }
                if (candidate.toAbsolutePath().normalize().equals(current)) {
                    continue;
                }
                long size = CacheFiles.sizeOf(candidate) + CacheFiles.sizeOf(sidecar(candidate));
                if (deletePair(candidate)) {
                    remaining -= size;
                }
            }
        }
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis();
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    private static boolean deletePair(Path entry) {
        boolean deleted = false;
        try {
            deleted = Files.deleteIfExists(entry);
            Files.deleteIfExists(sidecar(entry));
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Could not delete shader cache entry {}", entry, e);
        }
        return deleted;
    }

    private static void touch(Path path) {
        try {
            Files.setLastModifiedTime(path, java.nio.file.attribute.FileTime.from(Instant.now()));
        } catch (IOException | RuntimeException e) {
            // A cache hit is still a hit when its LRU timestamp cannot be updated.
        }
    }

    private static Path sidecar(Path entry) {
        return entry.resolveSibling(entry.getFileName() + ".sha1");
    }

    private static long maxBytes() {
        long configured = Long.getLong(MAX_BYTES_PROPERTY, DEFAULT_MAX_BYTES);
        return configured > 0 ? configured : DEFAULT_MAX_BYTES;
    }

    private static String compilerVersion() {
        String version = Sys.getVersion();
        return version == null ? "unknown" : version.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static byte[] await(CompletableFuture<byte[]> future) throws IOException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted waiting for a shader cache entry");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IOException("Shader cache entry failed", cause);
        }
    }
}
