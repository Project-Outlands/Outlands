package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.ISuggestionProvider;

import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * Parses a 3D integer block coordinate supporting relative {@code ~} notation (e.g. {@code ~ ~1 ~-2}).
 */
public class BlockPosArgument implements ArgumentType<BlockPosArgument.Coordinates>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("0 64 0", "~ ~ ~", "~1 ~-1 ~");
    private static final SimpleCommandExceptionType ERROR_INCOMPLETE =
            new SimpleCommandExceptionType(new LiteralMessage("Incomplete block position (expected x y z)"));

    public static BlockPosArgument blockPos()
    {
        return new BlockPosArgument();
    }

    public static BlockPos getBlockPos(CommandContext<CommandSource> context, String name)
    {
        return context.getArgument(name, Coordinates.class).getBlockPos(context.getSource());
    }

    @Override
    public Coordinates parse(StringReader reader) throws CommandSyntaxException
    {
        int start = reader.getCursor();
        CoordPart x = parsePart(reader);
        if (!reader.canRead() || reader.peek() != ' ')
        {
            reader.setCursor(start);
            throw ERROR_INCOMPLETE.createWithContext(reader);
        }
        reader.skip();
        CoordPart y = parsePart(reader);
        if (!reader.canRead() || reader.peek() != ' ')
        {
            reader.setCursor(start);
            throw ERROR_INCOMPLETE.createWithContext(reader);
        }
        reader.skip();
        CoordPart z = parsePart(reader);
        return new Coordinates(x, y, z);
    }

    static CoordPart parsePart(StringReader reader) throws CommandSyntaxException
    {
        boolean relative = false;
        if (reader.canRead() && reader.peek() == '~')
        {
            relative = true;
            reader.skip();
        }
        double value = 0.0;
        if (reader.canRead() && reader.peek() != ' ')
        {
            value = reader.readDouble();
        }
        else if (!relative)
        {
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.readerExpectedDouble().createWithContext(reader);
        }
        return new CoordPart(relative, value);
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        BlockPos targeted = context.getSource() instanceof ISuggestionProvider provider
                ? provider.getTargetedBlockPos()
                : null;
        String remaining = builder.getRemaining();
        if (remaining.isEmpty())
        {
            if (targeted != null)
            {
                String coords = targeted.getX() + " " + targeted.getY() + " " + targeted.getZ();
                builder.suggest(coords, new LiteralMessage("Targeted block"));
                builder.suggest(String.valueOf(targeted.getX()), new LiteralMessage("Targeted X"));
            }
            builder.suggest("~ ~ ~", new LiteralMessage("Current position"));
            builder.suggest("~");
            return builder.buildFuture();
        }
        String[] parts = remaining.split(" ", -1);
        if (parts.length == 1)
        {
            if (targeted != null)
            {
                String tx = String.valueOf(targeted.getX());
                String full = tx + " " + targeted.getY() + " " + targeted.getZ();
                if (tx.startsWith(parts[0]))
                {
                    builder.suggest(full, new LiteralMessage("Targeted block"));
                    builder.suggest(tx, new LiteralMessage("Targeted X"));
                }
            }
            if ("~".startsWith(parts[0]))
            {
                builder.suggest("~ ~ ~", new LiteralMessage("Current position"));
                builder.suggest("~");
            }
        }
        else if (parts.length == 2)
        {
            if (targeted != null)
            {
                String ty = String.valueOf(targeted.getY());
                if (parts[1].isEmpty() || ty.startsWith(parts[1]))
                {
                    builder.suggest(parts[0] + " " + ty + " " + targeted.getZ(), new LiteralMessage("Targeted Y Z"));
                    builder.suggest(parts[0] + " " + ty, new LiteralMessage("Targeted Y"));
                }
            }
            if (parts[1].isEmpty() || "~".startsWith(parts[1]))
            {
                builder.suggest(parts[0] + " ~ ~");
                builder.suggest(parts[0] + " ~");
            }
        }
        else if (parts.length == 3)
        {
            if (targeted != null)
            {
                String tz = String.valueOf(targeted.getZ());
                if (parts[2].isEmpty() || tz.startsWith(parts[2]))
                {
                    builder.suggest(parts[0] + " " + parts[1] + " " + tz, new LiteralMessage("Targeted Z"));
                }
            }
            if (parts[2].isEmpty() || "~".startsWith(parts[2]))
            {
                builder.suggest(parts[0] + " " + parts[1] + " ~");
            }
        }
        return builder.buildFuture();
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }

    public record CoordPart(boolean relative, double value)
    {
        public double resolve(double base)
        {
            return this.relative ? base + this.value : this.value;
        }
    }

    public record Coordinates(CoordPart x, CoordPart y, CoordPart z)
    {
        public Vec3d getPosition(CommandSource source)
        {
            Vec3d base = source.getPosition();
            return new Vec3d(x.resolve(base.x), y.resolve(base.y), z.resolve(base.z));
        }

        public BlockPos getBlockPos(CommandSource source)
        {
            Vec3d pos = getPosition(source);
            return new BlockPos(pos.x, pos.y, pos.z);
        }
    }
}
