package net.minecraftforge.client.chat.suggestion;

import net.minecraft.client.gui.GuiTextField;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.common.ForgeEarlyConfig;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandCompletionStateTest
{
    private static final Unsafe UNSAFE = unsafe();

    private static Unsafe unsafe()
    {
        try
        {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        }
        catch (ReflectiveOperationException failure)
        {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private static <T> T allocate(Class<T> type)
    {
        try
        {
            return type.cast(UNSAFE.allocateInstance(type));
        }
        catch (InstantiationException failure)
        {
            throw new RuntimeException(failure);
        }
    }

    private static void setField(Class<?> owner, Object target, String name, Object value) throws ReflectiveOperationException
    {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Class<?> owner, Object target, String name) throws ReflectiveOperationException
    {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    void prefixHistoryNavigationKeepsOriginalSearchPrefix() throws Exception
    {
        CommandHistory history = CommandHistory.getInstance();
        boolean previousPrivacy = ForgeEarlyConfig.commandHistoryPrivacyFilter;
        boolean previousPersist = ForgeEarlyConfig.commandHistoryPersist;
        boolean previousCompletion = ForgeEarlyConfig.commandCompletion;
        try
        {
            ForgeEarlyConfig.commandHistoryPrivacyFilter = false;
            ForgeEarlyConfig.commandHistoryPersist = false;
            ForgeEarlyConfig.commandCompletion = false;
            history.setStoragePath(null);
            history.clearAllScopes();
            history.setActiveScope("test:prefix-history");
            history.record("/time set day");
            history.record("/time set night");

            CommandCompletionController controller = allocate(CommandCompletionController.class);
            CommandCompletionSession session = allocate(CommandCompletionSession.class);
            setField(CommandCompletionSession.class, session, "listeners", new ArrayList<>());
            setField(CommandCompletionSession.class, session, "commandBlockMode", false);

            GuiTextField field = new GuiTextField(0, null, 0, 0, 100, 10);
            field.setText("/ti");
            field.setGuiResponder(controller);
            setField(CommandCompletionController.class, controller, "field", field);
            setField(CommandCompletionController.class, controller, "session", session);
            setField(CommandCompletionController.class, controller, "onTextMutated", (Runnable) () -> {});

            Method step = CommandCompletionController.class.getDeclaredMethod("tryPrefixHistoryStep", int.class);
            step.setAccessible(true);
            assertTrue((Boolean) step.invoke(controller, 1));
            assertEquals("/time set night", field.getText());
            assertEquals("/ti", getField(CommandCompletionController.class, controller, "historySearchPrefix"));
            assertTrue((Boolean) step.invoke(controller, 1));
            assertEquals("/time set day", field.getText());
            assertEquals("/ti", getField(CommandCompletionController.class, controller, "historySearchPrefix"));
            assertFalse((Boolean) step.invoke(controller, 1));
            assertEquals("/time set day", field.getText());
            assertTrue((Boolean) step.invoke(controller, -1));
            assertEquals("/time set night", field.getText());
            assertTrue((Boolean) step.invoke(controller, -1));
            assertEquals("/ti", field.getText());
        }
        finally
        {
            ForgeEarlyConfig.commandHistoryPrivacyFilter = previousPrivacy;
            ForgeEarlyConfig.commandHistoryPersist = previousPersist;
            ForgeEarlyConfig.commandCompletion = previousCompletion;
            history.setStoragePath(null);
            history.clearAllScopes();
        }
    }

    @Test
    void clearingOrHidingInputResetsLegacyRequestPrefix() throws Exception
    {
        CommandCompletionSession session = allocate(CommandCompletionSession.class);
        setField(CommandCompletionSession.class, session, "listeners", new ArrayList<>());
        setField(CommandCompletionSession.class, session, "lastLegacyPrefix", "/");
        session.updateInput("", 0, true);
        assertEquals("", getField(CommandCompletionSession.class, session, "lastLegacyPrefix"));

        setField(CommandCompletionSession.class, session, "lastLegacyPrefix", "/time ");
        session.hide();
        assertEquals("", getField(CommandCompletionSession.class, session, "lastLegacyPrefix"));
    }

    @Test
    void staleLegacyResponseIsDroppedButMatchingResponseIsMerged() throws Exception
    {
        CommandCompletionSession session = allocate(CommandCompletionSession.class);
        setField(CommandCompletionSession.class, session, "listeners", new ArrayList<>());
        session.hide();
        setField(CommandCompletionSession.class, session, "rawInput", "/time ");
        setField(CommandCompletionSession.class, session, "cursor", 6);
        setField(CommandCompletionSession.class, session, "lastLegacyPrefix", "/weather ");

        String[] previousAutoComplete = ClientCommandHandler.instance.latestAutoComplete;
        ClientCommandHandler.instance.latestAutoComplete = null;
        try
        {
            session.onLegacyServerCompletions("rain");
            assertTrue(session.getSnapshot().suggestions().isEmpty());

            setField(CommandCompletionSession.class, session, "lastLegacyPrefix", "/time ");
            session.onLegacyServerCompletions("day");
            assertEquals(List.of("day"), session.getSnapshot().suggestions().stream()
                    .map(suggestion -> suggestion.getText())
                    .toList());
        }
        finally
        {
            ClientCommandHandler.instance.latestAutoComplete = previousAutoComplete;
        }
    }
}
