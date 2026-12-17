package net.minecraftforge.client.render.api;

/**
 * A pass, created from a {@link PassDesc} and used by the draws that name it.
 *
 * <p>An object rather than a begin/end pair, because a pass is recorded, not entered: the draws that name it are
 * appended to the frame in order, which is what keeps a mod's draw at the moment the mod called it.</p>
 *
 * <p><b>Closing it is what ends it.</b> A pass that names a target makes that target current for everything recorded
 * after it, and the frame has to be told when to stop - otherwise every draw the game issues afterwards would land in
 * the mod's image. {@code close()} records the return to the target that was current before, so the scope of a pass is
 * the scope of the mod's own block:</p>
 *
 * <pre>{@code
 * try (Pass off = api.pass(PassDesc.clearing(target, color, 0, 0, 0, 0, null))) {
 *     api.draw(off, ...);
 * }
 * // the frame is drawing where it was before
 * }</pre>
 *
 * <p>Closing is idempotent, and a pass with no target - {@link PassDesc#current()} - has nothing to end.</p>
 */
public interface Pass extends AutoCloseable {

    /** What this pass was created from. */
    PassDesc desc();

    /** Ends the pass: the frame draws where it did before. Idempotent. */
    @Override
    void close();
}
