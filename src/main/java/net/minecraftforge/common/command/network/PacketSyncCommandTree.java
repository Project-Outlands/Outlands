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
            if (buf.readableBytes() > 8 * 1024 * 1024)
            {
                throw new IllegalArgumentException("Command tree payload exceeds maximum size");
            }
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
        if (buf.readableBytes() < 4)
        {
            throw new IllegalArgumentException("Truncated command tree packet");
        }
        int len = buf.readInt();
        if (len < 0 || len > 8 * 1024 * 1024 || len != buf.readableBytes())
        {
            throw new IllegalArgumentException("Invalid command tree payload length: " + len);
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
        if (this.payload.length == 0 || this.payload.length > 8 * 1024 * 1024)
        {
            throw new IllegalArgumentException("Invalid command tree payload size: " + this.payload.length);
        }
        PacketBuffer buf = new PacketBuffer(Unpooled.wrappedBuffer(this.payload));
        try
        {
            RootCommandNode<ISuggestionProvider> root = CommandTreeCodec.read(buf, Commands.CommandBuildContext.client());
            if (buf.isReadable())
            {
                throw new IllegalArgumentException("Trailing command tree payload bytes");
            }
            return root;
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
