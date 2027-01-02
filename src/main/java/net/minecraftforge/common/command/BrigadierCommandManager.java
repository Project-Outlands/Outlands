package net.minecraftforge.common.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.BrigadierCommandEvent;
import net.minecraftforge.event.RegisterCommandSchemasEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.server.command.CommandTreeBase;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Coordinates the Brigadier {@link CommandDispatcher} alongside 1.12.2's legacy {@link ICommand}
 * registry, schema-only overlays ({@link RegisterCommandSchemasEvent}), and lightweight
 * {@link ICommandCompletionProvider} contributors.
 */
public class BrigadierCommandManager
{
    private static final Logger LOGGER = LogManager.getLogger();

    private final CommandDispatcher<CommandSource> dispatcher = new CommandDispatcher<>();
    private final Set<String> nativeBrigadierCommands = new HashSet<>();
    private final Set<String> legacyFallbackCommands = new HashSet<>();
    private final Map<String, ICommand> legacyCommands = new HashMap<>();
    private final Map<String, List<CommandSchemaBuilder>> registeredSchemas = new LinkedHashMap<>();
    private final Map<String, List<ICommandCompletionProvider>> commandProviders = new HashMap<>();
    private final List<ICommandCompletionProvider> globalProviders = new ArrayList<>();

    private boolean initialized = false;

    public CommandDispatcher<CommandSource> getDispatcher()
    {
        return this.dispatcher;
    }

    public boolean isNativeBrigadierCommand(String commandName)
    {
        return this.nativeBrigadierCommands.contains(normalizeName(commandName));
    }

    public boolean hasLegacyFallback(String commandName)
    {
        String normalized = normalizeName(commandName);
        ICommand command = this.legacyCommands.get(normalized);
        if (command == null)
        {
            return this.legacyFallbackCommands.contains(normalized);
        }
        String primaryName = normalizeName(command.getName());
        return this.legacyFallbackCommands.contains(primaryName)
                || !this.registeredSchemas.containsKey(primaryName);
    }

    /**
     * Fires {@link RegisterCommandsEvent} and {@link RegisterCommandSchemasEvent}, then builds
     * the unified server command tree bridging native Brigadier commands, schemas, and legacy {@link ICommand}s.
     */
    public void initializeServer(
            MinecraftServer server,
            Map<String, ICommand> existingLegacyCommands,
            Commands.EnvironmentType environment
    )
    {
        reset();
        for (Map.Entry<String, ICommand> entry : existingLegacyCommands.entrySet())
        {
            this.legacyCommands.put(normalizeName(entry.getKey()), entry.getValue());
        }

        // 1. Fire NeoForge-compatible RegisterCommandsEvent
        RegisterCommandsEvent registerEvent = new RegisterCommandsEvent(
                this.dispatcher,
                environment,
                Commands.CommandBuildContext.server()
        );
        MinecraftForge.EVENT_BUS.post(registerEvent);

        for (CommandNode<CommandSource> child : this.dispatcher.getRoot().getChildren())
        {
            this.nativeBrigadierCommands.add(child.getName().toLowerCase(Locale.ROOT));
        }

        // 2. Fire RegisterCommandSchemasEvent (built-in vanilla schemas + config JSON schemas + third-party compat mods)
        RegisterCommandSchemasEvent schemaEvent = new RegisterCommandSchemasEvent();
        VanillaCommandSchemas.registerAll(schemaEvent);
        if (server != null && server.getDataDirectory() != null)
        {
            JsonCommandSchemaLoader.loadFromDirectory(
                    server.getDataDirectory().toPath().resolve("config").resolve("command_schemas"),
                    schemaEvent
            );
        }
        MinecraftForge.EVENT_BUS.post(schemaEvent);

        applySchemasAndProviders(schemaEvent.getSchemas(), schemaEvent.getProviders());

        // 3. Bridge all existing legacy ICommands (skipping names claimed by native Brigadier commands)
        Set<ICommand> seen = new HashSet<>();
        for (Map.Entry<String, ICommand> entry : existingLegacyCommands.entrySet())
        {
            ICommand cmd = entry.getValue();
            if (cmd != null && seen.add(cmd))
            {
                bridgeLegacyCommand(cmd, server);
            }
        }
        this.initialized = true;
    }

