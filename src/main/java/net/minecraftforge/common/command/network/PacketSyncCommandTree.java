package net.minecraftforge.common.command.network;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.common.command.ISuggestionProvider;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import com.mojang.brigadier.tree.RootCommandNode;

/**
 * S2C packet carrying the permission-filtered Brigadier command tree snapshot.
 */
public class PacketSyncCommandTree implements IMessage
{
    private byte[] payload = new byte[0];

    public PacketSyncCommandTree() {}

    public PacketSyncCommandTree(RootCommandNode<CommandSource> filteredRoot)
    {
        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        try
        {
            CommandTreeCodec.write(buf, filteredRoot);
            this.payload = new byte[buf.readableBytes()];
            buf.readBytes(this.payload);
        }
        finally
        {
            buf.release();
        }
    }

    @Override
    public void fromBytes(ByteBuf buf)
    {
        int len = buf.readInt();
        if (len < 0 || len > 8 * 1024 * 1024)
        {
            this.payload = new byte[0];
            return;
        }
        this.payload = new byte[len];
        buf.readBytes(this.payload);
    }

    @Override
    public void toBytes(ByteBuf buf)
    {
        buf.writeInt(this.payload.length);
        buf.writeBytes(this.payload);
    }

    public RootCommandNode<ISuggestionProvider> decodeRoot()
    {
        PacketBuffer buf = new PacketBuffer(Unpooled.wrappedBuffer(this.payload));
        try
        {
            return CommandTreeCodec.read(buf, Commands.CommandBuildContext.client());
        }
        finally
        {
            buf.release();
        }
    }

    public static final class Handler implements IMessageHandler<PacketSyncCommandTree, IMessage>
    {
        @Override
        public IMessage onMessage(PacketSyncCommandTree message, MessageContext ctx)
        {
            CommandNetworkHandler.handleClientTreeSync(message);
            return null;
        }
    }
}
