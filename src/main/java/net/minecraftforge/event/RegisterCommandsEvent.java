package net.minecraftforge.event;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.fml.common.eventhandler.Event;

/**
 * Fired on {@link net.minecraftforge.common.MinecraftForge#EVENT_BUS} when server commands
 * are initialized or reloaded. Mirrors NeoForge/Forge's {@code RegisterCommandsEvent}.
 */
public class RegisterCommandsEvent extends Event
{
    private final CommandDispatcher<CommandSource> dispatcher;
    private final Commands.EnvironmentType environment;
    private final Commands.CommandBuildContext buildContext;

    public RegisterCommandsEvent(
            CommandDispatcher<CommandSource> dispatcher,
            Commands.EnvironmentType environment,
            Commands.CommandBuildContext buildContext
    )
    {
        this.dispatcher = dispatcher;
        this.environment = environment;
        this.buildContext = buildContext;
    }

    public CommandDispatcher<CommandSource> getDispatcher()
    {
        return this.dispatcher;
    }

    public Commands.EnvironmentType getCommandSelection()
    {
        return this.environment;
    }

    public Commands.CommandBuildContext getBuildContext()
    {
        return this.buildContext;
    }
}