    /**
     * Dynamically registers a legacy {@link ICommand} (e.g., added after startup) into the Brigadier tree.
     */
    public void onLegacyCommandRegistered(ICommand command, @Nullable MinecraftServer server)
    {
        if (command == null)
        {
            return;
        }
        String name = normalizeName(command.getName());
        this.legacyCommands.put(name, command);
        for (String alias : command.getAliases())
        {
            this.legacyCommands.put(normalizeName(alias), command);
        }
        if (this.initialized && !this.nativeBrigadierCommands.contains(name))
        {
            bridgeLegacyCommand(command, server);
        }
    }

    public void applySchemasAndProviders(
            Map<String, List<CommandSchemaBuilder>> schemas,
            List<ICommandCompletionProvider> providers
    )
    {
        for (Map.Entry<String, List<CommandSchemaBuilder>> entry : schemas.entrySet())
        {
            this.registeredSchemas
                    .computeIfAbsent(normalizeName(entry.getKey()), k -> new ArrayList<>())
                    .addAll(entry.getValue());
        }
        List<ICommandCompletionProvider> sorted = new ArrayList<>(providers);
        sorted.sort(Comparator.comparingInt(ICommandCompletionProvider::priority).reversed());
        for (ICommandCompletionProvider provider : sorted)
        {
            Set<String> targets = provider.targetCommands();
            if (targets == null || targets.isEmpty())
            {
                this.globalProviders.add(provider);
            }
            else
            {
                for (String target : targets)
                {
                    this.commandProviders
                            .computeIfAbsent(normalizeName(target), k -> new ArrayList<>())
                            .add(provider);
                }
            }
        }
    }

    /**
     * Executes a native Brigadier command. Returns the Brigadier result code (0 on syntax/runtime failure).
     */
    public int executeNative(ICommandSender sender, @Nullable MinecraftServer server, String rawInput)
    {
        String normalized = stripLeadingSlash(rawInput);
        CommandSource source = CommandSource.fromSender(sender, server);
        try
        {
            if (MinecraftForge.EVENT_BUS.post(new BrigadierCommandEvent(this.dispatcher, source, normalized)))
            {
                return 0;
            }
            return this.dispatcher.execute(normalized, source);
        }
        catch (CommandSyntaxException e)
        {
            source.sendFailure(e.getMessage());
            if (e.getInput() != null && e.getCursor() >= 0)
            {
                int pos = Math.min(e.getInput().length(), e.getCursor());
                String prefix = pos > 10 ? "..." + e.getInput().substring(pos - 10, pos) : e.getInput().substring(0, pos);
                String tail = pos < e.getInput().length() ? e.getInput().substring(pos) : "";
                TextComponentString contextMsg = new TextComponentString(
                        TextFormatting.GRAY + prefix + TextFormatting.RED + TextFormatting.UNDERLINE + tail + TextFormatting.RED + " <--[HERE]"
                );
                sender.sendMessage(contextMsg);
            }
            return 0;
        }
        catch (Exception e)
        {
            LOGGER.error("Command '{}' threw an exception", normalized, e);
            source.sendFailure("An unexpected error occurred while executing command: " + e.getMessage());
            return 0;
        }
    }

