package net.minecraftforge.fml.common.eventhandler;

import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.eventhandler.impl.*;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

/**
 * @author ZZZank
 */
public class EventBusTest {

    @Test
    public void registerInstance() {
        var bus = new EventBus();

        var listeners = new InstanceListeners();
        bus.register(listeners);

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertEquals(event.id, listeners.recorded);
        Assertions.assertEquals(
            List.of(EventPriority.HIGHEST, EventPriority.NORMAL, EventPriority.LOWEST),
            listeners.triggered
        );
    }

    @Test
    public void registerStatic() {
        var bus = new EventBus();

        bus.register(StaticListeners.class);

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertEquals(event.id, StaticListeners.recorded);
        Assertions.assertEquals(
            List.of(EventPriority.HIGHEST, EventPriority.NORMAL, EventPriority.LOWEST),
            StaticListeners.triggered
        );
    }

    @Test
    public void registerAbnormal() {
        var bus = new EventBus();

        bus.register(AbnormalListeners.Actual.class);

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertTrue(AbnormalListeners.nonVoid, "listener with non-void return type is valid");
    }

    @Test
    public void registerIllegalParamType() throws Exception {
        var bus = new EventBus();

        var listener = new AbnormalListeners.IllegalParamType();

        var method = EventBus.class.getDeclaredMethod(
            "register",
            Class.class, Object.class, Method.class, ModContainer.class
        );
        method.setAccessible(true);
        method.invoke(
            bus,
            ExampleEvent.class,
            listener,
            AbnormalListeners.IllegalParamType.class.getMethod("onEvent", Object.class),
            Loader.instance().getMinecraftModContainer()
        );

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertEquals(event.id, listener.captured);
    }

    @Test
    public void registerNonPublic() {
        var bus = new EventBus();

        // static
        {
            bus.register(NonPublicListeners.class);

            var event = new ExampleEvent();
            bus.post(event);
            Assertions.assertEquals(Set.of("packaged static", "protected static"), event.sink);

            bus.unregister(NonPublicListeners.class);
        }

        // instance
        {
            var listener = new NonPublicListeners.OverrideWithNoSub();
            bus.register(listener);

            var event = new ExampleEvent();
            bus.post(event);
            Assertions.assertEquals(Set.of("packaged", "protected (subclass)"), event.sink);

            bus.unregister(listener);
        }
    }

    @Test
    public void addListenerReceivesEventsInPriorityOrder() {
        var bus = new EventBus();
        var order = new java.util.ArrayList<String>();

        // Registered out of order on purpose: the list is ordered by priority, not by registration.
        bus.addListener(ExampleEvent.class, EventPriority.LOWEST, e -> order.add("lowest"), null);
        bus.addListener(ExampleEvent.class, EventPriority.HIGHEST, e -> order.add("highest"), null);
        bus.addListener(ExampleEvent.class, EventPriority.NORMAL, e -> order.add("normal"), null);

        bus.post(new ExampleEvent());

        Assertions.assertEquals(List.of("highest", "normal", "lowest"), order);
    }

    @Test
    public void removeListenerStopsDelivery() {
        var bus = new EventBus();
        var seen = new java.util.ArrayList<String>();
        IEventListener kept = e -> seen.add("kept");
        IEventListener removed = e -> seen.add("removed");

        bus.addListener(ExampleEvent.class, EventPriority.NORMAL, kept, null);
        bus.addListener(ExampleEvent.class, EventPriority.NORMAL, removed, null);
        bus.removeListener(removed);

        bus.post(new ExampleEvent());

        Assertions.assertEquals(List.of("kept"), seen);
    }

    @Test
    public void shutdownReleasesListeners() throws Exception {
        var bus = new EventBus();

        // Programmatic listeners are the ones that would otherwise outlive the bus: the listener list lives on the
        // event class, so nothing about dropping the bus releases them. Assert the release itself - post() being
        // blocked by the shutdown flag would pass even if nothing were ever unregistered.
        bus.addListener(ExampleEvent.class, EventPriority.NORMAL, e -> { }, null);
        Assertions.assertFalse(registeredListeners(bus).isEmpty(), "precondition: the listener was tracked");

        bus.shutdown();

        Assertions.assertTrue(registeredListeners(bus).isEmpty(),
                "shutdown must drop every listener the bus registered");
        Assertions.assertFalse(bus.post(new ExampleEvent()), "a shut down bus must not post");
    }

