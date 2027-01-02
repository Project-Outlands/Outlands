package net.minecraftforge.common.command.network;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.Message;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import java.util.ArrayList;
import java.util.List;

/**
 * S2C packet delivering {@link Suggestions} (including exact {@link StringRange} and optional tooltips)
 * correlated by {@code transactionId}.
 */
public class PacketSuggestionsResponse implements IMessage
{
    private static final int MAX_SUGGESTIONS = 65536;

    private int transactionId;
    private Suggestions suggestions = Suggestions.empty().join();

    public PacketSuggestionsResponse() {}

    public PacketSuggestionsResponse(int transactionId, Suggestions suggestions)
    {
        this.transactionId = transactionId;
        this.suggestions = suggestions != null ? suggestions : Suggestions.empty().join();
    }

    public int getTransactionId()
    {
        return this.transactionId;
    }

    public Suggestions getSuggestions()
    {
        return this.suggestions;
    }

    @Override
    public void fromBytes(ByteBuf buf)
    {
        PacketBuffer pb = new PacketBuffer(buf);
        this.transactionId = pb.readVarInt();
        int start = pb.readVarInt();
        int length = pb.readVarInt();
        if (start < 0 || length < 0 || start > Integer.MAX_VALUE - length)
        {
            throw new IllegalArgumentException("Invalid suggestion range");
        }
        StringRange range = StringRange.between(start, start + length);
        int count = pb.readVarInt();
        if (count < 0 || count > MAX_SUGGESTIONS || count > pb.readableBytes() / 2)
        {
            throw new IllegalArgumentException("Invalid suggestion count: " + count);
        }
        List<Suggestion> list = new ArrayList<>(Math.min(count, 2048));
        for (int i = 0; i < count; i++)
        {
            String text = pb.readString(32767);
            Message tooltip = pb.readBoolean() ? new LiteralMessage(pb.readString(32767)) : null;
            list.add(new Suggestion(range, text, tooltip));
        }
        if (pb.isReadable())
        {
            throw new IllegalArgumentException("Trailing suggestion response bytes");
        }
        this.suggestions = new Suggestions(range, list);
    }

    @Override
    public void toBytes(ByteBuf buf)
    {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeVarInt(this.transactionId);
        StringRange range = this.suggestions.getRange();
        pb.writeVarInt(range.getStart());
        pb.writeVarInt(range.getLength());
        List<Suggestion> list = this.suggestions.getList();
        pb.writeVarInt(list.size());
        for (Suggestion s : list)
        {
            pb.writeString(s.getText());
            Message tooltip = s.getTooltip();
            pb.writeBoolean(tooltip != null);
            if (tooltip != null)
            {
                pb.writeString(tooltip.getString());
            }
        }
    }

    public static final class Handler implements IMessageHandler<PacketSuggestionsResponse, IMessage>
    {
        @Override
        public IMessage onMessage(PacketSuggestionsResponse message, MessageContext ctx)
        {
            CommandNetworkHandler.handleClientSuggestionsResponse(message);
            return null;
        }
    }
}
