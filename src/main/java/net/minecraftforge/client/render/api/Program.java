package net.minecraftforge.client.render.api;

/**
 * A handle to a graphics program. Compiled code may be cached by source and layout; callers must not
 * rely on object identity. Closing one handle does not invalidate another or cancel submitted draws.
 */
public interface Program extends AutoCloseable {

    /** What this program was created from. */
    ProgramDesc desc();

    @Override
    void close();
}
