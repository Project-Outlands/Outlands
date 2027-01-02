package net.minecraftforge.common.command;

import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;

import java.util.HashMap;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Utilities for merging Brigadier command trees across source types (e.g. server synced nodes
 * merged with client-side commands or schema overlays), inspired by NeoForge's {@code CommandHelper}.
 */
public final class CommandHelper
{
    private CommandHelper() {}

    /**
     * Recursively copies all children from {@code sourceNode} into {@code resultNode},
     * transforming each node via {@code nodeBuilder} and preserving {@code redirect} targets.
     */
    public static <S, T> void mergeCommandNode(
            CommandNode<S> sourceNode,
            CommandNode<T> resultNode,
            Map<CommandNode<S>, CommandNode<T>> sourceToResult,
            Function<CommandNode<S>, Boolean> canUse,
            Function<CommandNode<S>, ArgumentBuilder<T, ?>> nodeBuilder
    )
    {
        Set<CommandNode<S>> activePath = Collections.newSetFromMap(new IdentityHashMap<>());
        activePath.add(sourceNode);
        mergeCommandNode(sourceNode, resultNode, sourceToResult, canUse, nodeBuilder, activePath);
    }

    private static <S, T> void mergeCommandNode(
            CommandNode<S> sourceNode,
            CommandNode<T> resultNode,
            Map<CommandNode<S>, CommandNode<T>> sourceToResult,
            Function<CommandNode<S>, Boolean> canUse,
            Function<CommandNode<S>, ArgumentBuilder<T, ?>> nodeBuilder,
            Set<CommandNode<S>> activePath
    )
    {
        for (CommandNode<S> sourceChild : sourceNode.getChildren())
        {
            if (!canUse.apply(sourceChild) || !activePath.add(sourceChild)) continue;
            try
            {
                ArgumentBuilder<T, ?> builder = nodeBuilder.apply(sourceChild);
                if (builder == null) continue;
                if (sourceChild.getRedirect() != null)
                {
                    CommandNode<T> redirect = sourceToResult.get(sourceChild.getRedirect());
                    if (redirect != null) builder.redirect(redirect);
                }
                CommandNode<T> existing = resultNode.getChild(sourceChild.getName());
                CommandNode<T> targetChild = existing != null ? existing : builder.build();
                if (existing == null) resultNode.addChild(targetChild);
                sourceToResult.put(sourceChild, targetChild);
                if (!sourceChild.getChildren().isEmpty())
                    mergeCommandNode(sourceChild, targetChild, sourceToResult, canUse, nodeBuilder, activePath);
            }
            finally
            {
                activePath.remove(sourceChild);
            }
        }
    }

    /**
     * Merges a same-typed command tree {@code overlay} into {@code target}, preserving existing nodes
     * and recursively attaching missing children.
     */
    public static <S> void mergeTrees(RootCommandNode<S> target, RootCommandNode<S> overlay)
    {
        Map<CommandNode<S>, CommandNode<S>> mapping = new HashMap<>();
        mapping.put(overlay, target);
        mergeCommandNode(overlay, target, mapping, node -> true, CommandNode::createBuilder);
    }
}
