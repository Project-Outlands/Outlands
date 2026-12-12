package net.minecraftforge.fml.common.eventhandler;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Type;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import net.minecraftforge.fml.common.FMLLog;

/**
 * Builds, for one baked listener list, a class that calls its listeners without a shared call site.
 *
 * <p>The generated class holds the per-listener constants - the listener, its generic filter, whether it wants
 * cancelled events - and one static method per listener that does nothing but call its
 * {@link Consumer#accept(Object)}. That method's call site only ever sees one lambda class, so the JIT inlines it;
 * the loop in {@link EventBus#post}, whose one call site sees every listener in the game, cannot.
 *
 * <p>Nothing of a post is kept on the generated class. It is shared by every thread that posts its event, so the
 * event's generic type is a local of {@code dispatch} and the index of a listener that throws travels with the
 * throwable ({@link EventDispatcher.Failure}). In a field, either would be one post's state read by another: with the
 * generic type, that handed a listener an event of a type it never asked for.
 *
 * <p>What is generated for each element of the list, in the list's order:
 * <ul>
 *   <li>a phase marker: {@code event.setPhase(...)};</li>
 *   <li>an {@link ASMEventHandler}: the cancel check, the generic filter, then the listener through its own call
 *       method;</li>
 *   <li>a listener behind a context setter, or any other {@link IEventListener}: a direct call or an interface call.</li>
 * </ul>
 *
 * <p>The class is a hidden class in this package: nothing refers to it by name, so it needs no unique name, it does
 * not enter the class loader's tables, and it goes away with the dispatcher. Generating it costs 0.1 ms for a small
 * list and 0.3 ms for a fifty-listener one, paid once per list on its first post; a list whose dispatcher cannot be
 * built keeps using the loop in {@code post}.
 */
final class EventDispatcherFactory
{
    private static final String PACKAGE = "net/minecraftforge/fml/common/eventhandler/";
    private static final String EVENT = PACKAGE + "Event";
    private static final String LISTENER = PACKAGE + "IEventListener";
    private static final String GENERIC = PACKAGE + "IGenericEvent";
    private static final String PRIORITY = PACKAGE + "EventPriority";
    private static final String CONTEXT_SETTER = PACKAGE + "EventBus$ContextSetterEventListener";
    private static final String FAILURE = PACKAGE + "EventDispatcher$Failure";
    private static final String TYPE = "Ljava/lang/reflect/Type;";
    private static final String CONSUMER = "Ljava/util/function/Consumer;";
    private static final String CONSUMER_ARRAY = "[Ljava/util/function/Consumer;";
    private static final String TYPE_ARRAY = "[Ljava/lang/reflect/Type;";
    private static final String LISTENER_ARRAY = "[L" + LISTENER + ";";
    private static final String INIT_DESCRIPTOR = "(" + CONSUMER_ARRAY + TYPE_ARRAY + "[Z" + LISTENER_ARRAY + ")V";

    private static final MethodHandles.Lookup LOOKUP = lookup();
    private static final AtomicInteger IDS = new AtomicInteger();

    /** Whether dispatchers are built at all; off for the tests that want the loop in {@code post}, and for good when the context has to be set per listener. */
    static volatile boolean enabled = LOOKUP != null && !ASMEventHandler.GETCONTEXT;
    private static boolean warned;

    private EventDispatcherFactory()
    {
    }

    private static MethodHandles.Lookup lookup()
    {
        try
        {
            return MethodHandles.privateLookupIn(EventBus.class, MethodHandles.lookup());
        }
        catch (Throwable t)
        {
            // No access to the package: the loop in post() does the same work, only slower.
            FMLLog.log.debug("No lookup for generated event dispatchers", t);
            return null;
        }
    }

    /**
     * @param listeners the baked list, phase markers included
     * @return a dispatcher for it, or {@code null} when there is nothing to gain or one could not be built
     */
    static EventDispatcher create(IEventListener[] listeners)
    {
        if (!enabled)
        {
            return null;
        }

        try
        {
            return build(listeners);
        }
        catch (Throwable t)
        {
            if (!warned)
            {
                warned = true;
                FMLLog.log.warn("Could not build an event dispatcher; posting will go through the loop in EventBus.post", t);
            }
            return null;
        }
    }

    private static EventDispatcher build(IEventListener[] listeners) throws Throwable
    {
        int count = listeners.length;
        Consumer<Event>[] handlers = new Consumer[count];
        Type[] filters = new Type[count];
        boolean[] receiveCanceled = new boolean[count];
        IEventListener[] others = new IEventListener[count];
        boolean anyHandler = false;
        boolean anyFilter = false;

        for (int i = 0; i < count; i++)
        {
            IEventListener listener = listeners[i];
            Class<?> kind = listener.getClass();
            if (kind == ASMEventHandler.class)
            {
                ASMEventHandler handler = (ASMEventHandler) listener;
                handlers[i] = handler.handler();
                filters[i] = handler.filter();
                receiveCanceled[i] = handler.receiveCanceled();
                anyHandler = true;
                anyFilter |= filters[i] != null;
            }
            else if (kind != EventPriority.class)
            {
                others[i] = listener;
            }
        }

        // A list of nothing but phase markers and plain listeners has no call site worth specializing.
        if (!anyHandler)
        {
            return null;
        }

        String self = PACKAGE + "EventDispatcher$" + IDS.getAndIncrement();
        Class<?> generated = LOOKUP.defineHiddenClass(generate(self, listeners, anyFilter), false).lookupClass();
        return (EventDispatcher) LOOKUP
            .findConstructor(generated, MethodType.methodType(void.class, Consumer[].class, Type[].class, boolean[].class, IEventListener[].class))
            .invoke(handlers, filters, receiveCanceled, others);
    }

