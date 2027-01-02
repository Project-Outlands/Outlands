package net.minecraftforge.client.render.registry;

import org.jspecify.annotations.Nullable;

/**
 * One-shot hand-off across an existing vanilla virtual call. Keeping the call instruction, signature and body
 * in place matters: 1.12 mods inject both at those call sites and inside the methods. This is deliberately not
 * an ambient world-view flag. Only the expected entry, receiver and subject can claim the view; a redirected,
 * repeated or unmarked call defaults to {@link RenderView#OTHER}. The claimed call can report one value back
 * through the same expectation, which is how a virtual call with a fixed signature answers its caller. Callers
 * close each expectation in a finally block, including if an override never called super. Render-thread
 * implementation detail, not a render event.
 */
public final class RenderCall implements AutoCloseable {
    public enum Entry { WORLD_BATCH, ENTITY_STATIC, ENTITY_BODY, LIVING_BODY, TILE_WORLD, TILE_COORDS }

    // Keep one reusable slot per nesting depth. A closed slot retains no view, entity, receiver or world.
    private static final class Stack {
        final RenderCall root = new RenderCall(this, null);
        RenderCall top = root;
    }
    private static final ThreadLocal<Stack> CALLS = ThreadLocal.withInitial(Stack::new);
    private static final RenderCall EMPTY = new RenderCall(null, null);

    private final @Nullable Stack stack;
    private final @Nullable RenderCall outer;
    private @Nullable RenderCall next;
    private @Nullable Entry entry;
    private @Nullable Entry claimed;
    private @Nullable Boolean handled;
    private @Nullable Object receiver, subject;
    private RenderView view = RenderView.OTHER;

    private RenderCall(@Nullable Stack stack, @Nullable RenderCall outer) {
        this.stack = stack;
        this.outer = outer;
    }

    /** Mark only the specific call to RenderGlobal.renderEntities from the game world renderer. */
    public static RenderCall worldBatch(Object renderer, Object frustum) {
        return RenderView.hasConsumers() ? push(Entry.WORLD_BATCH, renderer, frustum, RenderView.OTHER) : EMPTY;
    }

    /** The world origin and actual matrices are not known until inside the batch; this claims only provenance. */
    public static boolean takeWorldBatch(Object renderer, Object frustum) {
        return CALLS.get().top.claim(Entry.WORLD_BATCH, renderer, frustum);
    }

    public static RenderCall expect(Entry entry, Object receiver, Object subject, RenderView view) {
        // Most calls without portable consumers (and nested direct calls after claim) need no hand-off at all.
        if (view == RenderView.OTHER && CALLS.get().top.entry == null) return EMPTY;
        return push(entry, receiver, subject, view);
    }

    private static RenderCall push(Entry entry, Object receiver, Object subject, RenderView view) {
        Stack stack = CALLS.get();
        RenderCall parent = stack.top;
        if (parent.next == null) parent.next = new RenderCall(stack, parent);
        RenderCall call = parent.next;
        call.entry = entry;
        call.receiver = receiver;
        call.subject = subject;
        call.view = view;
        stack.top = call;
        return call;
    }

    public static RenderView take(Entry entry, Object receiver, Object subject) {
        RenderCall call = CALLS.get().top;
        return call.claim(entry, receiver, subject) ? call.view : RenderView.OTHER;
    }

    private boolean claim(Entry expected, Object receiver, Object subject) {
        if (entry == null || entry != expected || this.receiver != receiver || this.subject != subject) return false;
        claimed = expected;
        entry = null;
        return true;
    }

    /**
     * Reports back through the expectation that was opened for this very call and has been claimed. A redirected,
     * nested or unmarked call reports into nothing, and so does a second report.
     *
     * @return whether an expectation was waiting for this report
     */
    public static boolean report(Entry entry, Object receiver, Object subject, boolean handled) {
        RenderCall call = CALLS.get().top;
        if (call.stack == null || call.claimed != entry || call.receiver != receiver || call.subject != subject) {
            return false;
        }
        call.claimed = null;
        call.handled = handled;
        return true;
    }

    /** What the call reported back through this expectation; false when it reported nothing. */
    public boolean handled() {
        return Boolean.TRUE.equals(handled);
    }

    @Override public void close() {
        if (this == EMPTY) return;
        if (stack.top != this) throw new IllegalStateException("render calls must close in reverse opening order");
        stack.top = outer;
        entry = null;
        claimed = null;
        handled = null;
        receiver = subject = null;
        view = RenderView.OTHER;
    }
}
