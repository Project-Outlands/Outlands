package net.minecraftforge.event;

import net.minecraftforge.common.command.CommandSchemaBuilder;
import net.minecraftforge.common.command.ICommandCompletionProvider;
import net.minecraftforge.fml.common.eventhandler.Event;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Fired after server commands are registered so compatibility mods, patches, or Outlands itself
 * can attach Brigadier completion/highlighting schemas and {@link ICommandCompletionProvider}s
 * to existing 1.12.2 {@link net.minecraft.command.ICommand}s without altering their execution.
 *
 * <p>Schemas registered for commands that are not present at runtime are silently ignored,
 * allowing soft-dependency compat mods.</p>
 */
public class RegisterCommandSchemasEvent extends Event
{
    private final Map<String, List<CommandSchemaBuilder>> schemas = new LinkedHashMap<>();
    private final List<ICommandCompletionProvider> providers = new ArrayList<>();

    /**
     * Attaches a Brigadier completion/parsing schema to an existing command name (without leading '/').
     * Execution continues to delegate to the original {@link net.minecraft.command.ICommand}.
     */
    public void describe(String commandName, Consumer<CommandSchemaBuilder> configurator)
    {
        String normalized = normalize(commandName);
        if (normalized.isEmpty())
        {
            return;
        }
        CommandSchemaBuilder builder = new CommandSchemaBuilder(normalized);
        configurator.accept(builder);
        this.schemas.computeIfAbsent(normalized, k -> new ArrayList<>()).add(builder);
    }

    /**
     * Registers a lightweight completion contributor (append, replace, or decorate with tooltips).
     */
    public void contribute(ICommandCompletionProvider provider)
    {
        if (provider != null)
        {
            this.providers.add(provider);
        }
    }

    public Map<String, List<CommandSchemaBuilder>> getSchemas()
    {
        return Collections.unmodifiableMap(this.schemas);
    }

    public List<ICommandCompletionProvider> getProviders()
    {
        return Collections.unmodifiableList(this.providers);
    }

    private static String normalize(String name)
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
