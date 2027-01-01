package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.ISuggestionProvider;

import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * Parses a 1.12.2 integer dimension ID with tab completion from loaded/registered dimensions.
 */
public class DimensionArgument implements ArgumentType<Integer>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("0", "-1", "1");

    public static DimensionArgument dimension()
    {
        return new DimensionArgument();
    }

    public static int getDimension(CommandContext<CommandSource> context, String name)
    {
        return context.getArgument(name, Integer.class);
    }

    @Override
    public Integer parse(StringReader reader) throws CommandSyntaxException
    {
        return reader.readInt();
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        if (context.getSource() instanceof ISuggestionProvider provider)
        {
            return ISuggestionProvider.suggest(
                    provider.getDimensionIds().stream().map(String::valueOf),
                    builder
            );
        }
        return Suggestions.empty();
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }
}
