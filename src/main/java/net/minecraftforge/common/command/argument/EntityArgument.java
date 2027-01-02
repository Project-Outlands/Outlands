package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.command.CommandException;
import net.minecraft.command.EntitySelector;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.common.command.ISuggestionProvider;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Parses a player name or 1.12.2 entity selector ({@code @p}, {@code @a}, {@code @e}, {@code @r}, {@code @s},
 * optionally followed by {@code [key=value,...]}). Provides local completion for selectors and online players.
 */
public class EntityArgument implements ArgumentType<EntityArgument.SelectorInput>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("Player", "@p", "@a", "@e[type=zombie]", "@s");
    private static final SimpleCommandExceptionType ERROR_EMPTY =
            new SimpleCommandExceptionType(new LiteralMessage("Expected player name or entity selector"));
    private static final SimpleCommandExceptionType ERROR_UNCLOSED_SELECTOR =
            new SimpleCommandExceptionType(new LiteralMessage("Unclosed selector arguments ']'"));
    private static final SimpleCommandExceptionType ERROR_NO_ENTITY_FOUND =
            new SimpleCommandExceptionType(new LiteralMessage("No matching entity was found"));
    private static final SimpleCommandExceptionType ERROR_NOT_SINGLE_ENTITY =
            new SimpleCommandExceptionType(new LiteralMessage("Only one entity is allowed, but selector matched multiple"));

    private static final String[][] SELECTOR_TIPS = {
            {"@p", "Nearest player"},
            {"@r", "Random player"},
            {"@a", "All players"},
            {"@e", "All entities"},
            {"@s", "Command executor"}
    };

    private static final String[][] SELECTOR_ARGS = {
            {"type", "Entity type"},
            {"r", "Max radius"},
            {"rm", "Min radius"},
            {"c", "Max count"},
            {"m", "Game mode"},
            {"name", "Entity name"},
            {"team", "Scoreboard team"},
            {"tag", "Scoreboard tag"},
            {"l", "Max XP level"},
            {"lm", "Min XP level"},
            {"x", "Origin X"},
            {"y", "Origin Y"},
            {"z", "Origin Z"},
            {"dx", "Box delta X"},
            {"dy", "Box delta Y"},
            {"dz", "Box delta Z"},
            {"rx", "Max vertical rot"},
            {"rxm", "Min vertical rot"},
            {"ry", "Max horizontal rot"},
            {"rym", "Min horizontal rot"}
    };

    private static final String[] GAMEMODE_VALUES = {
            "survival", "creative", "adventure", "spectator", "0", "1", "2", "3"
    };

    private final boolean single;
    private final boolean playersOnly;

    private EntityArgument(boolean single, boolean playersOnly)
    {
        this.single = single;
        this.playersOnly = playersOnly;
    }

    public static EntityArgument entity()
    {
        return new EntityArgument(true, false);
    }

    public static EntityArgument entities()
    {
        return new EntityArgument(false, false);
    }

    public static EntityArgument player()
    {
        return new EntityArgument(true, true);
    }

    public static EntityArgument players()
    {
        return new EntityArgument(false, true);
    }

    public static Entity getEntity(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        Collection<Entity> found = getEntities(context, name);
        if (found.isEmpty())
        {
            throw ERROR_NO_ENTITY_FOUND.create();
        }
        if (found.size() > 1)
        {
            throw ERROR_NOT_SINGLE_ENTITY.create();
        }
        return found.iterator().next();
    }

    public static Collection<Entity> getEntities(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        SelectorInput input = context.getArgument(name, SelectorInput.class);
        return input.resolveEntities(context.getSource());
    }

    public static EntityPlayerMP getPlayer(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        Collection<EntityPlayerMP> found = getPlayers(context, name);
        if (found.isEmpty())
        {
            throw ERROR_NO_ENTITY_FOUND.create();
        }
        if (found.size() > 1)
        {
            throw ERROR_NOT_SINGLE_ENTITY.create();
        }
        return found.iterator().next();
    }

    public static Collection<EntityPlayerMP> getPlayers(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        SelectorInput input = context.getArgument(name, SelectorInput.class);
        return input.resolvePlayers(context.getSource());
    }

    @Override
    public SelectorInput parse(StringReader reader) throws CommandSyntaxException
    {
        int start = reader.getCursor();
        if (!reader.canRead())
        {
            throw ERROR_EMPTY.createWithContext(reader);
        }
        if (reader.peek() == '@')
        {
            reader.skip();
            if (!reader.canRead())
            {
                throw ERROR_EMPTY.createWithContext(reader);
            }
            reader.skip(); // selector letter
            if (reader.canRead() && reader.peek() == '[')
            {
                int depth = 0;
                while (reader.canRead())
                {
                    char c = reader.read();
                    if (c == '[') depth++;
                    else if (c == ']')
                    {
                        depth--;
                        if (depth == 0) break;
                    }
                }
                if (depth != 0)
                {
                    throw ERROR_UNCLOSED_SELECTOR.createWithContext(reader);
                }
            }
        }
        else
        {
            while (reader.canRead() && reader.peek() != ' ')
            {
                reader.skip();
            }
        }
        String raw = reader.getString().substring(start, reader.getCursor());
        if (raw.isEmpty())
        {
            throw ERROR_EMPTY.createWithContext(reader);
        }
        return new SelectorInput(raw, this.single, this.playersOnly);
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        if (context.getSource() instanceof ISuggestionProvider provider)
        {
            String remaining = builder.getRemaining();
            // Inside selector brackets: @e[type=...,r=...]
            if (remaining.startsWith("@") && remaining.length() >= 3 && remaining.charAt(2) == '[' && !remaining.endsWith("]"))
            {
                return suggestSelectorArguments(provider, builder, remaining);
            }
            String lower = builder.getRemainingLowerCase();
            if (lower.isEmpty() || lower.startsWith("@"))
            {
                for (String[] tip : SELECTOR_TIPS)
                {
                    if (this.playersOnly && "@e".equals(tip[0]))
                    {
                        continue;
                    }
                    if (ISuggestionProvider.matchesSmart(lower, tip[0]))
                    {
                        builder.suggest(tip[0], new LiteralMessage(tip[1]));
                    }
                }
            }
            for (String player : provider.getOnlinePlayerNames())
            {
                if (ISuggestionProvider.matchesSmart(lower, player))
                {
                    builder.suggest(player);
                }
            }
            if (!this.playersOnly)
            {
                for (String sel : provider.getSelectedEntities())
                {
                    if (ISuggestionProvider.matchesSmart(lower, sel))
                    {
                        builder.suggest(sel);
                    }
                }
            }
            return builder.buildFuture();
        }
        return Suggestions.empty();
    }

    private CompletableFuture<Suggestions> suggestSelectorArguments(
            ISuggestionProvider provider,
            SuggestionsBuilder builder,
            String remaining
    )
    {
        String inside = remaining.substring(3); // after "@x["
        int lastComma = inside.lastIndexOf(',');
        int segmentStartInInside = lastComma >= 0 ? lastComma + 1 : 0;
        String currentSegment = inside.substring(segmentStartInInside);

        // Collect already-used keys (excluding repeatable 'tag') for Zsh-style deduplication
        Set<String> usedKeys = new HashSet<>();
        if (lastComma > 0)
        {
            for (String prev : inside.substring(0, lastComma).split(","))
            {
                int eq = prev.indexOf('=');
                if (eq > 0)
                {
                    String k = prev.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                    if (!"tag".equals(k))
                    {
                        usedKeys.add(k);
                    }
                }
            }
        }

        int eqIdx = currentSegment.indexOf('=');
        if (eqIdx < 0)
        {
            // Suggest attribute keys
            SuggestionsBuilder keyBuilder = builder.createOffset(builder.getStart() + 3 + segmentStartInInside);
            String typedKey = currentSegment.trim().toLowerCase(Locale.ROOT);
            for (String[] entry : SELECTOR_ARGS)
            {
                String key = entry[0];
                if (usedKeys.contains(key))
                {
                    continue;
                }
                if (ISuggestionProvider.matchesSmart(typedKey, key))
                {
                    keyBuilder.suggest(key + "=", new LiteralMessage(entry[1]));
                }
            }
            return keyBuilder.buildFuture();
        }

        // Suggest attribute values after '='
        String key = currentSegment.substring(0, eqIdx).trim().toLowerCase(Locale.ROOT);
        String rawVal = currentSegment.substring(eqIdx + 1);
        boolean negated = rawVal.startsWith("!");
        int valOffset = builder.getStart() + 3 + segmentStartInInside + eqIdx + 1 + (negated ? 1 : 0);
        SuggestionsBuilder valBuilder = builder.createOffset(valOffset);
        String typedVal = negated ? rawVal.substring(1) : rawVal;

        switch (key)
        {
            case "type" -> {
                for (ResourceLocation id : EntityList.getEntityNameList())
                {
                    if (ISuggestionProvider.matchesSmart(typedVal, id.toString())
                            || ISuggestionProvider.matchesSmart(typedVal, id.getPath()))
                    {
                        valBuilder.suggest(id.toString());
                    }
                }
            }
            case "m" -> ISuggestionProvider.suggest(GAMEMODE_VALUES, valBuilder);
            case "team" -> ISuggestionProvider.suggest(provider.getAllTeams(), valBuilder);
            case "name" -> ISuggestionProvider.suggest(provider.getOnlinePlayerNames(), valBuilder);
            default -> {
                if (!rawVal.isEmpty())
                {
                    valBuilder.suggest(rawVal + "]", new LiteralMessage("Close selector"));
                    valBuilder.suggest(rawVal + ",", new LiteralMessage("Next argument"));
                }
            }
        }
        return valBuilder.buildFuture();
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }

    public record SelectorInput(String raw, boolean single, boolean playersOnly)
    {
        public Collection<Entity> resolveEntities(CommandSource source) throws CommandSyntaxException
        {
            if (this.raw.startsWith("@"))
            {
                try
                {
                    List<Entity> matched = EntitySelector.matchEntities(source.getSender(), this.raw, Entity.class);
                    return matched != null ? matched : Collections.emptyList();
                }
                catch (CommandException e)
                {
                    throw new SimpleCommandExceptionType(new LiteralMessage(e.getMessage())).create();
                }
            }
            if (source.getServer() != null)
            {
                EntityPlayerMP player = source.getServer().getPlayerList().getPlayerByUsername(this.raw);
                if (player != null)
                {
                    return Collections.singletonList(player);
                }
            }
            return Collections.emptyList();
        }

        public Collection<EntityPlayerMP> resolvePlayers(CommandSource source) throws CommandSyntaxException
        {
            if (this.raw.startsWith("@"))
            {
                try
                {
                    List<EntityPlayerMP> matched = EntitySelector.matchEntities(source.getSender(), this.raw, EntityPlayerMP.class);
                    return matched != null ? matched : Collections.emptyList();
                }
                catch (CommandException e)
                {
                    throw new SimpleCommandExceptionType(new LiteralMessage(e.getMessage())).create();
                }
            }
            if (source.getServer() != null)
            {
                EntityPlayerMP player = source.getServer().getPlayerList().getPlayerByUsername(this.raw);
                if (player != null)
                {
                    return Collections.singletonList(player);
                }
            }
            return Collections.emptyList();
        }
    }

    public static final class Info implements ArgumentTypeInfo<EntityArgument, Info.Template>
    {
        @Override
        public void serializeToNetwork(Template template, PacketBuffer buf)
        {
            byte flags = 0;
            if (template.single) flags |= 1;
            if (template.playersOnly) flags |= 2;
            buf.writeByte(flags);
        }

        @Override
        public Template deserializeFromNetwork(PacketBuffer buf)
        {
            byte flags = buf.readByte();
            return new Template((flags & 1) != 0, (flags & 2) != 0);
        }

        @Override
        public Template unpack(EntityArgument arg)
        {
            return new Template(arg.single, arg.playersOnly);
        }

        public final class Template implements ArgumentTypeInfo.Template<EntityArgument>
        {
            final boolean single;
            final boolean playersOnly;

            Template(boolean single, boolean playersOnly)
            {
                this.single = single;
                this.playersOnly = playersOnly;
            }

            @Override
            public EntityArgument instantiate(Commands.CommandBuildContext ctx)
            {
                return new EntityArgument(this.single, this.playersOnly);
            }

            @Override
            public ArgumentTypeInfo<EntityArgument, ?> type()
            {
                return Info.this;
            }
        }
    }
}