    /**
     * Computes Brigadier + schema + legacy fallback + {@link ICommandCompletionProvider} suggestions.
     */
    public CompletableFuture<Suggestions> getSuggestions(
            CommandSource source,
            String rawInput,
            int cursor,
            @Nullable BlockPos targetPos
    )
    {
        boolean hasSlash = rawInput.startsWith("/");
        String normalized = hasSlash ? rawInput.substring(1) : rawInput;
        int adjustedCursor = Math.max(0, Math.min(normalized.length(), hasSlash ? cursor - 1 : cursor));

        Map<CommandNode<CommandSource>, CommandNode<CommandSource>> originals = new IdentityHashMap<>();
        CommandDispatcher<CommandSource> visibleDispatcher = new CommandDispatcher<>(CommandHelper.copyVisibleTree(
                this.dispatcher.getRoot(), node -> canUseNode(node, source), originals));
        ParseResults<CommandSource> parseResults = visibleDispatcher.parse(normalized, source);
        // A hidden literal must not become a valid argument on a fallback branch.
        for (var path = parseResults.getContext(); path != null; path = path.getChild())
        {
            var previous = path.getRootNode();
            for (var parsed : path.getNodes())
            {
                if (parsed.getRange().getStart() >= adjustedCursor) break;
                if (!(parsed.getNode() instanceof LiteralCommandNode<?>))
                {
                    String word = normalized.substring(parsed.getRange().getStart(), adjustedCursor).split(" ", 2)[0];
                    if (originals.get(previous).getChild(word) instanceof LiteralCommandNode<?>
                            && previous.getChild(word) == null) return Suggestions.empty();
                }
                previous = parsed.getNode();
            }
        }
        var context = parseResults.getContext().findSuggestionContext(adjustedCursor);
        CommandNode<CommandSource> parent = context.parent;
        String remaining = normalized.substring(context.startPos, adjustedCursor).stripLeading();
        String token = remaining.split(" ", 2)[0];
        boolean restricted = false;
        for (CommandNode<CommandSource> child : originals.get(parent).getChildren())
        {
            if (parent.getChild(child.getName()) != null) continue;
            if (child instanceof LiteralCommandNode<?> literal)
            {
                if (literal.getLiteral().equals(token)) return Suggestions.empty();
                // An empty prefix requests every sibling, including hidden literals.
                if (literal.getLiteral().startsWith(remaining)) restricted = true;
            }
            else if (!(parent.getChild(token) instanceof LiteralCommandNode<?>))
            {
                restricted = true;
            }
        }
        CompletableFuture<Suggestions> baseFuture = visibleDispatcher.getCompletionSuggestions(parseResults, adjustedCursor);
        // A partial token may match both public and hidden siblings. Only return filtered native suggestions.
        if (restricted) return baseFuture;

        String commandName = extractCommandName(normalized);
        ICommand legacyCmd = commandName.isEmpty() ? null : this.legacyCommands.get(commandName);

        return baseFuture.thenCompose(baseSuggestions -> {
            Suggestions effective = baseSuggestions;

            // Fallback to legacy ICommand.getTabCompletions if needed
            if (effective.isEmpty()
                    && legacyCmd != null
                    && !this.nativeBrigadierCommands.contains(commandName)
                    && this.hasLegacyFallback(commandName)
                    && normalized.indexOf(' ') >= 0
                    && adjustedCursor > normalized.indexOf(' '))
            {
                if (canUseLegacyCompletion(legacyCmd, source, normalized, adjustedCursor))
                {
                    effective = queryLegacySuggestions(source, legacyCmd, normalized, adjustedCursor, targetPos);
                }
            }

            // Apply registered ICommandCompletionProviders (REPLACE / APPEND / DECORATE)
            return applyCompletionProviders(commandName, normalized, adjustedCursor, legacyCmd, source, effective, targetPos);
        });
    }

    private boolean canUseNode(CommandNode<CommandSource> node, CommandSource source)
    {
        try
        {
            return node.canUse(source);
        }
        catch (Throwable failure)
        {
            LOGGER.warn("Brigadier command permission check failed for {}", node.getName(), failure);
            return false;
        }
    }

    private boolean canUseLegacyCompletion(ICommand command, ISuggestionProvider source, String input, int cursor)
    {
        try
        {
            if (!(source instanceof CommandSource commandSource)) return false;
            MinecraftServer server = commandSource.getServer();
            if (!command.checkPermission(server, commandSource.getSender()))
            {
                return false;
            }
            ICommand current = command;
            String[] args = input.substring(input.indexOf(' ') + 1, cursor).trim().split("\\s+");
            for (String arg : args)
            {
                if (!(current instanceof CommandTreeBase tree)) break;
                ICommand child = tree.getSubCommands().stream()
                        .filter(candidate -> candidate.getName().equalsIgnoreCase(arg)
                                || candidate.getAliases().stream().anyMatch(alias -> alias.equalsIgnoreCase(arg)))
                        .findFirst().orElse(null);
                if (child == null) break;
                if (!child.checkPermission(server, commandSource.getSender())) return false;
                current = child;
            }
            return true;
        }
        catch (Throwable failure)
        {
            LOGGER.warn("Legacy command permission check failed for {}", command.getName(), failure);
            return false;
        }
    }

    /**
     * Builds a permission-filtered snapshot of the command tree for a specific player/source.
     */
    public RootCommandNode<CommandSource> getFilteredRoot(CommandSource source)
    {
        return CommandHelper.copyVisibleTree(this.dispatcher.getRoot(), node -> canUseNode(node, source));
    }

