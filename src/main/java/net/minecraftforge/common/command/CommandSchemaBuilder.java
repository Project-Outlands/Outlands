package net.minecraftforge.common.command;

import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;

/**
 * Fluent builder for attaching a Brigadier parsing/completion schema to an existing 1.12.2
 * {@link net.minecraft.command.ICommand} without taking over its execution.
 */
public final class CommandSchemaBuilder
{
    private final LiteralArgumentBuilder<CommandSource> root;
    private boolean fallbackToLegacy = false;

    public CommandSchemaBuilder(String commandName)
    {
        this.root = Commands.literal(commandName);
    }

    public CommandSchemaBuilder then(ArgumentBuilder<CommandSource, ?> argument)
    {
        this.root.then(argument);
        return this;
    }

    /**
     * Marks this schema so that any unmatched/unmodeled argument branches fall back
     * to the legacy {@link net.minecraft.command.ICommand#getTabCompletions}.
     */
    public CommandSchemaBuilder fallbackToLegacy()
    {
        this.fallbackToLegacy = true;
        return this;
    }

    public boolean hasLegacyFallback()
    {
        return this.fallbackToLegacy;
    }

    public LiteralCommandNode<CommandSource> build()
    {
        return this.root.build();
    }
}
