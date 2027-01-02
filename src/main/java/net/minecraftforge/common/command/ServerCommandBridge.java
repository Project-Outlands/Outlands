package net.minecraftforge.common.command;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.command.CommandHandler;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandManager;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.common.command.network.CommandNetworkHandler;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * Static facade connecting {@link MinecraftServer} lifecycle, {@link CommandHandler},
 * {@link BrigadierCommandManager}, and player command-tree synchronization.
 */
public final class ServerCommandBridge
{
    private static final Map<MinecraftServer, BrigadierCommandManager> MANAGERS = Collections.synchronizedMap(new WeakHashMap<>());

    private ServerCommandBridge() {}

    public static BrigadierCommandManager getManager(MinecraftServer server)
    {
        return MANAGERS.computeIfAbsent(server, s -> new BrigadierCommandManager());
    }

    public static void initializeServer(MinecraftServer server)
    {
        if (server == null)
        {
            return;
        }
        ICommandManager cmdMgr = server.getCommandManager();
        Map<String, ICommand> legacy = cmdMgr instanceof CommandHandler ch ? ch.getCommands() : Collections.emptyMap();
        Commands.EnvironmentType env = server.isDedicatedServer()
                ? Commands.EnvironmentType.DEDICATED
                : Commands.EnvironmentType.INTEGRATED;
        getManager(server).initializeServer(server, legacy, env);
    }

    public static void onLegacyCommandRegistered(@Nullable MinecraftServer server, ICommand command)
    {
        if (server != null && command != null)
        {
            getManager(server).onLegacyCommandRegistered(command, server);
            syncAllPlayers(server);
        }
    }

    public static boolean isNativeBrigadierCommand(@Nullable MinecraftServer server, String commandName)
    {
        if (server == null)
        {
            return false;
        }
        return getManager(server).isNativeBrigadierCommand(commandName);
    }

    public static int executeNative(MinecraftServer server, ICommandSender sender, String rawInput)
    {
        return getManager(server).executeNative(sender, server, rawInput);
    }

    public static CompletableFuture<Suggestions> getSuggestions(
            MinecraftServer server,
            CommandSource source,
            String rawInput,
            int cursor,
            @Nullable BlockPos targetPos
    )
    {
        return getManager(server).getSuggestions(source, rawInput, cursor, targetPos);
    }

    public static RootCommandNode<CommandSource> getFilteredRoot(MinecraftServer server, CommandSource source)
    {
        return getManager(server).getFilteredRoot(source);
    }

    /**
     * Re-sends the permission-filtered command tree to a player (e.g., after OP/deop or reload).
     */
    public static void syncPlayerCommands(EntityPlayerMP player)
    {
        CommandNetworkHandler.sendCommandTree(player);
    }

    /**
     * Syncs all currently connected players on {@code server}.
     */
    public static void syncAllPlayers(MinecraftServer server)
    {
        if (server == null || server.getPlayerList() == null)
        {
            return;
        }
        for (EntityPlayerMP player : server.getPlayerList().getPlayers())
        {
            syncPlayerCommands(player);
        }
    }

    public static void stopServer(MinecraftServer server)
    {
        if (server == null) MANAGERS.clear();
        else MANAGERS.remove(server);
    }

    /**
     * Event listener registered on the FML/Forge event bus to push command trees on player login.
     */
    public static final class SyncListener
    {
        @SubscribeEvent
        public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event)
        {
            if (event.player instanceof EntityPlayerMP mp)
            {
                syncPlayerCommands(mp);
            }
        }
    }
}