    private void bridgeLegacyCommand(ICommand command, @Nullable MinecraftServer server)
    {
        String name = normalizeName(command.getName());
        String literalName = stripLeadingSlash(command.getName()).trim();
        if (name.isEmpty() || this.nativeBrigadierCommands.contains(name))
        {
            return;
        }
        Predicate<CommandSource> permCheck = src -> {
            MinecraftServer srv = src.getServer() != null ? src.getServer() : server;
            try
            {
                return command.checkPermission(srv, src.getSender());
            }
            catch (Throwable t)
            {
                LOGGER.warn("Legacy command permission check failed for {}", command.getName(), t);
                return false;
            }
        };

        List<CommandSchemaBuilder> schemas = this.registeredSchemas.get(name);
        LiteralCommandNode<CommandSource> primaryNode;

        if (schemas != null && !schemas.isEmpty())
        {
            LiteralArgumentBuilder<CommandSource> rootBuilder = Commands.literal(literalName).requires(permCheck);
            primaryNode = rootBuilder.build();
            boolean anyFallback = false;
            for (CommandSchemaBuilder schema : schemas)
            {
                LiteralCommandNode<CommandSource> schemaNode = schema.build();
                Map<CommandNode<CommandSource>, CommandNode<CommandSource>> map = new HashMap<>();
                map.put(schemaNode, primaryNode);
                CommandHelper.mergeCommandNode(schemaNode, primaryNode, map, n -> true, CommandNode::createBuilder);
                if (schema.hasLegacyFallback())
                {
                    anyFallback = true;
                }
            }
            if (anyFallback)
            {
                this.legacyFallbackCommands.add(name);
            }
        }
        else if (command instanceof CommandTreeBase tree)
        {
            primaryNode = buildCommandTreeNode(literalName, tree, permCheck, server);
            this.legacyFallbackCommands.add(name);
        }
        else
        {
            primaryNode = Commands.literal(literalName)
                    .requires(permCheck)
                    .then(Commands.argument("args", StringArgumentType.greedyString())
                            .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ASK_SERVER)))
                    .build();
            this.legacyFallbackCommands.add(name);
        }

        this.dispatcher.getRoot().addChild(primaryNode);

        // Register aliases as redirects to the primary node
        for (String alias : command.getAliases())
        {
            String normalizedAlias = normalizeName(alias);
            String literalAlias = stripLeadingSlash(alias).trim();
            if (!normalizedAlias.isEmpty()
                    && !normalizedAlias.equals(name)
                    && !this.nativeBrigadierCommands.contains(normalizedAlias)
                    && this.dispatcher.getRoot().getChild(literalAlias) == null)
            {
                LiteralCommandNode<CommandSource> aliasNode = Commands.literal(literalAlias)
                        .requires(permCheck)
                        .redirect(primaryNode)
                        .build();
                this.dispatcher.getRoot().addChild(aliasNode);
            }
        }
    }

    private LiteralCommandNode<CommandSource> buildCommandTreeNode(
            String name,
            CommandTreeBase tree,
            Predicate<CommandSource> permCheck,
            @Nullable MinecraftServer server
    )
    {
        LiteralArgumentBuilder<CommandSource> builder = Commands.literal(name).requires(permCheck);
        for (ICommand sub : tree.getSubCommands())
        {
            String subName = normalizeName(sub.getName());
            String literalSubName = stripLeadingSlash(sub.getName()).trim();
            if (subName.isEmpty())
            {
                continue;
            }
            Predicate<CommandSource> subPerm = src -> {
                MinecraftServer srv = src.getServer() != null ? src.getServer() : server;
                try
                {
                    return sub.checkPermission(srv, src.getSender());
                }
                catch (Throwable t)
                {
                    LOGGER.warn("Legacy subcommand permission check failed for {}", sub.getName(), t);
                    return false;
                }
            };
            if (sub instanceof CommandTreeBase subTree)
            {
                builder.then(buildCommandTreeNode(literalSubName, subTree, subPerm, server));
            }
            else
            {
                builder.then(Commands.literal(literalSubName)
                        .requires(subPerm)
                        .then(Commands.argument("args", StringArgumentType.greedyString())
                                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ASK_SERVER))));
            }
        }
        return builder.build();
    }

    private Suggestions queryLegacySuggestions(
            CommandSource source,
            ICommand legacyCmd,
            String normalizedInput,
            int cursor,
            @Nullable BlockPos targetPos
    )
    {
        String upToCursor = normalizedInput.substring(0, cursor);
        int firstSpace = upToCursor.indexOf(' ');
        if (firstSpace < 0)
        {
            return Suggestions.empty().join();
        }
        String argPart = upToCursor.substring(firstSpace + 1);
        String[] args = argPart.split(" ", -1);
        int tokenStart = upToCursor.lastIndexOf(' ') + 1;
        BlockPos pos = targetPos != null ? targetPos : source.getBlockPos();

        try
        {
            List<String> completions = legacyCmd.getTabCompletions(source.getServer(), source.getSender(), args, pos);
            if (completions == null || completions.isEmpty())
            {
                return Suggestions.empty().join();
            }
            SuggestionsBuilder sb = new SuggestionsBuilder(normalizedInput, tokenStart);
            for (String c : completions)
            {
                if (c != null && !c.isEmpty())
                {
                    sb.suggest(TextFormatting.getTextWithoutFormattingCodes(c));
                }
            }
            return sb.build();
        }
        catch (Throwable t)
        {
            LOGGER.debug("Legacy tab completion failed for command '{}'", legacyCmd.getName(), t);
            return Suggestions.empty().join();
        }
    }

    private CompletableFuture<Suggestions> applyCompletionProviders(
            String commandName,
            String normalizedInput,
            int cursor,
            @Nullable ICommand legacyCmd,
            ISuggestionProvider source,
            Suggestions base,
            @Nullable BlockPos targetPos
    )
    {
        List<ICommandCompletionProvider> matching = new ArrayList<>();
        List<ICommandCompletionProvider> specific = this.commandProviders.get(commandName);
        if (specific != null)
        {
            matching.addAll(specific);
        }
        matching.addAll(this.globalProviders);
        if (matching.isEmpty())
        {
            return CompletableFuture.completedFuture(base);
        }
        matching.sort(Comparator.comparingInt(ICommandCompletionProvider::priority).reversed());

        String upToCursor = normalizedInput.substring(0, cursor);
        int firstSpace = upToCursor.indexOf(' ');
        List<String> args = firstSpace < 0
                ? List.of()
                : List.of(upToCursor.substring(firstSpace + 1).split(" ", -1));
        int tokenStart = upToCursor.lastIndexOf(' ') + 1;

        CompletableFuture<Suggestions> chain = CompletableFuture.completedFuture(base);
        for (ICommandCompletionProvider provider : matching)
        {
            chain = chain.thenCompose(current -> {
                SuggestionsBuilder builder = new SuggestionsBuilder(normalizedInput, tokenStart);
                ICommandCompletionProvider.CompletionContext ctx = new ICommandCompletionProvider.CompletionContext(
                        commandName,
                        normalizedInput,
                        cursor,
                        args,
                        legacyCmd,
                        source,
                        builder,
                        current, targetPos
                );
                return provider.suggest(ctx).thenApply(contributed -> {
                    if (contributed == null)
                    {
                        return current;
                    }
                    return switch (provider.mode())
                    {
                        case REPLACE -> contributed.isEmpty() ? current : contributed;
                        case DECORATE -> contributed;
                        case APPEND -> mergeSuggestions(normalizedInput, current, contributed);
                    };
                });
            });
        }
        return chain;
    }

    public static Suggestions mergeSuggestions(String input, Suggestions first, Suggestions second)
    {
        if (first.isEmpty())
        {
            return second;
        }
        if (second.isEmpty())
        {
            return first;
        }
        return Suggestions.merge(input, List.of(first, second));
    }

    private void reset()
    {
        this.dispatcher.getRoot().getChildren().clear();
        this.nativeBrigadierCommands.clear();
        this.legacyFallbackCommands.clear();
        this.legacyCommands.clear();
        this.registeredSchemas.clear();
        this.commandProviders.clear();
        this.globalProviders.clear();
        this.initialized = false;
    }

    public static String stripLeadingSlash(String raw)
    {
        if (raw == null)
        {
            return "";
        }
        String stripped = raw.stripLeading();
        return stripped.startsWith("/") ? stripped.substring(1) : stripped;
    }

    public static String extractCommandName(String normalizedInput)
    {
        if (normalizedInput == null || normalizedInput.isEmpty())
        {
            return "";
        }
        int space = normalizedInput.indexOf(' ');
        String first = space < 0 ? normalizedInput : normalizedInput.substring(0, space);
        return normalizeName(first);
    }

    private static String normalizeName(String name)
    {
        if (name == null)
        {
            return "";
        }
        String trimmed = name.trim();
        if (trimmed.startsWith("/"))
        {
            trimmed = trimmed.substring(1);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }
}
