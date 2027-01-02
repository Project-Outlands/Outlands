package net.minecraftforge.client.chat.suggestion;

import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.client.settings.KeyCombination;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.input.InputSnapshot;
import org.lwjgl.input.Keyboard;

/** Rebinding for the reverse history search used by command and chat completion. */
@SideOnly(Side.CLIENT)
public final class CommandHistorySearchKey
{
    /** Ctrl+R by default. */
    public static final KeyBinding COMMAND_HISTORY_SEARCH = new KeyBinding(
        "key.outlands.commandHistorySearch",
        KeyCombination.of(Keyboard.KEY_R, KeyModifier.CONTROL),
        "key.categories.outlands"
    );

    private CommandHistorySearchKey() {}

    public static void register()
    {
        ClientRegistry.registerKeyBinding(COMMAND_HISTORY_SEARCH);
    }

    static boolean matches(int keyCode)
    {
        return matches(keyCode, Keyboard.getEventSnapshot());
    }

    static boolean matches(int keyCode, InputSnapshot snapshot)
    {
        return COMMAND_HISTORY_SEARCH.getKeyCombination().matchesEvent(keyCode, snapshot);
    }
}
