package net.minecraftforge.client.render.api;

/**
 * Whether a draw tests and writes depth, and against what.
 *
 * <p>A record rather than two enums so that the illegal pair - test off but write on - cannot be constructed by
 * accident; the two presets cover everything the pack does, and a mod that wants something else states it once.</p>
 */
public record Depth(boolean test, boolean write, @org.jspecify.annotations.Nullable Compare compare) {

    /** The comparison function, named the way a person describes it rather than the way GL numbers it. */
    public enum Compare {
        NEVER,
        LESS,
        LESS_OR_EQUAL,
        EQUAL,
        /** The two values differ. For depth it is rarely what anyone means; for a {@link Stencil} mask it is half of every effect. */
        NOT_EQUAL,
        GREATER_OR_EQUAL,
        GREATER,
        ALWAYS
    }

    public Depth {
        if (!test && write) {
            throw new IllegalArgumentException("a draw cannot write depth without testing it: the value it would write"
                    + " is the value it did not compare");
        }
        if (test && compare == null) {
            throw new IllegalArgumentException("depth testing needs a comparison");
        }
    }

    /** No test, no write. */
    public static final Depth OFF = new Depth(false, false, null);

    /** Test against what is there, do not change it: the default for opaque geometry. */
    public static final Depth READ = new Depth(true, false, Compare.LESS_OR_EQUAL);

    /** Test and write: the first opaque pass. */
    public static final Depth READ_WRITE = new Depth(true, true, Compare.LESS_OR_EQUAL);
}
