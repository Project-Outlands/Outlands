package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.common.command.ISuggestionProvider;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Built-in client-side {@code /man [command [subcommand...]]} command inspired by Unix {@code man}.
 * Inspects the merged Brigadier command tree (client commands, server Brigadier commands, schemas,
 * and expanded {@code CommandTreeBase}s) without modifying vanilla {@code /help}.
 */
@SideOnly(Side.CLIENT)
public final class ManCommand
{
    private static final int MAX_USAGE_LINES = 24;

    private ManCommand() {}

    public static void register(CommandDispatcher<CommandSource> dispatcher)
    {
        dispatcher.register(
                Commands.literal("man")
                        .executes(ctx -> showOverview(ctx.getSource()))
                        .then(Commands.argument("path", StringArgumentType.greedyString())
                                .suggests(ManCommand::suggestPath)
                                .executes(ctx -> showManual(ctx.getSource(), StringArgumentType.getString(ctx, "path"))))
        );
    }

    private static int showOverview(CommandSource source)
    {
        CommandDispatcher<ISuggestionProvider> merged = ClientCommandManager.getInstance().getMergedDispatcher();
        List<String> lines = formatOverview(merged);
        for (String line : lines)
        {
            source.sendSuccess(new TextComponentString(line));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int showManual(CommandSource source, String path)
    {
        ClientCommandManager manager = ClientCommandManager.getInstance();
        CommandDispatcher<ISuggestionProvider> merged = manager.getMergedDispatcher();
        ISuggestionProvider provider = manager.createSuggestionProvider(null);
        List<String> lines = formatManual(merged, provider, path);
        for (String line : lines)
        {
            source.sendSuccess(new TextComponentString(line));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static CompletableFuture<Suggestions> suggestPath(
            CommandContext<CommandSource> context,
            SuggestionsBuilder builder
    )
    {
        CommandDispatcher<ISuggestionProvider> merged = ClientCommandManager.getInstance().getMergedDispatcher();
        return suggestPathInDispatcher(merged, builder);
    }

    public static CompletableFuture<Suggestions> suggestPathInDispatcher(
            CommandDispatcher<ISuggestionProvider> dispatcher,
            SuggestionsBuilder builder
    )
    {
        String remaining = builder.getRemaining();
        String[] parts = remaining.split(" ", -1);
        CommandNode<ISuggestionProvider> current = dispatcher.getRoot();

        // Walk complete segments before the last token
        for (int i = 0; i < parts.length - 1; i++)
        {
            String seg = parts[i].trim().toLowerCase(Locale.ROOT);
            if (seg.isEmpty())
            {
                continue;
            }
            if (seg.startsWith("/"))
            {
                seg = seg.substring(1);
            }
            CommandNode<ISuggestionProvider> next = findChildIgnoreCase(current, seg);
            if (next == null)
            {
                return Suggestions.empty();
            }
            current = next.getRedirect() != null ? next.getRedirect() : next;
        }

        int lastSpace = remaining.lastIndexOf(' ');
        SuggestionsBuilder subBuilder = lastSpace >= 0
                ? builder.createOffset(builder.getStart() + lastSpace + 1)
                : builder;
        String token = parts[parts.length - 1];
        if (token.startsWith("/"))
        {
            token = token.substring(1);
        }

        for (CommandNode<ISuggestionProvider> child : current.getChildren())
        {
            if (child instanceof LiteralCommandNode<ISuggestionProvider> lit)
            {
                String name = lit.getLiteral();
                if (ISuggestionProvider.matchesSmart(token, name))
                {
                    if (lit.getRedirect() != null)
                    {
                        subBuilder.suggest(name, new LiteralMessage("alias -> /" + lit.getRedirect().getName()));
                    }
                    else
                    {
                        subBuilder.suggest(name);
                    }
                }
            }
        }
        return subBuilder.buildFuture();
    }

    public static List<String> formatOverview(CommandDispatcher<ISuggestionProvider> dispatcher)
    {
        List<String> names = new ArrayList<>();
        for (CommandNode<ISuggestionProvider> child : dispatcher.getRoot().getChildren())
        {
            names.add(child.getName());
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);

        List<String> out = new ArrayList<>();
        out.add(TextFormatting.GOLD + "=== MAN (" + names.size() + " commands) — /man <command> [subcommand...] ===");
        if (names.isEmpty())
        {
            out.add(TextFormatting.GRAY + "  (no commands registered in command tree)");
            return out;
        }
        StringBuilder row = new StringBuilder();
        for (int i = 0; i < names.size(); i++)
        {
            if (row.length() > 0)
            {
                row.append(TextFormatting.DARK_GRAY).append(", ");
            }
            row.append(TextFormatting.GREEN).append("/").append(names.get(i));
            if (row.length() > 140 || i == names.size() - 1)
            {
                out.add("  " + row);
                row.setLength(0);
            }
        }
        return out;
    }

    public static List<String> formatManual(
            CommandDispatcher<ISuggestionProvider> dispatcher,
            ISuggestionProvider provider,
            String rawPath
    )
    {
        List<String> out = new ArrayList<>();
        String cleaned = rawPath == null ? "" : rawPath.trim();
        if (cleaned.startsWith("/"))
        {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty())
        {
            return formatOverview(dispatcher);
        }

        String[] tokens = cleaned.split("\\s+");
        CommandNode<ISuggestionProvider> current = dispatcher.getRoot();
        StringBuilder resolvedPath = new StringBuilder();
        CommandNode<ISuggestionProvider> redirectOrigin = null;

        for (String tok : tokens)
        {
            CommandNode<ISuggestionProvider> next = findChildIgnoreCase(current, tok);
            if (next == null)
            {
                out.add(TextFormatting.RED + "No manual entry for '/" + cleaned + "'.");
                List<String> available = listLiteralChildren(current);
                if (!available.isEmpty())
                {
                    out.add(TextFormatting.GRAY + "Available subcommands: " + TextFormatting.AQUA + String.join(", ", available));
                }
                return out;
            }
            if (resolvedPath.length() > 0)
            {
                resolvedPath.append(' ');
            }
            resolvedPath.append(next.getName());
            if (next.getRedirect() != null)
            {
                redirectOrigin = next;
                current = next.getRedirect();
            }
            else
            {
                current = next;
            }
        }

        String prefix = "/" + resolvedPath;
        out.add(TextFormatting.GOLD + "=== MAN: " + prefix + " ===");
        if (redirectOrigin != null)
        {
            out.add(TextFormatting.AQUA + "  Alias of: /" + current.getName());
        }

        List<String> usages = collectUsagePaths(current);
        int shown = 0;
        if (current.getCommand() != null)
        {
            out.add("  " + TextFormatting.WHITE + prefix);
            shown++;
        }
        for (String usage : usages)
        {
            if (shown >= MAX_USAGE_LINES)
            {
                out.add(TextFormatting.GRAY + "  ... (" + (usages.size() - shown) + " more variants; narrow with /man " + resolvedPath + " <subcommand>)");
                break;
            }
            out.add("  " + TextFormatting.WHITE + prefix + " " + colorizeUsage(usage));
            shown++;
        }
        if (shown == 0)
        {
            out.add("  " + TextFormatting.WHITE + prefix + TextFormatting.GRAY + " [args...]");
        }
        return out;
    }

    /**
     * Walks all child branches including schema-only / synced leaf nodes that do not carry an
     * {@code executes} callback (unlike Brigadier's {@code getAllUsage}, which skips non-executable leaves).
     */
    private static List<String> collectUsagePaths(CommandNode<ISuggestionProvider> root)
    {
        List<String> result = new ArrayList<>();
        collectUsagePathsRecursive(root, "", new java.util.IdentityHashMap<>(), result);
        return result;
    }

    private static void collectUsagePathsRecursive(
            CommandNode<ISuggestionProvider> node,
            String prefix,
            java.util.Map<CommandNode<ISuggestionProvider>, Boolean> visited,
            List<String> out
    )
    {
        if (out.size() >= MAX_USAGE_LINES + 16)
        {
            return;
        }
        for (CommandNode<ISuggestionProvider> child : node.getChildren())
        {
            String token = child.getUsageText();
            String nextPrefix = prefix.isEmpty() ? token : prefix + " " + token;
            CommandNode<ISuggestionProvider> target = child.getRedirect() != null ? child.getRedirect() : child;
            boolean hasChildren = !target.getChildren().isEmpty();

            if (child.getCommand() != null || !hasChildren)
            {
                out.add(nextPrefix);
            }
            if (hasChildren && !visited.containsKey(target))
            {
                visited.put(target, Boolean.TRUE);
                collectUsagePathsRecursive(target, nextPrefix, visited, out);
                visited.remove(target);
            }
        }
    }

    private static String colorizeUsage(String usage)
    {
        StringBuilder sb = new StringBuilder();
        String[] parts = usage.split(" ");
        for (int i = 0; i < parts.length; i++)
        {
            if (i > 0) sb.append(' ');
            String p = parts[i];
            if (p.startsWith("<") || p.startsWith("["))
            {
                sb.append(TextFormatting.YELLOW).append(p);
            }
            else
            {
                sb.append(TextFormatting.AQUA).append(p);
            }
        }
        return sb.toString();
    }

    private static CommandNode<ISuggestionProvider> findChildIgnoreCase(
            CommandNode<ISuggestionProvider> parent,
            String name
    )
    {
        CommandNode<ISuggestionProvider> exact = parent.getChild(name);
        if (exact != null)
        {
            return exact;
        }
        for (CommandNode<ISuggestionProvider> child : parent.getChildren())
        {
            if (child.getName().equalsIgnoreCase(name))
            {
                return child;
            }
        }
        return null;
    }

    private static List<String> listLiteralChildren(CommandNode<ISuggestionProvider> parent)
    {
        List<String> list = new ArrayList<>();
        for (CommandNode<ISuggestionProvider> child : parent.getChildren())
        {
            if (child instanceof LiteralCommandNode<ISuggestionProvider> lit)
            {
                list.add(lit.getLiteral());
            }
        }
        list.sort(Comparator.naturalOrder());
        return list;
    }
}