    private static byte[] generate(String self, IEventListener[] listeners, boolean anyFilter)
    {
        // No COMPUTE_FRAMES: it resolves the common supertype of merged references by loading classes, which for
        // generated code is both slow and a way to load mod classes early. The frames here are written out: dispatch
        // keeps its state in locals, so every jump target states them.
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, self, null,
            "java/lang/Object", new String[]{PACKAGE + "EventDispatcher"});
        field(writer, Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "handlers", CONSUMER_ARRAY);
        field(writer, Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "filters", TYPE_ARRAY);
        field(writer, Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "receiveCanceled", "[Z");
        field(writer, Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "others", LISTENER_ARRAY);

        MethodVisitor init = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", INIT_DESCRIPTOR, null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 1);
        init.visitFieldInsn(Opcodes.PUTFIELD, self, "handlers", CONSUMER_ARRAY);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 2);
        init.visitFieldInsn(Opcodes.PUTFIELD, self, "filters", TYPE_ARRAY);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 3);
        init.visitFieldInsn(Opcodes.PUTFIELD, self, "receiveCanceled", "[Z");
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 4);
        init.visitFieldInsn(Opcodes.PUTFIELD, self, "others", LISTENER_ARRAY);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(2, 5);
        init.visitEnd();

        // dispatch(Event) keeps what belongs to one post in locals - the event's generic type when a listener filters
        // on it, and the index of the listener being called - and nothing on the class. The dispatcher is shared by
        // every thread that posts this event, and a field would hold one post's state while another is dispatching.
        int typeSlot = 2;
        int indexSlot = anyFilter ? 3 : 2;
        int throwableSlot = indexSlot + 1;
        Object[] locals = anyFilter
            ? new Object[]{ self, EVENT, "java/lang/reflect/Type", Opcodes.INTEGER }
            : new Object[]{ self, EVENT, Opcodes.INTEGER };

        MethodVisitor dispatch = writer.visitMethod(Opcodes.ACC_PUBLIC, "dispatch", "(L" + EVENT + ";)V", null, null);
        Label start = new Label();
        Label end = new Label();
        Label failed = new Label();
        dispatch.visitCode();
        dispatch.visitTryCatchBlock(start, end, failed, null);
        if (anyFilter)
        {
            // The event's generic type does not change while it is dispatched, so it is read once.
            dispatch.visitVarInsn(Opcodes.ALOAD, 1);
            dispatch.visitTypeInsn(Opcodes.CHECKCAST, GENERIC);
            dispatch.visitMethodInsn(Opcodes.INVOKEINTERFACE, GENERIC, "getGenericType", "()" + TYPE, true);
            dispatch.visitVarInsn(Opcodes.ASTORE, typeSlot);
        }
        dispatch.visitInsn(Opcodes.ICONST_M1);
        dispatch.visitVarInsn(Opcodes.ISTORE, indexSlot);
        dispatch.visitLabel(start);

        for (int i = 0; i < listeners.length; i++)
        {
            IEventListener listener = listeners[i];
            Class<?> kind = listener.getClass();

            // So that a throw names the listener it came from, the way the loop's index does.
            dispatch.visitLdcInsn(i);
            dispatch.visitVarInsn(Opcodes.ISTORE, indexSlot);

            if (kind == EventPriority.class)
            {
                dispatch.visitVarInsn(Opcodes.ALOAD, 1);
                dispatch.visitFieldInsn(Opcodes.GETSTATIC, PRIORITY, ((EventPriority) listener).name(), "L" + PRIORITY + ";");
                dispatch.visitMethodInsn(Opcodes.INVOKEVIRTUAL, EVENT, "setPhase", "(L" + PRIORITY + ";)V", false);
            }
            else if (kind == ASMEventHandler.class)
            {
                handler(dispatch, self, i, anyFilter, typeSlot, locals);
            }
            else if (kind == EventBus.ContextSetterEventListener.class)
            {
                dispatch.visitVarInsn(Opcodes.ALOAD, 0);
                dispatch.visitFieldInsn(Opcodes.GETFIELD, self, "others", LISTENER_ARRAY);
                dispatch.visitLdcInsn(i);
                dispatch.visitInsn(Opcodes.AALOAD);
                dispatch.visitTypeInsn(Opcodes.CHECKCAST, CONTEXT_SETTER);
                dispatch.visitVarInsn(Opcodes.ALOAD, 1);
                dispatch.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CONTEXT_SETTER, "invokeDirect", "(L" + EVENT + ";)V", false);
            }
            else
            {
                dispatch.visitVarInsn(Opcodes.ALOAD, 0);
                dispatch.visitFieldInsn(Opcodes.GETFIELD, self, "others", LISTENER_ARRAY);
                dispatch.visitLdcInsn(i);
                dispatch.visitInsn(Opcodes.AALOAD);
                dispatch.visitVarInsn(Opcodes.ALOAD, 1);
                dispatch.visitMethodInsn(Opcodes.INVOKEINTERFACE, LISTENER, "invoke", "(L" + EVENT + ";)V", true);
            }
        }
        dispatch.visitLabel(end);
        dispatch.visitInsn(Opcodes.RETURN);

        // catch (Throwable throwable) { throw new EventDispatcher.Failure(index, throwable); }
        dispatch.visitLabel(failed);
        dispatch.visitFrame(Opcodes.F_FULL, locals.length, locals, 1, new Object[]{ "java/lang/Throwable" });
        dispatch.visitVarInsn(Opcodes.ASTORE, throwableSlot);
        dispatch.visitTypeInsn(Opcodes.NEW, FAILURE);
        dispatch.visitInsn(Opcodes.DUP);
        dispatch.visitVarInsn(Opcodes.ILOAD, indexSlot);
        dispatch.visitVarInsn(Opcodes.ALOAD, throwableSlot);
        dispatch.visitMethodInsn(Opcodes.INVOKESPECIAL, FAILURE, "<init>", "(ILjava/lang/Throwable;)V", false);
        dispatch.visitInsn(Opcodes.ATHROW);
        dispatch.visitMaxs(4, throwableSlot + 1);
        dispatch.visitEnd();

        for (int i = 0; i < listeners.length; i++)
        {
            if (listeners[i].getClass() != ASMEventHandler.class)
            {
                continue;
            }
            // The point of the whole thing: one call site per listener, which sees that listener's lambda and no other.
            MethodVisitor call = writer.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, "call" + i,
                "(" + CONSUMER + "L" + EVENT + ";)V", null, null);
            call.visitCode();
            call.visitVarInsn(Opcodes.ALOAD, 0);
            call.visitVarInsn(Opcodes.ALOAD, 1);
            call.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/Consumer", "accept", "(Ljava/lang/Object;)V", true);
            call.visitInsn(Opcodes.RETURN);
            call.visitMaxs(2, 2);
            call.visitEnd();
        }

        writer.visitEnd();
        return writer.toByteArray();
    }

    /** One listener of the list: the cancel check, then the generic filter, then the call. */
    private static void handler(MethodVisitor mv, String self, int index, boolean anyFilter, int typeSlot, Object[] locals)
    {
        Label cancelled = new Label();
        Label go = new Label();
        Label call = new Label();
        Label skip = new Label();

        // if (event.isCanceled() && event.isCancelable() && !receiveCanceled[index]) skip;
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, EVENT, "isCanceled", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFNE, cancelled);
        mv.visitJumpInsn(Opcodes.GOTO, go);
        mv.visitLabel(cancelled);
        mv.visitFrame(Opcodes.F_FULL, locals.length, locals, 0, null);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, EVENT, "isCancelable", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFEQ, go);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "receiveCanceled", "[Z");
        mv.visitLdcInsn(index);
        mv.visitInsn(Opcodes.BALOAD);
        mv.visitJumpInsn(Opcodes.IFEQ, skip);
        mv.visitLabel(go);
        mv.visitFrame(Opcodes.F_FULL, locals.length, locals, 0, null);

        if (anyFilter)
        {
            // if (filters[index] != null && filters[index] != event's generic type) skip;
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitFieldInsn(Opcodes.GETFIELD, self, "filters", TYPE_ARRAY);
            mv.visitLdcInsn(index);
            mv.visitInsn(Opcodes.AALOAD);
            mv.visitJumpInsn(Opcodes.IFNULL, call);
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitFieldInsn(Opcodes.GETFIELD, self, "filters", TYPE_ARRAY);
            mv.visitLdcInsn(index);
            mv.visitInsn(Opcodes.AALOAD);
            mv.visitVarInsn(Opcodes.ALOAD, typeSlot);
            mv.visitJumpInsn(Opcodes.IF_ACMPNE, skip);
            mv.visitLabel(call);
            mv.visitFrame(Opcodes.F_FULL, locals.length, locals, 0, null);
        }

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "handlers", CONSUMER_ARRAY);
        mv.visitLdcInsn(index);
        mv.visitInsn(Opcodes.AALOAD);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, self, "call" + index, "(" + CONSUMER + "L" + EVENT + ";)V", false);
        mv.visitLabel(skip);
        mv.visitFrame(Opcodes.F_FULL, locals.length, locals, 0, null);
    }

    private static void field(ClassWriter writer, int access, String name, String descriptor)
    {
        writer.visitField(access, name, descriptor, null, null).visitEnd();
    }
}
