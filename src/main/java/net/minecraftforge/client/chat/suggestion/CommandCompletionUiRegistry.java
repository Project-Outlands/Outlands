package net.minecraftforge.client.chat.suggestion;

import net.minecraft.client.gui.GuiTextField;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry allowing third-party mods to replace or customize the command completion UI
 * without reimplementing {@link CommandCompletionSession}.
 */
@SideOnly(Side.CLIENT)
public final class CommandCompletionUiRegistry
{
    private static final List<Entry> FACTORIES = new CopyOnWriteArrayList<>();

    private CommandCompletionUiRegistry() {}

    /**
     * Registers a custom completion UI factory. Higher priority wins.
     */
    public static void register(ICommandCompletionUi.Factory factory, int priority)
    {
        if (factory == null)
        {
            return;
        }
        FACTORIES.add(new Entry(factory, priority));
        FACTORIES.sort(Comparator.comparingInt((Entry e) -> e.priority).reversed());
    }

    public static void unregister(ICommandCompletionUi.Factory factory)
    {
        FACTORIES.removeIf(e -> e.factory == factory);
    }

    public static ICommandCompletionUi create(GuiTextField field, CommandCompletionSession session)
    {
        for (Entry entry : FACTORIES)
        {
            ICommandCompletionUi ui = entry.factory.create(field, session);
            if (ui != null)
            {
                return ui;
            }
        }
        return new DefaultCommandCompletionUi();
    }

    private record Entry(ICommandCompletionUi.Factory factory, int priority) {}
}
