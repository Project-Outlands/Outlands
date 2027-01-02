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
    private static final int MAX_NODES = 65536;
    private static final int MAX_CHILDREN = 65536;
    private static final int MAX_DEPTH = 512;
    private static final int TYPE_MASK = 0x03;
    private static final int TYPE_ROOT = 0;
    private static final int TYPE_LITERAL = 1;
    private static final int TYPE_ARGUMENT = 2;
    private static final int FLAG_EXECUTABLE = 0x04;
    private static final int FLAG_REDIRECT = 0x08;
    private static final int FLAG_SUGGESTIONS = 0x10;
    private static final int FLAG_FORK = 0x20;
    private static final int FLAG_SINGLE_REDIRECT = 0x40;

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

        if (ordered.size() > MAX_NODES)
        {
            throw new IllegalArgumentException("Command tree exceeds maximum node count");
        }

        buf.writeVarInt(ordered.size());
        for (CommandNode<S> node : ordered)
        {
            if (node.getChildren().size() > MAX_CHILDREN)
                throw new IllegalArgumentException("Command node exceeds maximum child count");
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
            if (node.isFork()) flags |= FLAG_FORK;
            else if (node.getRedirectModifier() != null) flags |= FLAG_SINGLE_REDIRECT;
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
        if (count < 1 || count > MAX_NODES)
        {
            throw new IllegalArgumentException("Invalid command node count: " + count);
        }
        List<RawEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++)
        {
            entries.add(readEntry(buf, context));
        }
        int rootIndex = buf.readVarInt();
        if (rootIndex < 0 || rootIndex >= count)
        {
            throw new IllegalArgumentException("Invalid command root index: " + rootIndex);
        }
        int roots = 0;
        for (int i = 0; i < count; i++)
        {
            RawEntry entry = entries.get(i);
            if (entry.builder == null) roots++;
            if (entry.redirect < -1 || entry.redirect >= count)
            {
                throw new IllegalArgumentException("Invalid command redirect index: " + entry.redirect);
            }
            for (int child : entry.children)
            {
                if (child >= count)
                {
                    throw new IllegalArgumentException("Invalid command child index: " + child);
                }
            }
        }
        if (roots != 1)
        {
            throw new IllegalArgumentException("Command tree must contain exactly one root node");
        }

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
                        if (entry.fork)
                        {
                            // Custom execution-only modifiers cannot be serialized. Keep fork parsing on the client
                            // with a safe single-source modifier; the server remains authoritative for execution.
                            entry.builder.fork(built[entry.redirect], ctx -> List.of(ctx.getSource()));
                        }
                        else if (entry.singleRedirect)
                        {
                            entry.builder.redirect(built[entry.redirect], ctx -> ctx.getSource());
                        }
                        else
                        {
                            entry.builder.redirect(built[entry.redirect]);
                        }
                    }
                    built[idx] = entry.builder.build();
                }
                it.remove();
                progress = true;
            }
        }
        if (!remaining.isEmpty())
        {
            throw new IllegalArgumentException("Cyclic command redirects");
        }
        if (rootIndex < 0 || rootIndex >= count || !(built[rootIndex] instanceof RootCommandNode))
        {
            throw new IllegalArgumentException("Invalid command root index: " + rootIndex);
        }

        validateChildren(entries, rootIndex, count);

        // Attach children
        for (int i = 0; i < count; i++)
        {
            CommandNode<ISuggestionProvider> parent = built[i];
            for (int childIdx : entries.get(i).children)
            {
                if (!(built[childIdx] instanceof RootCommandNode))
                {
                    parent.addChild(built[childIdx]);
                }
            }
        }

        return (RootCommandNode<ISuggestionProvider>) built[rootIndex];
    }

    private static void validateChildren(List<RawEntry> entries, int rootIndex, int count)
    {
        byte[] state = new byte[count];
        int[] nodes = new int[MAX_DEPTH + 1];
        int[] nextChild = new int[MAX_DEPTH + 1];
        int depth = 0;
        nodes[0] = rootIndex;
        state[rootIndex] = 1;
        while (depth >= 0)
        {
            int node = nodes[depth];
            int[] children = entries.get(node).children;
            if (nextChild[depth] >= children.length)
            {
                state[node] = 2;
                depth--;
                continue;
            }
            int child = children[nextChild[depth]++];
            if (state[child] == 1)
            {
                throw new IllegalArgumentException("Cyclic command child graph");
            }
            if (state[child] == 0)
            {
                if (depth >= MAX_DEPTH)
                {
                    throw new IllegalArgumentException("Command tree exceeds maximum depth");
                }
                state[child] = 1;
                nodes[++depth] = child;
                nextChild[depth] = 0;
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static RawEntry readEntry(PacketBuffer buf, Commands.CommandBuildContext context)
    {
        byte flags = buf.readByte();
        int childCount = buf.readVarInt();
        if (childCount < 0 || childCount > MAX_CHILDREN || childCount > buf.readableBytes())
        {
            throw new IllegalArgumentException("Invalid command child count: " + childCount);
        }
        int[] children = new int[childCount];
        for (int i = 0; i < childCount; i++)
        {
            children[i] = buf.readVarInt();
            if (children[i] < 0)
            {
                throw new IllegalArgumentException("Invalid command child index: " + children[i]);
            }
        }
        int redirect = (flags & FLAG_REDIRECT) != 0 ? buf.readVarInt() : -1;
        if ((flags & (FLAG_FORK | FLAG_SINGLE_REDIRECT)) != 0 && (flags & FLAG_REDIRECT) == 0)
        {
            throw new IllegalArgumentException("Redirect flags without a redirect target");
        }

        int type = flags & TYPE_MASK;
        if (type == TYPE_ROOT && (flags & (FLAG_REDIRECT | FLAG_SUGGESTIONS | FLAG_EXECUTABLE | FLAG_FORK | FLAG_SINGLE_REDIRECT)) != 0)
        {
            throw new IllegalArgumentException("Invalid root command flags");
        }
        if (type == 3)
        {
            throw new IllegalArgumentException("Invalid command node type");
        }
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
        return new RawEntry(builder, children, redirect, (flags & FLAG_FORK) != 0,
                (flags & FLAG_SINGLE_REDIRECT) != 0);
    }

    private record RawEntry(@Nullable ArgumentBuilder<ISuggestionProvider, ?> builder, int[] children, int redirect,
                            boolean fork, boolean singleRedirect) {}
}
