package net.minecraftforge.common.command;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.command.ICommand;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Lightweight, non-intrusive completion contributor for third-party compatibility mods/patches.
 * Allows adding, replacing, or decorating (e.g., attaching tooltips to) suggestions for any
 * existing command without modifying the target mod or replacing its execution logic.
 */
public interface ICommandCompletionProvider
{
    /**
     * Command names (without leading '/') this provider targets.
     * Return an empty set to act as a global contributor for all commands.
     */
    default Set<String> targetCommands()
    {
        return Collections.emptySet();
    }

    /**
     * Higher priority runs earlier.
     */
    default int priority()
    {
        return 0;
    }

    /**
     * How this provider combines its suggestions with existing ones.
     */
    default Mode mode()
    {
        return Mode.APPEND;
    }

    /**
     * Produces or decorates completion suggestions.
     */
    CompletableFuture<Suggestions> suggest(CompletionContext context);

    enum Mode
    {
        /** Merge with existing suggestions (deduplicated). */
        APPEND,
        /** Replace suggestions produced by lower-priority sources / legacy ICommand. */
        REPLACE,
        /** Inspect and decorate existing suggestions (e.g., attach tooltips or filter). */
        DECORATE
    }

    record CompletionContext(
            String commandName,
            String rawInput,
            int cursor,
            List<String> args,
            @Nullable ICommand legacyCommand,
            ISuggestionProvider source,
            SuggestionsBuilder builder,
            Suggestions existingSuggestions,
            @Nullable net.minecraft.util.math.BlockPos targetPos
    )
    {
        public CompletionContext(String commandName, String rawInput, int cursor, List<String> args,
                                 @Nullable ICommand legacyCommand, ISuggestionProvider source,
                                 SuggestionsBuilder builder, Suggestions existingSuggestions) {
            this(commandName, rawInput, cursor, args, legacyCommand, source, builder, existingSuggestions,
                    source.getTargetedBlockPos());
        }

        public int argIndex()
        {
            return Math.max(0, this.args.size() - 1);
        }

        public String currentArg()
        {
            return this.args.isEmpty() ? "" : this.args.get(this.args.size() - 1);
        }
    }
}
