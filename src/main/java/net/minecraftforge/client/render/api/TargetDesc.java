package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A set of colour attachments and an optional depth attachment.
 *
 * <p><b>Not a texture.</b> The attachments are textures, and this is the grouping a pass renders into; the same
 * texture may be an attachment of one target and the sampled input of another pass. Separating them is what makes
 * "render to A, read A while writing B" expressible without a special case.</p>
 */
public record TargetDesc(List<Texture> colors, @Nullable Texture depth) {

    public TargetDesc {
        colors = List.copyOf(colors);
        if (colors.isEmpty() && depth == null) {
            throw new IllegalArgumentException("a target with no attachments has nowhere to draw");
        }
        for (Texture color : colors) {
            if (color == null) {
                throw new IllegalArgumentException("a target's colour attachments must not contain null");
            }
        }
    }

    /** One colour attachment, no depth: the shape almost every effect starts with. */
    public static TargetDesc color(Texture color) {
        return new TargetDesc(List.of(color), null);
    }
}
