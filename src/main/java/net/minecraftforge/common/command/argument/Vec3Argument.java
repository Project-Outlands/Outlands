package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.common.command.CommandSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * Parses a 3D floating-point vector supporting relative {@code ~} notation.
 */
public class Vec3Argument implements ArgumentType<BlockPosArgument.Coordinates>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("0 0 0", "~ ~ ~", "0.5 64.0 -12.5");
    private static final SimpleCommandExceptionType ERROR_INCOMPLETE =
            new SimpleCommandExceptionType(new LiteralMessage("Incomplete 3D coordinates (expected x y z)"));

    public static Vec3Argument vec3()
    {
        return new Vec3Argument();
    }

    public static Vec3d getVec3(CommandContext<CommandSource> context, String name)
    {
        return context.getArgument(name, BlockPosArgument.Coordinates.class).getPosition(context.getSource());
    }

    @Override
    public BlockPosArgument.Coordinates parse(StringReader reader) throws CommandSyntaxException
    {
        int start = reader.getCursor();
        BlockPosArgument.CoordPart x = BlockPosArgument.parsePart(reader);
        if (!reader.canRead() || reader.peek() != ' ')
        {
            reader.setCursor(start);
            throw ERROR_INCOMPLETE.createWithContext(reader);
        }
        reader.skip();
        BlockPosArgument.CoordPart y = BlockPosArgument.parsePart(reader);
        if (!reader.canRead() || reader.peek() != ' ')
        {
            reader.setCursor(start);
            throw ERROR_INCOMPLETE.createWithContext(reader);
        }
        reader.skip();
        BlockPosArgument.CoordPart z = BlockPosArgument.parsePart(reader);
        return new BlockPosArgument.Coordinates(x, y, z);
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        return BlockPosArgument.blockPos().listSuggestions(context, builder);
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }
}
