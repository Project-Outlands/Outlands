package net.minecraftforge.client.render.api;

/**
 * A compute program.
 *
 * <p>Its own type rather than a {@link ProgramDesc} with no vertex stage: a compute pipeline has no vertex input, no
 * topology, no attachments and a different set of bindings, so a shared type would be a type with half its fields
 * meaningless. What it shares with a graphics program is the source and its reflection, which is where the sharing
 * actually is.</p>
 */
public record ComputeDesc(String source) {

    public ComputeDesc {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("a compute program needs a source");
        }
    }
}
