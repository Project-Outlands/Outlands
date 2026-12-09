/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.common.eventhandler;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.function.Consumer;

import net.minecraftforge.fml.common.ModContainer;

import org.apache.logging.log4j.ThreadContext;
import org.objectweb.asm.Type;

public class ASMEventHandler implements IEventListener
{
    static final boolean GETCONTEXT = Boolean.parseBoolean(System.getProperty("fml.LogContext", "false"));

    /** The listener itself. Never null: the factory hands back a lambda or throws. */
    private final Consumer<Event> handler;
    /** What the event's generic type has to be for this listener to want it; null when it takes any. */
    private final java.lang.reflect.Type filter;
    private final SubscribeEvent subInfo;
    private final ModContainer owner;
    private final String readable;

    @Deprecated
    public ASMEventHandler(Object target, Method method, ModContainer owner) throws Exception
    {
        this(target, method, owner, false);
    }

    public ASMEventHandler(Object target, Method method, ModContainer owner, boolean isGeneric) throws Exception
    {
        this.owner = owner;
        subInfo = method.getAnnotation(SubscribeEvent.class);
        readable = "ASM: " + target + " " + method.getName() + Type.getMethodDescriptor(method);

        this.handler = EventListenerFactory.createRawListener(
            method,
            Modifier.isStatic(method.getModifiers()),
            target
        );
        this.filter = isGeneric && method.getGenericParameterTypes()[0] instanceof ParameterizedType parameterized
            ? parameterized.getActualTypeArguments()[0]
            : null;
    }

    @Override
    public void invoke(Event event)
    {
        invokeDirect(event);
    }

    /**
     * What {@link #invoke} does, for a caller that has already checked this is exactly an {@code ASMEventHandler}.
     *
     * <p>{@code final} so the bus's loop over its listeners is a call with one possible target, which the JIT
     * inlines. The interface call it replaces cannot be inlined: that one call site sees every listener class in the
     * game, and on a measured start the dispatch was most of what posting an event cost.
     */
    public final void invokeDirect(Event event)
    {
        if (GETCONTEXT)
            ThreadContext.put("mod", owner == null ? "" : owner.getName());
        // isCanceled() is a field read, isCancelable() resolves the event class through a
        // ClassValue. An event that was never cancelled is dispatched either way, so asking the
        // cheap one first keeps the lookup off the path every event takes. The three terms are
        // ORed, so the order does not change the answer.
        if (!event.isCanceled() || !event.isCancelable() || subInfo.receiveCanceled())
        {
            if (filter == null || filter == ((IGenericEvent<?>) event).getGenericType())
            {
                handler.accept(event);
            }
        }
        if (GETCONTEXT)
            ThreadContext.remove("mod");
    }

    /** The listener itself, for {@link EventDispatcherFactory}. */
    final Consumer<Event> handler()
    {
        return handler;
    }

    /** What the event's generic type has to be for this listener to want it; null when it takes any. */
    final java.lang.reflect.Type filter()
    {
        return filter;
    }

    /** Whether this listener still wants an event that was cancelled. */
    final boolean receiveCanceled()
    {
        return subInfo.receiveCanceled();
    }

    public EventPriority getPriority()
    {
        return subInfo.priority();
    }

    public String toString()
    {
        return readable;
    }
}
