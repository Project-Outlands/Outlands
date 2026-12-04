package net.minecraftforge.client.render.api;

/**
 * The stencil state one draw runs with: which pixels it may touch, and what it writes to the stencil of those.
 *
 * <p><b>A mask, in two steps.</b> The first draw marks the pixels it covers - a portal's opening, a selection box,
 * the silhouette of a thing that has to stay sharp while it is being smeared - and the draws after it test against
 * that mark:</p>
 *
 * <pre>{@code
 * api.draw(pass, marking.withStencil(Stencil.write(1)));       // mark what passes the depth test
 * api.draw(pass, inside.withStencil(Stencil.equal(1)));        // draw only inside the mark
 * api.draw(pass, outside.withStencil(Stencil.notEqual(1)));    // and only outside it
 * }</pre>
 *
 * <p><b>Three outcomes, three operations.</b> A fragment fails the stencil test, passes it and then fails the depth
 * test, or passes both; {@link #fail()}, {@link #depthFail()} and {@link #pass()} say what the stencil becomes in
 * each case. {@link #writeMask()} then says which bits those operations may change at all - zero is the usual
 * choice for a draw that only tests, and the reason a mask survives being read by a hundred draws.</p>
 *
 * <p><b>Where the stencil is.</b> In the depth-stencil attachment of whatever the draw renders into. The frame's
 * own target has one and it is {@code 0} when the frame begins. A target of the API's own always has one too - the
 * depth texture the mod named, or one the backend made because every pipeline here declares depth state - and a pass
 * whose depth op is {@code CLEAR} resets the stencil to {@code 0} along with the depth; a pass that keeps its depth
 * keeps whatever stencil the last pass left. The one thing that cannot honour stencil state is a game framebuffer
 * with no depth attachment at all, and a draw that names stencil state while the frame is in one is refused by name
 * rather than drawn with its mask ignored - both GL and Vulkan pass every fragment when there is no stencil to
 * test.</p>
 *
 * <p><b>Eight bits.</b> Every stencil this API draws into today has eight, so {@link #reference()} and the masks are
 * values in {@code 0..255}; the record refuses a negative one rather than letting it reach a backend whose
 * {@code uint} would turn it into something else.</p>
 *
 * @param compare     how the stencil buffer's value is compared with {@link #reference()}
 * @param reference   the value compared against, and the value {@link Op#REPLACE} writes
 * @param compareMask which bits take part in the comparison
 * @param writeMask   which bits the operations may change
 * @param fail        what happens to the stencil when the stencil test fails
 * @param depthFail   what happens when the stencil test passes and the depth test fails
 * @param pass        what happens when both pass
 */
public record Stencil(Depth.Compare compare, int reference, int compareMask, int writeMask,
                      Op fail, Op depthFail, Op pass) {

    /** What an operation does to the stencil value of a fragment. */
    public enum Op {
        /** Leave it as it is. */
        KEEP,
        /** Set it to zero. */
        ZERO,
        /** Set it to the draw's reference value. */
        REPLACE,
        /** Add one, stopping at the largest value there is. */
        INCREASE,
        /** Subtract one, stopping at zero. */
        DECREASE,
        /** Flip every bit. */
        INVERT,
        /** Add one, wrapping from the largest value to zero. */
        INCREASE_WRAP,
        /** Subtract one, wrapping from zero to the largest value. */
        DECREASE_WRAP
    }

    /** Every bit of an eight-bit stencil. */
    public static final int EVERY_BIT = 0xFF;

    public Stencil {
        if (compare == null || fail == null || depthFail == null || pass == null) {
            throw new IllegalArgumentException("a stencil state needs a comparison and an operation for each of the"
                    + " three outcomes");
        }
        if (reference < 0 || compareMask < 0 || writeMask < 0) {
            throw new IllegalArgumentException("a stencil is eight bits, so its reference (" + reference
                    + "), compare mask (" + compareMask + ") and write mask (" + writeMask
                    + ") are values from 0 to 255: a negative one would be a different number on a backend whose"
                    + " masks are unsigned");
        }
    }

    /**
     * Marks what the draw covers: every fragment that passes the depth test gets {@code reference}.
     *
     * <p>What fails the depth test is left alone, which is what makes the mark the shape of the thing as it is
     * visible rather than as it is drawn.</p>
     */
    public static Stencil write(int reference) {
        return new Stencil(Depth.Compare.ALWAYS, reference, EVERY_BIT, EVERY_BIT, Op.KEEP, Op.KEEP, Op.REPLACE);
    }

    /** Draws only where the stencil is {@code reference}, and writes nothing. */
    public static Stencil equal(int reference) {
        return new Stencil(Depth.Compare.EQUAL, reference, EVERY_BIT, 0, Op.KEEP, Op.KEEP, Op.KEEP);
    }

    /** Draws only where the stencil is not {@code reference}, and writes nothing. */
    public static Stencil notEqual(int reference) {
        return new Stencil(Depth.Compare.NOT_EQUAL, reference, EVERY_BIT, 0, Op.KEEP, Op.KEEP, Op.KEEP);
    }
}