    private static java.util.Map<?, ?> registeredListeners(EventBus bus) throws Exception {
        var field = EventBus.class.getDeclaredField("listeners");
        field.setAccessible(true);
        return (java.util.Map<?, ?>) field.get(bus);
    }

    @Test
    public void cancelableEvent() {
        // The annotation used to be compiled into a constant-returning override by the transformer. Now the answer
        // comes from the probe, and getting it wrong would silently make every @Cancelable event non-cancelable.
        var event = new CancelableEvents.CancelableEvent();
        event.setCanceled(true);
        Assertions.assertTrue(event.isCanceled());

        var bus = new EventBus();
        Assertions.assertTrue(bus.post(event), "post returns true when the event is cancelable and canceled");
    }

    @Test
    public void nonCancelableEvent() {
        var event = new CancelableEvents.NonCancelableEvent();
        Assertions.assertThrows(
            UnsupportedOperationException.class,
            () -> event.setCanceled(true),
            "setCanceled on a non-cancelable event must throw"
        );
    }

    @Test
    public void canceledEventIsSkippedWhenReceiveCanceledIsFalse() {
        // The dispatch checks !canceled, !cancelable and receiveCanceled in that order now. The three terms are
        // or-ed, so the answer must not depend on the order - but the short circuit does, so pin the outcome.
        var bus = new EventBus();
        var listener = new CancelableEvents.SkipCanceled();
        bus.register(listener);

        var canceled = new CancelableEvents.CancelableEvent();
        canceled.setCanceled(true);
        bus.post(canceled);
        Assertions.assertEquals(0, listener.calls, "a canceled event must not reach receiveCanceled = false");

        bus.post(new CancelableEvents.CancelableEvent());
        Assertions.assertEquals(1, listener.calls, "an uncanceled event must reach it");
    }

    @Test
    public void nonCancelableEventReachesListenerWithReceiveCanceledFalse() {
        // Nothing can cancel this class, so the cancelable lookup is never consulted and the listener always runs.
        var bus = new EventBus();
        var listener = new CancelableEvents.NonCancelableListener();
        bus.register(listener);

        bus.post(new CancelableEvents.NonCancelableEvent());
        Assertions.assertEquals(1, listener.calls);
    }

    @Test
    public void handWrittenCancelableOverrideWins() {
        // A handwritten override must beat the annotation probe, which only answers for classes using the base impl.
        var event = new CancelableEvents.HandWritten();
        Assertions.assertTrue(event.isCancelable());
        event.setCanceled(true);
        Assertions.assertTrue(event.isCanceled());
    }

    @Test
    public void subclassEventsReachSuperclassListeners() {
        var bus = new EventBus();
        var parent = new PolymorphicEvents.ParentListener();
        var child = new PolymorphicEvents.ChildListener();
        bus.register(parent);
        bus.register(child);

        // The transformer chained each class's list to its superclass's. The probe has to do the same, or listeners
        // registered on a common base event would silently stop firing for every subclass event.
        bus.post(new PolymorphicEvents.ChildEvent());
        Assertions.assertEquals(1, parent.calls, "superclass listeners fire for subclass events");
        Assertions.assertEquals(1, child.calls);

        // One-way: a superclass event must not reach subclass listeners.
        bus.post(new PolymorphicEvents.ParentEvent());
        Assertions.assertEquals(2, parent.calls);
        Assertions.assertEquals(1, child.calls, "subclass listeners must not fire for superclass events");
    }

    @Test
    public void registersEventWithoutNoArgConstructor() {
        // Types such as TextureStitchEvent$Pre cannot be instantiated; the probe resolves what posting resolves.
        var bus = new EventBus();
        var seen = new java.util.ArrayList<String>();
        bus.addListener(ParameterlessByConstruction.class, EventPriority.NORMAL, e -> seen.add("heard"), null);

        bus.post(new ParameterlessByConstruction(7));
        Assertions.assertEquals(List.of("heard"), seen);
    }

    @Test
    public void refusesHandWrittenListThatCannotBeReached() {
        // Registering into the probe's list would succeed and then never fire, since posting goes through the
        // override. A clear failure is the only useful answer that does not need to manufacture an instance.
        var bus = new EventBus();
        var error = Assertions.assertThrows(IllegalArgumentException.class,
                () -> bus.addListener(HandwrittenListWithoutNoArgCtor.class, EventPriority.NORMAL, e -> { }, null));

        Assertions.assertTrue(error.getMessage().contains("no-arg constructor"), error.getMessage());
    }

