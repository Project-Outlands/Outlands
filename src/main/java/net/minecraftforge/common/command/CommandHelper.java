package net.minecraftforge.common.command;

import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Utilities for merging Brigadier command trees across source types (e.g. server synced nodes
 * merged with client-side commands or schema overlays), inspired by NeoForge's {@code CommandHelper}.
 */
public final class CommandHelper
{
    private CommandHelper() {}

    /** Copies only permitted nodes and reconnects redirects to nodes in the copied graph. */
    public static <S> RootCommandNode<S> copyVisibleTree(
            RootCommandNode<S> source,
            Predicate<CommandNode<S>> canUse
    )
    {
        return copyVisibleTree(source, canUse, new IdentityHashMap<>());
    }

    static <S> RootCommandNode<S> copyVisibleTree(
            RootCommandNode<S> source,
            Predicate<CommandNode<S>> canUse,
            Map<CommandNode<S>, CommandNode<S>> originals
    )
    {
        Set<CommandNode<S>> included = Collections.newSetFromMap(new IdentityHashMap<>());
        Queue<CommandNode<S>> queue = new ArrayDeque<>();
        included.add(source);
        queue.add(source);
        while (!queue.isEmpty())
        {
            CommandNode<S> node = queue.remove();
            for (CommandNode<S> child : node.getChildren())
            {
                if (!included.contains(child) && canUse.test(child) && included.add(child)) queue.add(child);
            }
            // A redirect may be the only edge to its target. Keep it separate from the child list.
            CommandNode<S> target = node.getRedirect();
            if (target != null && !included.contains(target) && canUse.test(target))
            {
                included.add(target);
                queue.add(target);
            }
        }

        Map<CommandNode<S>, CommandNode<S>> copies = new IdentityHashMap<>();
        copies.put(source, new RootCommandNode<>());
        Set<CommandNode<S>> active = Collections.newSetFromMap(new IdentityHashMap<>());
        for (CommandNode<S> start : included)
        {
            if (copies.containsKey(start)) continue;
            ArrayDeque<CommandNode<S>> pending = new ArrayDeque<>();
            CommandNode<S> current = start;
            while (current != null && !copies.containsKey(current) && active.add(current))
            {
                pending.push(current);
                CommandNode<S> redirect = current.getRedirect();
                current = redirect != null && included.contains(redirect) ? redirect : null;
            }
            while (!pending.isEmpty())
            {
                CommandNode<S> node = pending.pop();
                CommandNode<S> redirect = copies.get(node.getRedirect());
                // Redirects are immutable. Drop aliases to excluded targets or a redirect cycle.
                if (node instanceof RootCommandNode<?>)
                {
                    copies.put(node, new RootCommandNode<>());
                }
                else if (node.getRedirect() == null || redirect != null)
                {
                    ArgumentBuilder<S, ?> builder = node.createBuilder().requires(ignored -> true);
                    if (redirect != null) builder.forward(redirect, node.getRedirectModifier(), node.isFork());
                    copies.put(node, builder.build());
                }
                active.remove(node);
            }
        }

        for (CommandNode<S> node : included)
        {
            CommandNode<S> parent = copies.get(node);
            if (parent == null) continue;
            originals.put(parent, node);
            for (CommandNode<S> child : node.getChildren())
            {
                CommandNode<S> childCopy = copies.get(child);
                if (childCopy != null) parent.addChild(childCopy);
            }
        }
        return (RootCommandNode<S>) copies.get(source);
    }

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
