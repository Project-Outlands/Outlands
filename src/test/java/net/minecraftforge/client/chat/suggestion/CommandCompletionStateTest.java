package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import net.minecraft.client.gui.FontRenderer;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    private static ICommandCompletionUi disabledUi()
    {
        return new ICommandCompletionUi()
        {
            @Override public boolean usesSession() { return false; }
            @Override public void renderGhostText(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot) {}
            @Override public void renderSyntaxHighlight(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot) {}
            @Override public void renderOverlay(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot, int mouseX, int mouseY) {}
            @Override public boolean handleMouseWheel(GuiTextField field, CompletionSnapshot snapshot, int mouseX, int mouseY, int wheelDelta) { return false; }
            @Override public CommandCompletionSession.TextEdit handleMouseClick(GuiTextField field, CommandCompletionSession session, CompletionSnapshot snapshot, int mouseX, int mouseY, int mouseButton) { return null; }
        };
    }

    @Test
    void snapshotDefensivelyCopiesLists()
    {
        List<CompletionSnapshot.HighlightSpan> spans = new ArrayList<>();
        spans.add(new CompletionSnapshot.HighlightSpan(0, 1, CompletionSnapshot.SpanKind.SLASH, 0));
        List<String> hints = new ArrayList<>(List.of("hint"));
        List<Suggestion> suggestions = new ArrayList<>(List.of(new Suggestion(StringRange.at(0), "day")));

        CompletionSnapshot snapshot = new CompletionSnapshot(
                "/time ", 6, true, false, "", spans, null, -1, hints, suggestions, -1, null, false);
        spans.clear();
        hints.clear();
        suggestions.clear();

        assertEquals(1, snapshot.highlightSpans().size());
        assertEquals(List.of("hint"), snapshot.usageHints());
        assertEquals(1, snapshot.suggestions().size());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.suggestions().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.highlightSpans().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.usageHints().clear());
    }

    @Test
    void pageAndBoundaryNavigationClampsToTheSuggestionList() throws Exception
    {
        List<Suggestion> suggestions = new ArrayList<>();
        for (int index = 0; index < 25; index++)
        {
            suggestions.add(new Suggestion(StringRange.at(0), "candidate" + index));
        }

        CommandCompletionSession session = allocate(CommandCompletionSession.class);
        setField(CommandCompletionSession.class, session, "listeners", new ArrayList<>());
        setField(CommandCompletionSession.class, session, "highlightSpans", new ArrayList<>());
        setField(CommandCompletionSession.class, session, "usageHints", new ArrayList<>());
        setField(CommandCompletionSession.class, session, "suggestions", suggestions);
        setField(CommandCompletionSession.class, session, "visible", true);
        setField(CommandCompletionSession.class, session, "selectedIndex", -1);
        setField(CommandCompletionSession.class, session, "rawInput", "/");
        setField(CommandCompletionSession.class, session, "cursor", 1);
        setField(CommandCompletionSession.class, session, "historyQuery", "");

        session.moveSelection(10);
        assertEquals(9, session.getSnapshot().selectedIndex());
        session.moveSelection(10);
        assertEquals(19, session.getSnapshot().selectedIndex());
        session.moveSelection(10);
        assertEquals(24, session.getSnapshot().selectedIndex());
        session.moveSelection(-10);
        assertEquals(14, session.getSnapshot().selectedIndex());

        session.selectFirst();
        assertEquals(0, session.getSnapshot().selectedIndex());
        session.moveSelection(-10);
        assertEquals(0, session.getSnapshot().selectedIndex());
        session.selectLast();
        assertEquals(24, session.getSnapshot().selectedIndex());
    }

    @Test
    void prefixHistoryNavigationKeepsOriginalSearchPrefix() throws Exception
    {
        CommandHistory history = CommandHistory.getInstance();
        try
        {
            history.setStoragePath(null);
            history.clearAllScopes();
            history.setActiveScope("test:prefix-history");
            history.record("/time set day");
            history.record("/time set night");

            CommandCompletionController controller = allocate(CommandCompletionController.class);
            CommandCompletionSession session = allocate(CommandCompletionSession.class);
            setField(CommandCompletionSession.class, session, "listeners", new ArrayList<>());
            setField(CommandCompletionSession.class, session, "highlightSpans", new ArrayList<>());
            setField(CommandCompletionSession.class, session, "usageHints", new ArrayList<>());
            setField(CommandCompletionSession.class, session, "suggestions", new ArrayList<>());
            setField(CommandCompletionSession.class, session, "commandBlockMode", false);

            GuiTextField field = new GuiTextField(0, null, 0, 0, 100, 10);
            field.setText("/ti");
            field.setGuiResponder(controller);
            setField(CommandCompletionController.class, controller, "field", field);
            setField(CommandCompletionController.class, controller, "session", session);
            setField(CommandCompletionController.class, controller, "onTextMutated", (Runnable) () -> {});
            setField(CommandCompletionController.class, controller, "ui", disabledUi());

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
            history.setStoragePath(null);
            history.clearAllScopes();
        }
    }

    @Test
    void ghostTextRemainsCommandOnlyAfterModeRemoval() throws Exception
    {
        CommandHistory history = CommandHistory.getInstance();
        boolean previousGhost = ForgeEarlyConfig.commandGhostText;
        try
        {
            ForgeEarlyConfig.commandGhostText = true;
            history.setStoragePath(null);
            history.clearAllScopes();
            history.setActiveScope("test:command-ghost");
            history.record("/give @p minecraft:diamond_sword 1");

            CommandCompletionSession chat = allocate(CommandCompletionSession.class);
            setField(CommandCompletionSession.class, chat, "listeners", new ArrayList<>());
            chat.updateInput("hello", 5, true);
            assertNull(chat.getSnapshot().ghostSuffix());

            CommandCompletionSession command = allocate(CommandCompletionSession.class);
            setField(CommandCompletionSession.class, command, "listeners", new ArrayList<>());
            setField(CommandCompletionSession.class, command, "commandBlockMode", false);
            setField(CommandCompletionSession.class, command, "rawInput", "/giv");
            setField(CommandCompletionSession.class, command, "cursor", 4);
            Method computeGhost = CommandCompletionSession.class.getDeclaredMethod("computeHistoryGhost", String.class, int.class);
            computeGhost.setAccessible(true);
            computeGhost.invoke(command, "/giv", 4);
            assertEquals("e @p minecraft:diamond_sword 1",
                    getField(CommandCompletionSession.class, command, "ghostSuffix"));
        }
        finally
        {
            ForgeEarlyConfig.commandGhostText = previousGhost;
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
        setField(CommandCompletionSession.class, session, "highlightSpans", new ArrayList<>());
        setField(CommandCompletionSession.class, session, "usageHints", new ArrayList<>());
        setField(CommandCompletionSession.class, session, "suggestions", new ArrayList<>());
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
