package net.minecraftforge.common.command.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.ServerCommandBridge;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import javax.annotation.Nullable;

/**
 * C2S packet requesting dynamic server-side suggestions with a monotonic {@code transactionId}
 * to eliminate out-of-order response races.
 */
public class PacketRequestSuggestions implements IMessage
{
    private int transactionId;
    private String input = "";
    private int cursor;
    @Nullable
    private BlockPos targetPos;

    public PacketRequestSuggestions() {}

    public PacketRequestSuggestions(int transactionId, String input, int cursor, @Nullable BlockPos targetPos)
    {
        this.transactionId = transactionId;
        this.input = input != null ? input : "";
        this.cursor = cursor;
        this.targetPos = targetPos;
    }

    @Override
    public void fromBytes(ByteBuf buf)
    {
        PacketBuffer pb = new PacketBuffer(buf);
        this.transactionId = pb.readVarInt();
        this.input = pb.readString(32767);
        this.cursor = pb.readVarInt();
        this.targetPos = pb.readBoolean() ? pb.readBlockPos() : null;
    }

    @Override
    public void toBytes(ByteBuf buf)
    {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeVarInt(this.transactionId);
        pb.writeString(this.input);
        pb.writeVarInt(this.cursor);
        pb.writeBoolean(this.targetPos != null);
        if (this.targetPos != null)
        {
            pb.writeBlockPos(this.targetPos);
        }
    }

    public static final class Handler implements IMessageHandler<PacketRequestSuggestions, IMessage>
    {
        @Override
        public IMessage onMessage(PacketRequestSuggestions message, MessageContext ctx)
        {
            EntityPlayerMP player = ctx.getServerHandler().player;
            if (player == null || player.getServer() == null)
            {
                return null;
            }
            player.getServer().addScheduledTask(() -> {
                CommandSource source = CommandSource.fromSender(player, player.getServer());
                ServerCommandBridge.getSuggestions(player.getServer(), source, message.input, message.cursor, message.targetPos)
                        .thenAccept(suggestions -> CommandNetworkHandler.sendSuggestionsResponse(player, message.transactionId, suggestions));
            });
            return null;
        }
    }
}
