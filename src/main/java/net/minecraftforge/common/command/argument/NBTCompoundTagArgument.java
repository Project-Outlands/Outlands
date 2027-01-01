package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTException;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.ISuggestionProvider;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Parses a Minecraft SNBT {@link NBTTagCompound} using 1.12.2's {@link JsonToNBT}.
 */
public class NBTCompoundTagArgument implements ArgumentType<NBTTagCompound>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("{}", "{foo:bar}", "{display:{Name:\"Sword\"}}");
    private static final DynamicCommandExceptionType ERROR_INVALID_NBT =
            new DynamicCommandExceptionType(msg -> new LiteralMessage("Invalid NBT: " + msg));

    public static NBTCompoundTagArgument compoundTag()
    {
        return new NBTCompoundTagArgument();
    }

    public static NBTTagCompound getCompoundTag(CommandContext<CommandSource> context, String name)
    {
        return context.getArgument(name, NBTTagCompound.class);
    }

    @Override
    public NBTTagCompound parse(StringReader reader) throws CommandSyntaxException
    {
        int start = reader.getCursor();
        if (!reader.canRead() || reader.peek() != '{')
        {
            throw ERROR_INVALID_NBT.createWithContext(reader, "Expected '{'");
        }
        int depth = 0;
        boolean inQuotes = false;
        char quoteChar = 0;
        while (reader.canRead())
        {
            char c = reader.read();
            if (inQuotes)
            {
                if (c == '\\' && reader.canRead())
                {
                    reader.skip();
                }
                else if (c == quoteChar)
                {
                    inQuotes = false;
                }
            }
            else
            {
                if (c == '"' || c == '\'')
                {
                    inQuotes = true;
                    quoteChar = c;
                }
                else if (c == '{')
                {
                    depth++;
                }
                else if (c == '}')
                {
                    depth--;
                    if (depth == 0)
                    {
                        break;
                    }
                }
            }
        }
        if (depth != 0)
        {
            throw ERROR_INVALID_NBT.createWithContext(reader, "Unclosed '{'");
        }
        String raw = reader.getString().substring(start, reader.getCursor());
        try
        {
            return JsonToNBT.getTagFromJson(raw);
        }
        catch (NBTException e)
        {
            reader.setCursor(start);
            throw ERROR_INVALID_NBT.createWithContext(reader, e.getMessage());
        }
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        String remaining = builder.getRemaining();
        if (remaining.isEmpty())
        {
            builder.suggest("{}", new LiteralMessage("Empty NBT compound"));
            return builder.buildFuture();
        }
        if (!remaining.startsWith("{"))
        {
            return Suggestions.empty();
        }

        // Try to resolve an optional item/block/entity scope from earlier parsed arguments
        ResourceLocation scope = resolveScopeFromContext(context);

        // Scan SNBT tokens to track nested compound path, used keys at current depth, and cursor position
        Deque<CompoundFrame> stack = new ArrayDeque<>();
        boolean inQuotes = false;
        char quoteChar = 0;
        int tokenStart = 0;
        String currentKey = null;
        boolean expectingValue = false;

        for (int i = 0; i < remaining.length(); i++)
        {
            char c = remaining.charAt(i);
            if (inQuotes)
            {
                if (c == '\\' && i + 1 < remaining.length())
                {
                    i++;
                }
                else if (c == quoteChar)
                {
                    inQuotes = false;
                }
                continue;
            }
            if (c == '"' || c == '\'')
            {
                inQuotes = true;
                quoteChar = c;
                continue;
            }
            if (c == '{')
            {
                stack.push(new CompoundFrame(currentKey));
                currentKey = null;
                expectingValue = false;
                tokenStart = i + 1;
            }
            else if (c == '}')
            {
                if (!stack.isEmpty())
                {
                    stack.pop();
                }
                currentKey = null;
                expectingValue = false;
                tokenStart = i + 1;
            }
            else if (c == ':' && !expectingValue && !stack.isEmpty())
            {
                String parsedKey = remaining.substring(tokenStart, i).trim();
                if (!parsedKey.isEmpty())
                {
                    currentKey = parsedKey;
                    stack.peek().usedKeys.add(parsedKey);
                    expectingValue = true;
                    tokenStart = i + 1;
                }
            }
            else if (c == ',' && !stack.isEmpty())
            {
                currentKey = null;
                expectingValue = false;
                tokenStart = i + 1;
            }
        }

        if (stack.isEmpty() || inQuotes)
        {
            return Suggestions.empty();
        }

        // Build parent path from bottom of stack to top
        List<String> path = new ArrayList<>();
        CompoundFrame[] frames = stack.toArray(new CompoundFrame[0]);
        for (int i = frames.length - 1; i >= 0; i--)
        {
            if (frames[i].parentKey != null)
            {
                path.add(frames[i].parentKey);
            }
        }
        CompoundFrame activeFrame = stack.peek();

        // Advance tokenStart past leading whitespace
        while (tokenStart < remaining.length() && Character.isWhitespace(remaining.charAt(tokenStart)))
        {
            tokenStart++;
        }
        String typed = remaining.substring(tokenStart);
        SuggestionsBuilder sub = builder.createOffset(builder.getStart() + tokenStart);

        if (!expectingValue)
        {
            Map<String, StructuredNbtSchemaRegistry.NbtFieldSpec> fields =
                    StructuredNbtSchemaRegistry.getFieldsAtPath(scope, path);
            for (StructuredNbtSchemaRegistry.NbtFieldSpec spec : fields.values())
            {
                if (activeFrame.usedKeys.contains(spec.key()))
                {
                    continue;
                }
                if (ISuggestionProvider.matchesSmart(typed, spec.key()))
                {
                    String insertion = switch (spec.type())
                    {
                        case COMPOUND -> spec.key() + ":{}";
                        case LIST -> spec.key() + ":[]";
                        default -> spec.key() + ":";
                    };
                    if (spec.description() != null)
                    {
                        sub.suggest(insertion, new LiteralMessage(spec.description()));
                    }
                    else
                    {
                        sub.suggest(insertion);
                    }
                }
            }
            return sub.buildFuture();
        }

        // Expecting value for currentKey
        StructuredNbtSchemaRegistry.NbtFieldSpec spec =
                StructuredNbtSchemaRegistry.getField(scope, path, currentKey);
        if (spec != null)
        {
            for (String example : spec.valueExamples())
            {
                if (ISuggestionProvider.matchesSmart(typed, example))
                {
                    sub.suggest(example, spec.description() != null ? new LiteralMessage(spec.description()) : null);
                }
            }
            if (spec.valueExamples().isEmpty())
            {
                switch (spec.type())
                {
                    case BOOLEAN -> {
                        sub.suggest("1b");
                        sub.suggest("0b");
                    }
                    case COMPOUND -> sub.suggest("{}");
                    case LIST -> sub.suggest("[]");
                    case STRING -> sub.suggest("\"\"");
                    default -> {}
                }
            }
        }
        return sub.buildFuture();
    }

    private static <S> ResourceLocation resolveScopeFromContext(CommandContext<S> context)
    {
        for (String argName : new String[] {"item", "block", "entity"})
        {
            try
            {
                Object val = context.getArgument(argName, Object.class);
                if (val instanceof ResourceLocation rl)
                {
                    return rl;
                }
            }
            catch (IllegalArgumentException ignored)
            {
            }
        }
        return null;
    }

    private static final class CompoundFrame
    {
        final String parentKey;
        final Set<String> usedKeys = new HashSet<>();

        CompoundFrame(String parentKey)
        {
            this.parentKey = parentKey;
        }
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }
}
