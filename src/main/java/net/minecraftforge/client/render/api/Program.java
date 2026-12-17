package net.minecraftforge.client.render.api;

/**
 * A linked graphics program.
 *
 * <p>Created once and drawn with many times. The source is hashed and the object cached, so asking twice for the same
 * program is the same program - a mod does not have to keep a static field to avoid a recompile, and a mod that does
 * keep one cannot end up with two pipelines that disagree.</p>
 */
public interface Program extends AutoCloseable {

    /** What this program was created from. */
    ProgramDesc desc();

    @Override
    void close();
}
