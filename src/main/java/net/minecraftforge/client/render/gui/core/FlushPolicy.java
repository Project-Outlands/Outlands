package net.minecraftforge.client.render.gui.core;

import java.util.Objects;

/** Decides whether queued GUI quads must be flushed before the next draw state is applied. */
public final class FlushPolicy {
    private Key accepted;

    /** Returns true when queued quads cannot be joined to {@code next}. */
    public boolean shouldFlush(Key next, int queuedQuads, int maxQuadsPerFlush) {
        if (maxQuadsPerFlush <= 0) throw new IllegalArgumentException("maxQuadsPerFlush must be positive");
        if (queuedQuads <= 0) return false;
        return queuedQuads >= maxQuadsPerFlush || (accepted != null && !accepted.matches(next));
    }

    /** Records the state of the most recently flushed batch. */
    public void accept(Key next) {
        accepted = Objects.requireNonNull(next, "next");
    }

    public void reset() {
        accepted = null;
    }

    /** The draw state that must remain stable within one batch. */
    public record Key(Object image, int blend, int depth, GuiScale.PixelRect scissor) {
        public boolean matches(Key other) {
            return image == other.image && blend == other.blend && depth == other.depth
                    && Objects.equals(scissor, other.scissor);
        }
    }
}