    @Test
    public void typedDispatchReachesEveryKindOfListenerInOrder() throws Exception {
        var bus = new EventBus();
        var order = new java.util.ArrayList<String>();

        // A mod listener, which is exactly an ASMEventHandler: the kind the loop calls without the interface.
        bus.register(new Recorder(order, "method"));
        // A subclass that overrode invoke(): it has to stay on the interface path, or its override is skipped.
        Method method = Recorder.class.getDeclaredMethod("onEvent", ExampleEvent.class);
        bus.addListener(ExampleEvent.class, EventPriority.NORMAL, new OverridingHandler(new Recorder(order, "super"), method), null);
        // Plain listeners, and with them the phase markers the baked list is interleaved with.
        bus.addListener(ExampleEvent.class, EventPriority.LOWEST, e -> order.add("lambda:" + e.getPhase()), null);
        bus.addListener(ExampleEvent.class, EventPriority.HIGHEST, e -> order.add("lambda:" + e.getPhase()), null);

        bus.post(new ExampleEvent());

        Assertions.assertEquals(
            List.of("lambda:HIGHEST", "method:NORMAL", "override", "super:NORMAL", "lambda:LOWEST"), order);
    }

    /** Every scenario below runs twice: through the generated dispatcher, and through the loop in post(). */
    private static void forEachDispatchMode(java.util.function.Consumer<String> body) {
        for (boolean dispatchers : new boolean[]{true, false}) {
            String mode = dispatchers ? "dispatcher" : "loop";
            EventDispatcherFactory.enabled = dispatchers;
            try {
                body.accept(mode);
            } finally {
                EventDispatcherFactory.enabled = true;
            }
        }
    }

    @Test
    public void aListOfModListenersGetsADispatcher() throws Exception {
        var order = new java.util.ArrayList<String>();
        Method method = Recorder.class.getDeclaredMethod("onEvent", ExampleEvent.class);
        ASMEventHandler handler = new ASMEventHandler(new Recorder(order, "a"), method, null);

        // Stated on its own: a dispatcher that could not be built here would make every other test pass
        // without testing one.
        EventDispatcher dispatcher = EventDispatcherFactory.create(new IEventListener[]{EventPriority.NORMAL, handler});
        Assertions.assertNotNull(dispatcher);

        dispatcher.dispatch(new ExampleEvent());
        Assertions.assertEquals(List.of("a:NORMAL"), order);

        // A listener that throws takes its index with it: nothing of a post is kept on the dispatcher.
        Method boom = Throwing.class.getDeclaredMethod("boom", ExampleEvent.class);
        EventDispatcher failing = EventDispatcherFactory.create(new IEventListener[]{
                EventPriority.NORMAL, new ASMEventHandler(new Throwing(order), boom, null)});
        EventDispatcher.Failure failure = Assertions.assertThrows(EventDispatcher.Failure.class,
                () -> failing.dispatch(new ExampleEvent()));
        Assertions.assertEquals(1, failure.index);
        Assertions.assertInstanceOf(IllegalStateException.class, failure.getCause());

        // Nothing to specialize in a list without a mod listener.
        Assertions.assertNull(EventDispatcherFactory.create(new IEventListener[]{EventPriority.NORMAL, e -> { }}));
    }

