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
     * @return the index in the baked list of the listener that was being called when {@link #dispatch} threw, or
     *         {@code -1} when it threw before reaching the first one
     */
    int failedIndex();
}
