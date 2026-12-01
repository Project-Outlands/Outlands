package net.minecraftforge.client.render.api;

/**
 * A pass, created from a {@link PassDesc} and used by the draws that follow it.
 *
 * <p>An object rather than a begin/end pair, because a pass is recorded, not entered: the draws that name it are
 * appended to the frame in order, and the backend derives when the pass starts and ends from where they are. That is
 * what keeps a mod's draw at the moment the mod called it.</p>
 */
public interface Pass {

    /** What this pass was created from. */
    PassDesc desc();
}
