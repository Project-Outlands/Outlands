package net.minecraftforge.common.command.network;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.common.command.ISuggestionProvider;
import net.minecraftforge.common.command.SuggestionProviders;
import net.minecraftforge.common.command.argument.ArgumentTypeInfos;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

/**
 * Flat DAG binary codec for Brigadier {@link RootCommandNode}s, modeled after
 * modern Minecraft's {@code ClientboundCommandsPacket}.
 */
public final class CommandTreeCodec
{
    private static final int TYPE_MASK = 0x03;
    private static final int TYPE_ROOT = 0;
    private static final int TYPE_LITERAL = 1;
    private static final int TYPE_ARGUMENT = 2;
    private static final int FLAG_EXECUTABLE = 0x04;
    private static final int FLAG_REDIRECT = 0x08;
    private static final int FLAG_SUGGESTIONS = 0x10;

    private CommandTreeCodec() {}

    public static <S> void write(PacketBuffer buf, RootCommandNode<S> root)
    {
        Map<CommandNode<S>, Integer> indices = new IdentityHashMap<>();
        List<CommandNode<S>> ordered = new ArrayList<>();
        Queue<CommandNode<S>> queue = new ArrayDeque<>();

        indices.put(root, 0);
        ordered.add(root);
        queue.add(root);

        while (!queue.isEmpty())
        {
            CommandNode<S> node = queue.poll();
            for (CommandNode<S> child : node.getChildren())
            {
                if (!indices.containsKey(child))
                {
                    indices.put(child, ordered.size());
                    ordered.add(child);
                    queue.add(child);
                }
            }
            CommandNode<S> redirect = node.getRedirect();
            if (redirect != null && !indices.containsKey(redirect))
            {
                indices.put(redirect, ordered.size());
                ordered.add(redirect);
                queue.add(redirect);
            }
        }

        buf.writeVarInt(ordered.size());
        for (CommandNode<S> node : ordered)
        {
            writeNode(buf, node, indices);
        }
        buf.writeVarInt(indices.get(root));
    }

    private static <S> void writeNode(PacketBuffer buf, CommandNode<S> node, Map<CommandNode<S>, Integer> indices)
    {
        byte flags = 0;
        if (node.getRedirect() != null)
        {
            flags |= FLAG_REDIRECT;
        }
        if (node.getCommand() != null)
        {
            flags |= FLAG_EXECUTABLE;
        }
        if (node instanceof RootCommandNode)
        {
            flags |= TYPE_ROOT;
        }
        else if (node instanceof ArgumentCommandNode<?, ?> argNode)
        {
            flags |= TYPE_ARGUMENT;
            if (argNode.getCustomSuggestions() != null)
            {
                flags |= FLAG_SUGGESTIONS;
            }
        }
        else if (node instanceof LiteralCommandNode)
        {
            flags |= TYPE_LITERAL;
        }
        else
        {
            throw new IllegalArgumentException("Unknown Brigadier node type: " + node.getClass().getName());
        }

        buf.writeByte(flags);
        buf.writeVarInt(node.getChildren().size());
        for (CommandNode<S> child : node.getChildren())
        {
            buf.writeVarInt(indices.get(child));
        }
        if (node.getRedirect() != null)
        {
            buf.writeVarInt(indices.get(node.getRedirect()));
        }

        if (node instanceof ArgumentCommandNode<?, ?> argNode)
        {
            buf.writeString(argNode.getName());
            ArgumentTypeInfos.serializeArgument(buf, argNode.getType());
            if (argNode.getCustomSuggestions() != null)
            {
                buf.writeResourceLocation(SuggestionProviders.getName(argNode.getCustomSuggestions()));
            }
        }
        else if (node instanceof LiteralCommandNode<?> litNode)
        {
            buf.writeString(litNode.getLiteral());
        }
    }

    public static RootCommandNode<ISuggestionProvider> read(PacketBuffer buf, Commands.CommandBuildContext context)
    {
        int count = buf.readVarInt();
        List<RawEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++)
        {
            entries.add(readEntry(buf, context));
        }
        int rootIndex = buf.readVarInt();

        // Iteratively resolve nodes whose redirect targets are ready
        @SuppressWarnings("unchecked")
        CommandNode<ISuggestionProvider>[] built = new CommandNode[count];
        List<Integer> remaining = new ArrayList<>(count);
        for (int i = 0; i < count; i++)
        {
            remaining.add(i);
        }

        boolean progress = true;
        while (!remaining.isEmpty() && progress)
        {
            progress = false;
            var it = remaining.iterator();
            while (it.hasNext())
            {
                int idx = it.next();
                RawEntry entry = entries.get(idx);
                if (entry.redirect >= 0 && built[entry.redirect] == null)
                {
                    continue;
                }
                if (entry.builder == null)
                {
                    built[idx] = new RootCommandNode<>();
                }
                else
                {
                    if (entry.redirect >= 0)
                    {
                        entry.builder.redirect(built[entry.redirect]);
                    }
                    built[idx] = entry.builder.build();
                }
                it.remove();
                progress = true;
            }
        }
        // Fallback for any cyclic redirect: build without redirect
        for (int idx : remaining)
        {
            RawEntry entry = entries.get(idx);
            built[idx] = entry.builder == null ? new RootCommandNode<>() : entry.builder.build();
        }

        // Attach children
        for (int i = 0; i < count; i++)
        {
            CommandNode<ISuggestionProvider> parent = built[i];
            for (int childIdx : entries.get(i).children)
            {
                if (childIdx >= 0 && childIdx < count && built[childIdx] != null && !(built[childIdx] instanceof RootCommandNode))
                {
                    parent.addChild(built[childIdx]);
                }
            }
        }

        if (rootIndex >= 0 && rootIndex < count && built[rootIndex] instanceof RootCommandNode<ISuggestionProvider> root)
        {
            return root;
        }
        return new RootCommandNode<>();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static RawEntry readEntry(PacketBuffer buf, Commands.CommandBuildContext context)
    {
        byte flags = buf.readByte();
        int childCount = buf.readVarInt();
        int[] children = new int[childCount];
        for (int i = 0; i < childCount; i++)
        {
            children[i] = buf.readVarInt();
        }
        int redirect = (flags & FLAG_REDIRECT) != 0 ? buf.readVarInt() : -1;

        int type = flags & TYPE_MASK;
        ArgumentBuilder<ISuggestionProvider, ?> builder = null;
        if (type == TYPE_LITERAL)
        {
            String literal = buf.readString(32767);
            builder = LiteralArgumentBuilder.literal(literal);
        }
        else if (type == TYPE_ARGUMENT)
        {
            String name = buf.readString(32767);
            ArgumentType<?> argType = ArgumentTypeInfos.deserializeArgument(buf, context);
            RequiredArgumentBuilder<ISuggestionProvider, ?> argBuilder = RequiredArgumentBuilder.argument(name, (ArgumentType) argType);
            if ((flags & FLAG_SUGGESTIONS) != 0)
            {
                ResourceLocation suggestionId = buf.readResourceLocation();
                SuggestionProvider<ISuggestionProvider> provider = SuggestionProviders.getProvider(suggestionId);
                argBuilder.suggests(provider);
            }
            builder = argBuilder;
        }

        if (builder != null && (flags & FLAG_EXECUTABLE) != 0)
        {
            builder.executes(ctx -> 0);
        }
        return new RawEntry(builder, children, redirect);
    }

    private record RawEntry(@Nullable ArgumentBuilder<ISuggestionProvider, ?> builder, int[] children, int redirect) {}
}
