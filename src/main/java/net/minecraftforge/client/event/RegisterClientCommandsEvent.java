package net.minecraftforge.client.event;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * Fired on {@link net.minecraftforge.common.MinecraftForge#EVENT_BUS} on the client side
 * to register client-only Brigadier commands. Mirrors NeoForge's {@code RegisterClientCommandsEvent}.
 */
@SideOnly(Side.CLIENT)
public class RegisterClientCommandsEvent extends Event
{
    private final CommandDispatcher<CommandSource> dispatcher;
    private final Commands.CommandBuildContext buildContext;

    public RegisterClientCommandsEvent(
            CommandDispatcher<CommandSource> dispatcher,
            Commands.CommandBuildContext buildContext
    )
    {
        this.dispatcher = dispatcher;
        this.buildContext = buildContext;
    }

    public CommandDispatcher<CommandSource> getDispatcher()
    {
        return this.dispatcher;
    }

    public Commands.CommandBuildContext getBuildContext()
    {
        return this.buildContext;
    }
}
