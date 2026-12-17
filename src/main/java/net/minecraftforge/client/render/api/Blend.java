package net.minecraftforge.client.render.api;

/**
 * How a draw's fragment output combines with the target.
 *
 * <p><b>Named modes, not factors.</b> A backend would happily accept four source and four destination factors and a
 * blend equation, and then the mod author has to know that {@code (SRC_ALPHA, ONE_MINUS_SRC_ALPHA)} over opaque is
 * "normal" - while the two combinations that every effect actually uses already have names. The five here are the ones
 * observed in the pack; a sixth is a decision to make when something needs it.</p>
 *
 * <p><b>One mode for the whole pass in v1.</b> Per-attachment blending only matters for deferred composition and
 * nothing in the ecosystem asks for it yet, so {@link DrawCall} carries one value for every colour attachment.</p>
 */
public enum Blend {
    /** The fragment replaces the target. */
    REPLACE,
    /** Straight alpha: {@code src * srcA + dst * (1 - srcA)}. */
    ALPHA,
    /** Premultiplied alpha: {@code src + dst * (1 - srcA)}. */
    PREMULTIPLIED,
    /** {@code src + dst}, for light. */
    ADDITIVE,
    /** {@code dst - src}, for shadow-ish subtraction. */
    SUBTRACT
}
