package net.minecraftforge.fml.common.cache;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/** File operations every disk cache shares: atomic publication, verification, locking and single-flight reads. */
public final class CacheFiles {

    private static final int LOCK_STRIPES = 256;
    private static final ReentrantLock[] LOCKS = new ReentrantLock[LOCK_STRIPES];
    private static final ConcurrentHashMap<Path, CompletableFuture<byte[]>> INGESTING = new ConcurrentHashMap<>();

    static {
        for (int i = 0; i < LOCKS.length; i++) {
            LOCKS[i] = new ReentrantLock();
        }
    }

    private CacheFiles() {}

    @FunctionalInterface
    public interface IOAction<T> {
        T run() throws IOException;
    }

    /**
     * Rejects a symbolic link on the path from {@code root} to {@code path}, both inclusive.
     *
     * <p>The root's parents are deliberately not inspected: a cache may legitimately live below a linked home or
     * temporary directory. The cache root itself and everything below it are ours and must not be links.</p>
     */
    public static void checkNoSymlinks(Path path, Path root) throws CacheException {
        Path absolute = path.toAbsolutePath().normalize();
        Path base = root.toAbsolutePath().normalize();
        if (!absolute.startsWith(base)) {
            throw CacheException.unsafePath("Cache path escapes its root: " + absolute, null);
        }
        for (Path current = absolute; current != null && current.startsWith(base); current = current.getParent()) {
            if (Files.isSymbolicLink(current)) {
                throw CacheException.unsafePath("Symbolic link in cache path: " + current, null);
            }
        }
    }

    /** Writes a complete file and publishes it atomically; an interrupted write leaves the previous file intact. */
    public static void writeAtomic(Path target, byte[] bytes) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(bytes, "bytes");
        target = target.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(target)) {
            throw CacheException.unsafePath("Refusing to replace symbolic link " + target, null);
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, target.getFileName() + ".", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            move(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** SHA-256 of bytes, lowercase hex. */
    public static String sha256(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }

    /** SHA-256 of a regular file, without following a symbolic link. */
    public static String sha256(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }

    /** Reads a file and refuses it unless its content matches {@code expectedSha256}. */
    public static byte[] readVerified(Path file, String expectedSha256) throws IOException {
        String expected = normalizeHash(expectedSha256);
        byte[] bytes = readAllBytes(file);
        String actual = sha256(bytes);
        if (!expected.equals(actual)) {
            throw CacheException.hashMismatch("Expected SHA-256 " + expected + " for " + file + ", got " + actual, null);
        }
        return bytes;
    }

    /**
     * Returns the entry if it exists, otherwise calls {@code loader} once and publishes its bytes.
     *
     * <p>Threads in this JVM share one future; other processes are serialized by the entry's file lock. The entry is
     * checked again after the lock is acquired, so a process that won the race does not make this one compile or
     * download again.</p>
     */
    public static byte[] readThrough(Path entry, Callable<byte[]> loader) throws IOException {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(loader, "loader");
        if (Files.isSymbolicLink(entry)) {
            throw CacheException.unsafePath("Refusing to read symbolic link " + entry, null);
        }
        if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
            return readAllBytes(entry);
        }

        Path key = entry.toAbsolutePath().normalize();
        CompletableFuture<byte[]> running = INGESTING.get(key);
        if (running != null) {
            return await(running);
        }
        CompletableFuture<byte[]> created = new CompletableFuture<>();
        running = INGESTING.putIfAbsent(key, created);
        if (running != null) {
            return await(running);
        }
        try {
            byte[] bytes = withEntryLock(entry, () -> {
                if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    return readAllBytes(entry);
                }
                byte[] loaded;
                try {
                    loaded = loader.call();
                } catch (IOException e) {
                    throw e;
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("Cache loader failed for " + entry, e);
                }
                if (loaded == null) {
                    throw new IOException("Cache loader returned null for " + entry);
                }
                writeAtomic(entry, loaded);
                return loaded;
            });
            created.complete(bytes);
            return bytes;
        } catch (Throwable t) {
            created.completeExceptionally(t);
            throw t;
        } finally {
            INGESTING.remove(key, created);
        }
    }

    /** Serializes one entry across threads and processes. */
    public static <T> T withEntryLock(Path entry, IOAction<T> action) throws IOException {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(action, "action");
        Path absolute = entry.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path lockFile = absolute.resolveSibling(absolute.getFileName() + ".lock");
        if (Files.isSymbolicLink(lockFile)) {
            throw CacheException.unsafePath("Refusing symbolic lock file " + lockFile, null);
        }
        ReentrantLock stripe = lockFor(absolute);
        stripe.lock();
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            try (FileLock ignored = channel.lock()) {
                return action.run();
            }
        } finally {
            stripe.unlock();
        }
    }

    /** Total regular-file bytes below {@code root}; best effort, because a report must not break startup. */
    public static long sizeOf(Path root) {
        if (Files.isRegularFile(root, LinkOption.NOFOLLOW_LINKS)) {
            try {
                return Files.size(root);
            } catch (IOException e) {
                return 0L;
            }
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return 0L;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .mapToLong(path -> {
                        try {
                            return Files.size(path);
                        } catch (IOException e) {
                            return 0L;
                        }
                    }).sum();
        } catch (IOException | RuntimeException e) {
            return 0L;
        }
    }

    /** Deletes a tree strictly below {@code parent}; never follows links and never deletes the parent itself. */
    public static boolean safeDelete(Path target, @Nullable Path parent) {
        if (target == null || parent == null) {
            return false;
        }
        Path normalizedTarget = target.toAbsolutePath().normalize();
        Path normalizedParent = parent.toAbsolutePath().normalize();
        if (!normalizedTarget.startsWith(normalizedParent) || normalizedTarget.equals(normalizedParent)
                || !Files.exists(normalizedTarget, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (Stream<Path> paths = Files.walk(normalizedTarget)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static ReentrantLock lockFor(Path entry) throws IOException {
        Path key;
        try {
            key = entry.toRealPath();
        } catch (NoSuchFileException e) {
            Path parent = entry.getParent();
            key = (parent == null ? entry : parent.toRealPath().resolve(entry.getFileName().toString()))
                    .toAbsolutePath().normalize();
        }
        return LOCKS[(key.hashCode() & Integer.MAX_VALUE) % LOCKS.length];
    }

    private static byte[] readAllBytes(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Not a regular cache file: " + file);
        }
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return input.readAllBytes();
        }
    }

    private static byte[] await(CompletableFuture<byte[]> future) throws IOException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted waiting for a cache entry");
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
            throw new IOException("Cache entry failed", cause);
        }
    }

    private static String normalizeHash(String hash) {
        Objects.requireNonNull(hash, "hash");
        String normalized = hash.toLowerCase(java.util.Locale.ROOT);
        if (normalized.length() != 64) {
            throw new IllegalArgumentException("SHA-256 must be 64 hex characters: " + hash);
        }
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
                throw new IllegalArgumentException("SHA-256 must be 64 hex characters: " + hash);
            }
        }
        return normalized;
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
