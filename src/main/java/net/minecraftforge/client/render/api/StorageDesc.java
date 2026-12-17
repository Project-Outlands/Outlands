package net.minecraftforge.client.render.api;

/**
 * A shader-visible buffer, by the name its shader reads or writes.
 *
 * <p>Declared per program with an access mode, because that is what the backend has to know to synchronise: a buffer a
 * compute pass wrote and a draw reads has to be made visible between them, and no backend can infer that from the
 * shader.</p>
 */
public record StorageDesc(String name, int bytes, Access access) {

    public StorageDesc {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("a storage buffer needs the name its shader uses");
        }
        if (access == null) {
            throw new IllegalArgumentException("a storage buffer needs an access mode");
        }
        if (bytes <= 0) {
            throw new IllegalArgumentException("a storage buffer needs a positive size, got " + bytes);
        }
    }
}