    @Test
    public void dispatchersAndTheLoopAgreeOnEveryKindOfListener() {
        forEachDispatchMode(mode -> {
            try {
                var bus = new EventBus();
                var order = new java.util.ArrayList<String>();

                // A mod listener, which is exactly an ASMEventHandler: the kind the dispatcher specializes.
                bus.register(new Recorder(order, "method"));
                // A subclass that overrode invoke(): it has to be called through the interface either way.
                Method method = Recorder.class.getDeclaredMethod("onEvent", ExampleEvent.class);
                bus.addListener(ExampleEvent.class, EventPriority.NORMAL, new OverridingHandler(new Recorder(order, "super"), method), null);
                // Plain listeners, and with them the phase markers the baked list is interleaved with.
                bus.addListener(ExampleEvent.class, EventPriority.LOWEST, e -> order.add("lambda:" + e.getPhase()), null);
                bus.addListener(ExampleEvent.class, EventPriority.HIGHEST, e -> order.add("lambda:" + e.getPhase()), null);

                bus.post(new ExampleEvent());

                Assertions.assertEquals(
                    List.of("lambda:HIGHEST", "method:NORMAL", "override", "super:NORMAL", "lambda:LOWEST"), order, mode);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    @Test
    public void aCancelledEventSkipsWhatItSkippedBefore() {
        forEachDispatchMode(mode -> {
            var bus = new EventBus();
            var order = new java.util.ArrayList<String>();
            Cancelling listeners = new Cancelling(order);
            bus.register(listeners);

            listeners.cancel = true;
            Assertions.assertTrue(bus.post(new CancelableEvents.CancelableEvent()), mode);
            Assertions.assertEquals(List.of("cancel", "receives"), order, mode);

            order.clear();
            listeners.cancel = false;
            Assertions.assertFalse(bus.post(new CancelableEvents.CancelableEvent()), mode);
            Assertions.assertEquals(List.of("cancel", "skipped", "receives", "lowest"), order, mode);
        });
    }

    @Test
    public void genericListenersOnlyGetTheirOwnType() {
        forEachDispatchMode(mode -> {
            var bus = new EventBus();
            var order = new java.util.ArrayList<String>();
            bus.register(new GenericListeners(order));

            bus.post(new GenericExample());

            Assertions.assertEquals(List.of("example"), order, mode);
        });
    }

    @Test
    public void genericListenersOnlyGetTheirOwnTypeWhenPostsOverlap() {
        forEachDispatchMode(mode -> {
            // A dispatcher is shared by every thread that posts its event, and AttachCapabilitiesEvent is posted for
            // item stacks, worlds, chunks and tile entities from different threads at once. The generic type of a
            // post has to stay with that post, or a listener gets an event of a type it never asked for.
            var bus = new EventBus();
            var listeners = new TypeChecking();
            bus.register(listeners);

            runFor(500,
                    () -> bus.post(new GenericOf<>(ExampleEvent.class, new ExampleEvent())),
                    () -> bus.post(new GenericOf<>(String.class, "s")));

            Assertions.assertEquals(0, listeners.wrong.get(), "a listener got an event of another generic type, " + mode);
            Assertions.assertTrue(listeners.examples.get() > 0 && listeners.strings.get() > 0, "both types were posted, " + mode);
        });
    }

    @Test
    public void genericListenersOnlyGetTheirOwnTypeWhenAListenerPostsInside() {
        forEachDispatchMode(mode -> {
            var bus = new EventBus();
            var listener = new Reposter(bus);
            bus.register(listener);

            bus.post(new GenericOf<>(ExampleEvent.class, new ExampleEvent()));

            // "string:String" is the nested post, which the lowest listener does want. The outer event is an
            // ExampleEvent and must not reach it, although a String event has just been dispatched from inside.
            Assertions.assertEquals(List.of("example", "string:String"), listener.seen, mode);
        });
    }

    /** Runs each body in its own thread until {@code millis} have passed, then waits for the threads to stop. */
    private static void runFor(long millis, Runnable... bodies) {
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        var threads = new java.util.ArrayList<Thread>();
        for (Runnable body : bodies) {
            var thread = new Thread(() -> {
                while (!stop.get()) {
                    body.run();
                }
            });
            threads.add(thread);
            thread.start();
        }
        try {
            Thread.sleep(millis);
            stop.set(true);
            for (Thread thread : threads) {
                thread.join();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        } finally {
            stop.set(true);
        }
    }

    @Test
    public void aThrowingListenerIsReportedWithItsIndex() {
        forEachDispatchMode(mode -> {
            var order = new java.util.ArrayList<String>();
            var reported = new java.util.ArrayList<Object>();
            var bus = new EventBus((b, event, listeners, index, throwable) -> {
                reported.add(index);
                reported.add(listeners[index]);
                reported.add(throwable);
            });
            bus.register(new Throwing(order));

            // highest marker, first, normal marker, boom, lowest marker, last
            var thrown = Assertions.assertThrows(IllegalStateException.class, () -> bus.post(new ExampleEvent()), mode);

            Assertions.assertEquals(List.of("first", "boom"), order, mode);
            Assertions.assertEquals(3, reported.get(0), mode);
            Assertions.assertSame(thrown, reported.get(2), mode);
            Assertions.assertTrue(reported.get(1).toString().contains("boom"), mode);
        });
    }

    @Test
    public void changingTheListRebuildsTheDispatcher() {
        forEachDispatchMode(mode -> {
            var bus = new EventBus();
            var order = new java.util.ArrayList<String>();
            Recorder a = new Recorder(order, "a");
            Recorder b = new Recorder(order, "b");

            bus.register(a);
            bus.register(b);
            bus.post(new ExampleEvent());

            bus.unregister(a);
            bus.post(new ExampleEvent());

            bus.register(new Recorder(order, "c"));
            bus.post(new ExampleEvent());

            Assertions.assertEquals(
                List.of("a:NORMAL", "b:NORMAL", "b:NORMAL", "b:NORMAL", "c:NORMAL"), order, mode);
        });
    }

    public static class Cancelling {
        final List<String> order;
        boolean cancel = true;

        public Cancelling(List<String> order) {
            this.order = order;
        }

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public void cancel(CancelableEvents.CancelableEvent event) {
            order.add("cancel");
            if (cancel) {
                event.setCanceled(true);
            }
        }

        @SubscribeEvent(priority = EventPriority.NORMAL)
        public void skipped(CancelableEvents.CancelableEvent event) {
            order.add("skipped");
        }

        @SubscribeEvent(priority = EventPriority.NORMAL, receiveCanceled = true)
        public void receives(CancelableEvents.CancelableEvent event) {
            order.add("receives");
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void lowest(CancelableEvents.CancelableEvent event) {
            order.add("lowest");
        }
    }

    public static class GenericExample extends GenericEvent<ExampleEvent> {
        public GenericExample() {
            super(ExampleEvent.class);
        }
    }

    public static class GenericListeners {
        final List<String> order;

        public GenericListeners(List<String> order) {
            this.order = order;
        }

        @SubscribeEvent
        public void onExample(GenericEvent<ExampleEvent> event) {
            order.add("example");
        }

        @SubscribeEvent
        public void onString(GenericEvent<String> event) {
            order.add("string");
        }

        @SubscribeEvent
        public void onAnything(GenericEvent<?> event) {
            order.add("anything");
        }
    }

    /** One generic event class for many types, the way AttachCapabilitiesEvent is. */
    public static class GenericOf<T> extends GenericEvent<T> {
        final T object;

        public GenericOf(Class<T> type, T object) {
            super(type);
            this.object = object;
        }
    }

    public static class TypeChecking {
        final java.util.concurrent.atomic.AtomicInteger examples = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger strings = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger wrong = new java.util.concurrent.atomic.AtomicInteger();

        @SubscribeEvent
        public void onExample(GenericOf<ExampleEvent> event) {
            if (event.object instanceof ExampleEvent) examples.incrementAndGet(); else wrong.incrementAndGet();
        }

        @SubscribeEvent
        public void onString(GenericOf<String> event) {
            if (event.object instanceof String) strings.incrementAndGet(); else wrong.incrementAndGet();
        }
    }

    /** Posts a String event from inside the dispatch of an ExampleEvent one. */
    public static class Reposter {
        final EventBus bus;
        final List<String> seen = new java.util.ArrayList<>();
        private boolean posted;

        public Reposter(EventBus bus) {
            this.bus = bus;
        }

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public void onExample(GenericOf<ExampleEvent> event) {
            seen.add("example");
            if (!posted) {
                posted = true;
                bus.post(new GenericOf<>(String.class, "s"));
            }
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void onString(GenericOf<String> event) {
            seen.add("string:" + event.object.getClass().getSimpleName());
        }
    }

    public static class Throwing {
        final List<String> order;

        public Throwing(List<String> order) {
            this.order = order;
        }

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public void first(ExampleEvent event) {
            order.add("first");
        }

        @SubscribeEvent(priority = EventPriority.NORMAL)
        public void boom(ExampleEvent event) {
            order.add("boom");
            throw new IllegalStateException("boom");
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void last(ExampleEvent event) {
            order.add("last");
        }
    }

    public static class Recorder {
        final List<String> order;
        private final String name;

        public Recorder(List<String> order, String name) {
            this.order = order;
            this.name = name;
        }

        @SubscribeEvent
        public void onEvent(ExampleEvent event) {
            order.add(name + ":" + event.getPhase());
        }
    }

    /** An ASMEventHandler that overrode invoke(): the bus must not take the shortcut for it. */
    public static class OverridingHandler extends ASMEventHandler {
        private final List<String> order;

        public OverridingHandler(Recorder target, Method method) throws Exception {
            super(target, method, null);
            this.order = target.order;
        }

        @Override
        public void invoke(Event event) {
            order.add("override");
            super.invoke(event);
        }
    }

    private static class ParameterlessByConstruction extends Event {
        ParameterlessByConstruction(@SuppressWarnings("unused") int unused) {
        }
    }

    /** Replaces the per-class list with its own and has no public no-arg constructor: unreachable by design. */
    private static class HandwrittenListWithoutNoArgCtor extends Event {
        private final ListenerList own = new ListenerList();

        HandwrittenListWithoutNoArgCtor(@SuppressWarnings("unused") int unused) {
        }

        @Override
        public ListenerList getListenerList() {
            return own;
        }
    }
}
