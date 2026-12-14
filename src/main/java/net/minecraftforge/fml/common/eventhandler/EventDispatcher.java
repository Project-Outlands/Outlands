package net.minecraftforge.fml.common.eventhandler;

/**
 * The listeners of one baked list, called by code generated for that list.
 *
 * <p>{@link EventBus#post} reaches every listener through one call site, and a call site that has seen every
 * listener class in the game cannot be inlined: every call is an indirect jump. On a measured start that dispatch was
 * most of what posting an event cost, and capability gathering alone - one event per item stack, a handful of
 * listeners each - spent 0.9 s of the main thread in it. A dispatcher is generated per list instead, so that each
 * listener's {@link java.util.function.Consumer#accept} sits in a call site of its own and the JIT can inline it.
 *
 * @see EventDispatcherFactory
 */
interface EventDispatcher
{
    void dispatch(Event event);

    /**
     * What {@link #dispatch} throws in place of the throwable a listener raised, carrying the index of that listener.
     *
     * <p>A dispatcher is shared by every thread that posts its event, so it keeps nothing that belongs to one post:
     * the index travels with the throwable. {@link EventBus#post} takes the listener's own throwable back out.
     */
    final class Failure extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        /** The index in the baked list of the listener that threw; {@code -1} when it threw before the first one. */
        final int index;

        Failure(int index, Throwable cause)
        {
            super(cause);
            this.index = index;
        }
    }
}
