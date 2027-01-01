package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.ISuggestionProvider;

import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * Parses a Minecraft {@link TextFormatting} color name.
 */
public class ColorArgument implements ArgumentType<TextFormatting>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("red", "green", "gold");
    private static final DynamicCommandExceptionType ERROR_INVALID_VALUE =
            new DynamicCommandExceptionType(v -> new LiteralMessage("Unknown color: " + v));

    public static ColorArgument color()
    {
        return new ColorArgument();
    }

    public static TextFormatting getColor(CommandContext<CommandSource> context, String name)
    {
        return context.getArgument(name, TextFormatting.class);
    }

    @Override
    public TextFormatting parse(StringReader reader) throws CommandSyntaxException
    {
        String name = reader.readUnquotedString();
        TextFormatting formatting = TextFormatting.getValueByName(name);
        if (formatting == null || formatting.isFancyStyling())
        {
            throw ERROR_INVALID_VALUE.createWithContext(reader, name);
        }
        return formatting;
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        return ISuggestionProvider.suggest(TextFormatting.getValidValues(true, false), builder);
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }
}
