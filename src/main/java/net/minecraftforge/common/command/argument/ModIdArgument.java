package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraftforge.common.command.ISuggestionProvider;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;

import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * Parses a loaded mod ID with automatic tab completion. Mirrors NeoForge's {@code ModIdArgument}.
 */
public class ModIdArgument implements ArgumentType<String>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("minecraft", "forge");

    public static ModIdArgument modIdArgument()
    {
        return new ModIdArgument();
    }

    @Override
    public String parse(StringReader reader) throws CommandSyntaxException
    {
        return reader.readUnquotedString();
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        return ISuggestionProvider.suggest(
                Loader.instance().getActiveModList().stream().map(ModContainer::getModId),
                builder
        );
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }
}
