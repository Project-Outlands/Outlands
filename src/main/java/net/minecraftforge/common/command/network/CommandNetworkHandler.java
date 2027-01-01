package net.minecraftforge.common.command.network;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.ServerCommandBridge;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

import javax.annotation.Nullable;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Registers the {@code OUTLANDS_CMD} FML custom payload channel for Brigadier command tree
 * synchronization and transaction-ID-tagged suggestion requests.
 *
 * <p>Because this uses a custom FML channel rather than modifying vanilla packet IDs,
 * Outlands clients automatically fall back to vanilla {@code CPacketTabComplete} when
 * connected to non-Outlands 1.12.2 servers.</p>
 */
public final class CommandNetworkHandler
{
    public static final String CHANNEL_NAME = "OUTLANDS_CMD";

    private static SimpleNetworkWrapper channel;
    private static boolean registered = false;

    @Nullable
    private static Consumer<PacketSyncCommandTree> clientTreeListener;
    @Nullable
    private static BiConsumer<Integer, Suggestions> clientSuggestionsListener;

    private CommandNetworkHandler() {}

    public static synchronized void register()
    {
        if (registered)
        {
            return;
        }
        channel = NetworkRegistry.INSTANCE.newSimpleChannel(CHANNEL_NAME);
        channel.registerMessage(PacketSyncCommandTree.Handler.class, PacketSyncCommandTree.class, 0, Side.CLIENT);
        channel.registerMessage(PacketRequestSuggestions.Handler.class, PacketRequestSuggestions.class, 1, Side.SERVER);
        channel.registerMessage(PacketSuggestionsResponse.Handler.class, PacketSuggestionsResponse.class, 2, Side.CLIENT);
        registered = true;
    }

    public static void setClientListeners(
            @Nullable Consumer<PacketSyncCommandTree> treeListener,
            @Nullable BiConsumer<Integer, Suggestions> suggestionsListener
    )
    {
        clientTreeListener = treeListener;
        clientSuggestionsListener = suggestionsListener;
    }

    public static void sendCommandTree(EntityPlayerMP player)
    {
        if (!registered || player == null || player.getServer() == null)
        {
            return;
        }
        CommandSource source = CommandSource.fromSender(player, player.getServer());
        RootCommandNode<CommandSource> filtered = ServerCommandBridge.getFilteredRoot(player.getServer(), source);
        channel.sendTo(new PacketSyncCommandTree(filtered), player);
    }

    public static void sendSuggestionRequest(int transactionId, String input, int cursor, @Nullable BlockPos targetPos)
    {
        if (!registered)
        {
            return;
        }
        channel.sendToServer(new PacketRequestSuggestions(transactionId, input, cursor, targetPos));
    }

    public static void sendSuggestionsResponse(EntityPlayerMP player, int transactionId, Suggestions suggestions)
    {
        if (!registered || player == null)
        {
            return;
        }
        channel.sendTo(new PacketSuggestionsResponse(transactionId, suggestions), player);
    }

    static void handleClientTreeSync(PacketSyncCommandTree packet)
    {
        Consumer<PacketSyncCommandTree> listener = clientTreeListener;
        if (listener != null)
        {
            listener.accept(packet);
        }
    }

    static void handleClientSuggestionsResponse(PacketSuggestionsResponse packet)
    {
        BiConsumer<Integer, Suggestions> listener = clientSuggestionsListener;
        if (listener != null)
        {
            listener.accept(packet.getTransactionId(), packet.getSuggestions());
        }
    }
}
