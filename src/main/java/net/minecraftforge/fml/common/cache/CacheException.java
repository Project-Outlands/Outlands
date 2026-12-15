package net.minecraftforge.fml.common.cache;

import javax.annotation.Nullable;
import java.io.IOException;

/**
 * A cache failure whose kind is part of the cache contract.
 *
 * <p>Ordinary filesystem failures that are not specific to caching remain plain {@link IOException}s.</p>
 */
public final class CacheException extends IOException {

    public enum Kind {
        /** A symbolic link or another unsafe path component was found. */
        UNSAFE_PATH,
        /** The bytes do not match the hash recorded for them. */
        HASH_MISMATCH,
        /** The entry was written by a format this build cannot read. */
        STALE_FORMAT,
        /** The source could not be read and no usable cached value exists. */
        IO
    }

    private final Kind kind;

    private CacheException(Kind kind, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public static CacheException unsafePath(String message, @Nullable Throwable cause) {
        return new CacheException(Kind.UNSAFE_PATH, message, cause);
    }

    public static CacheException hashMismatch(String message, @Nullable Throwable cause) {
        return new CacheException(Kind.HASH_MISMATCH, message, cause);
    }

    public static CacheException staleFormat(String message, @Nullable Throwable cause) {
        return new CacheException(Kind.STALE_FORMAT, message, cause);
    }

    public static CacheException io(String message, @Nullable Throwable cause) {
        return new CacheException(Kind.IO, message, cause);
    }

    public Kind kind() {
        return kind;
    }
}
