package net.minecraftforge.event;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.fml.common.eventhandler.Cancelable;
import net.minecraftforge.fml.common.eventhandler.Event;

/**
 * Fired immediately before a native Brigadier command is executed on the server or client.
 *
 * <p>Unlike {@link CommandEvent}, this event represents a Brigadier command rather than a legacy
 * {@link net.minecraft.command.ICommand}. Canceling it prevents the command dispatcher from running.
 */
@Cancelable
public class BrigadierCommandEvent extends Event
{
    private final CommandDispatcher<CommandSource> dispatcher;
    private final CommandSource source;
    private final String input;

    public BrigadierCommandEvent(CommandDispatcher<CommandSource> dispatcher, CommandSource source, String input)
    {
        this.dispatcher = dispatcher;
        this.source = source;
        this.input = input;
    }

    public CommandDispatcher<CommandSource> getDispatcher()
    {
        return this.dispatcher;
    }

    public CommandSource getSource()
    {
        return this.source;
    }

    /** Normalized command input without the leading slash. */
    public String getInput()
    {
        return this.input;
    }
}
