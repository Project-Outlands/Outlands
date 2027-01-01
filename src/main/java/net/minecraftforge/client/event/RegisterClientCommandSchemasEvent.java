package net.minecraftforge.client.event;

import net.minecraftforge.common.command.CommandSchemaBuilder;
import net.minecraftforge.common.command.ICommandCompletionProvider;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Client-side counterpart to {@link net.minecraftforge.event.RegisterCommandSchemasEvent}.
 * Allows client-only compatibility mods to provide local Brigadier schemas and completion
 * providers even when connected to vanilla or non-Outlands 1.12.2 servers.
 */
@SideOnly(Side.CLIENT)
public class RegisterClientCommandSchemasEvent extends Event
{
    private final Map<String, List<CommandSchemaBuilder>> schemas = new LinkedHashMap<>();
    private final List<ICommandCompletionProvider> providers = new ArrayList<>();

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
