package net.minecraftforge.client.render.api;

/**
 * Draw parameters read from a buffer instead of from the call.
 *
 * <p>The shape is fixed by both backends' indirect structures: a count, an instance count, a first index, a vertex
 * offset and a first instance, laid out per {@link #stride()}. The mod filling it is expected to have written the same
 * five fields in the same order, which is why the stride is part of the description rather than implied.</p>
 */
public record DrawIndirect(Storage commands, int offset, int count, int stride) {

    public DrawIndirect {
        if (commands == null) {
            throw new IllegalArgumentException("indirect drawing reads a buffer; none was given");
        }
        if (count < 0 || offset < 0 || stride <= 0) {
            throw new IllegalArgumentException("bad indirect range: offset " + offset + ", count " + count
                    + ", stride " + stride);
        }
    }
}
