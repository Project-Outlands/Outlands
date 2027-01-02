package net.minecraftforge.client.render.api;

/**
 * A pass, created from a {@link PassDesc} and used by the draws that name it.
 *
 * <p><b>Render thread only, valid for one frame.</b> Nest ordinary passes in stack order. Their draws keep
 * their position relative to surrounding game draws, not the time of {@code close()}. Close in a finally block
 * or with try-with-resources to restore the enclosing target and viewport even on failure:</p>
 *
 * <pre>{@code
 * try (Pass off = api.pass(PassDesc.clearing(target, color, 0, 0, 0, 0, null))) {
 *     api.draw(off, ...);
 * }
 * // the frame is drawing where it was before
 * }</pre>
 *
 * <p>For an {@linkplain PassDesc#at(String) anchored pass}, closing seals the recording; it does not cancel
 * it or run it early. The boundary consumes the pass even if still open. A closed, consumed or previous-frame
 * pass refuses further submissions. Repeated closes are harmless.</p>
 */
public interface Pass extends AutoCloseable {

    /** What this pass was created from. */
    PassDesc desc();

    /**
     * The drawable pixel extent, expressed as {@code (0, 0, width, height)}. Scissors are relative to this
     * viewport's top left, not to the window. An ordinary current pass borrows the viewport of the enclosing
     * draw target; a named pass uses its attachments. An anchored current pass cannot report an extent while
     * recording: its viewport will only be known at the boundary.
     *
     * @throws IllegalStateException if the pass is not usable here or the viewport is not yet known
     */
    Rect viewport();

    /**
     * Whether a draw submitted now can rely on a depth attachment. Named targets answer from their attachments;
     * an ordinary current pass checks the actual draw destination. An anchored current pass returns false:
     * the destination at its boundary is not yet known. This says nothing about sampling depth.
     *
     * @throws IllegalStateException if the pass is not usable here
     */
    boolean hasDepth();

    /** Ends the ordinary scope or seals the anchored recording. Idempotent. */
    @Override
    void close();
}
