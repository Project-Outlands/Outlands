package net.minecraftforge.client.render.api;

/**
 * How many workgroups a dispatch launches.
 *
 * <p>Groups, not threads: a workgroup's size is the shader's own {@code local_size}, and a caller that had to
 * multiply by it would be a caller that has to know the shader's declaration.</p>
 */
public record DispatchSize(int groupsX, int groupsY, int groupsZ) {

    public DispatchSize {
        if (groupsX < 0 || groupsY < 0 || groupsZ < 0) {
            throw new IllegalArgumentException("a dispatch cannot launch a negative number of groups");
        }
    }

    /** One dimension, the common case. */
    public static DispatchSize x(int groups) {
        return new DispatchSize(groups, 1, 1);
    }
}
