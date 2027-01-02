package net.minecraftforge.common.command;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.command.argument.BlockPosArgument;
import net.minecraftforge.common.command.argument.ColorArgument;
import net.minecraftforge.common.command.argument.DimensionArgument;
import net.minecraftforge.common.command.argument.EntityArgument;
import net.minecraftforge.common.command.argument.ModIdArgument;
import net.minecraftforge.common.command.argument.NBTCompoundTagArgument;
import net.minecraftforge.common.command.argument.ResourceLocationArgument;
import net.minecraftforge.common.command.argument.Vec3Argument;
import net.minecraftforge.event.RegisterCommandSchemasEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Data-driven JSON loader for {@link RegisterCommandSchemasEvent}.
 *
 * <p>Allows modpack authors, server administrators, and compat patches to define Brigadier
 * completion/highlighting schemas for legacy 1.12.2 commands by placing {@code *.json} files
 * under {@code config/command_schemas/} without writing any Java code.</p>
 */
public final class JsonCommandSchemaLoader
{
    private static final Logger LOGGER = LogManager.getLogger();

    private JsonCommandSchemaLoader() {}

    /**
     * Scans {@code dir} for {@code *.json} files and registers all valid command schemas into {@code event}.
     * Silently returns if the directory does not exist.
     */
    public static int loadFromDirectory(@Nullable Path dir, RegisterCommandSchemasEvent event)
    {
        if (dir == null || !Files.isDirectory(dir))
        {
            return 0;
        }
        int loaded = 0;
        try (Stream<Path> stream = Files.list(dir))
        {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted()
                    .toList();
            for (Path file : files)
            {
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8))
                {
                    JsonElement root = JsonParser.parseReader(reader);
                    loaded += parseRootElement(root, event, file.getFileName().toString());
                }
                catch (Exception e)
                {
                    LOGGER.warn("Failed to load command schema JSON '{}': {}", file, e.getMessage());
                }
            }
        }
        catch (Exception e)
        {
            LOGGER.warn("Failed to scan command schemas directory '{}': {}", dir, e.getMessage());
        }
        return loaded;
    }

    /**
     * Parses a JSON string (either a single schema object or a JSON array of schema objects)
     * and registers them into {@code event}.
     */
    public static int loadFromJson(String json, RegisterCommandSchemasEvent event)
    {
        if (json == null || json.isBlank())
        {
            return 0;
        }
        JsonElement root = JsonParser.parseString(json);
        return parseRootElement(root, event, "<inline>");
    }

    private static int parseRootElement(JsonElement root, RegisterCommandSchemasEvent event, String sourceName)
    {
        if (root == null || root.isJsonNull())
        {
            return 0;
        }
        int count = 0;
        if (root.isJsonArray())
        {
            for (JsonElement elem : root.getAsJsonArray())
            {
                if (elem.isJsonObject() && registerSingleSchema(elem.getAsJsonObject(), event, sourceName))
                {
                    count++;
                }
            }
        }
        else if (root.isJsonObject())
        {
            if (registerSingleSchema(root.getAsJsonObject(), event, sourceName))
            {
                count++;
            }
        }
        return count;
    }

    private static boolean registerSingleSchema(JsonObject obj, RegisterCommandSchemasEvent event, String sourceName)
    {
        String command = getString(obj, "command");
        if (command == null || command.isBlank())
        {
            LOGGER.warn("Skipping command schema in '{}' without a 'command' field", sourceName);
            return false;
        }
        boolean fallback = obj.has("fallbackToLegacy") && obj.get("fallbackToLegacy").getAsBoolean();
        JsonArray children = obj.has("children") && obj.get("children").isJsonArray()
                ? obj.getAsJsonArray("children")
                : null;

        event.describe(command, root -> {
            if (children != null)
            {
                for (JsonElement childElem : children)
                {
                    if (childElem.isJsonObject())
                    {
                        ArgumentBuilder<CommandSource, ?> built = parseNode(childElem.getAsJsonObject(), sourceName);
                        if (built != null)
                        {
                            root.then(built);
                        }
                    }
                }
            }
            if (fallback)
            {
                root.fallbackToLegacy();
            }
        });
        return true;
    }

    @Nullable
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentBuilder<CommandSource, ?> parseNode(JsonObject obj, String sourceName)
    {
        String type = getString(obj, "type");
        String name = getString(obj, "name");
        if (name == null || name.isBlank())
        {
            LOGGER.warn("Skipping schema node in '{}' without a 'name'", sourceName);
            return null;
        }
        String normalizedType = type == null ? "literal" : type.trim().toLowerCase(Locale.ROOT);

        ArgumentBuilder<CommandSource, ?> builder;
        if ("literal".equals(normalizedType))
        {
            builder = LiteralArgumentBuilder.<CommandSource>literal(name);
        }
        else if ("argument".equals(normalizedType))
        {
            ArgumentType<?> argType = parseArgumentType(obj);
            RequiredArgumentBuilder<CommandSource, ?> req = RequiredArgumentBuilder.argument(name, (ArgumentType) argType);

            // Optional named SuggestionProvider (e.g. "outlands:items", "minecraft:ask_server")
            String providerId = getString(obj, "suggestionProvider");
            if (providerId != null && !providerId.isBlank())
            {
                SuggestionProvider<ISuggestionProvider> named = SuggestionProviders.getProvider(new ResourceLocation(providerId));
                req.suggests(SuggestionProviders.safelySwap(named));
            }
            else if (obj.has("suggestions") && obj.get("suggestions").isJsonArray())
            {
                List<StaticSuggestion> staticList = parseStaticSuggestions(obj.getAsJsonArray("suggestions"));
                if (!staticList.isEmpty())
                {
                    req.suggests((ctx, sb) -> {
                        String rem = sb.getRemainingLowerCase();
                        for (StaticSuggestion item : staticList)
                        {
                            if (ISuggestionProvider.matchesSmart(rem, item.text))
                            {
                                if (item.tooltip != null && !item.tooltip.isEmpty())
                                {
                                    sb.suggest(item.text, new LiteralMessage(item.tooltip));
                                }
                                else
                                {
                                    sb.suggest(item.text);
                                }
                            }
                        }
                        return sb.buildFuture();
                    });
                }
            }
            builder = req;
        }
        else
        {
            LOGGER.warn("Unknown schema node type '{}' in '{}'", type, sourceName);
            return null;
        }

        if (obj.has("children") && obj.get("children").isJsonArray())
        {
            for (JsonElement childElem : obj.getAsJsonArray("children"))
            {
                if (childElem.isJsonObject())
                {
                    ArgumentBuilder<CommandSource, ?> child = parseNode(childElem.getAsJsonObject(), sourceName);
                    if (child != null)
                    {
                        builder.then(child);
                    }
                }
            }
        }
        return builder;
    }

    private static ArgumentType<?> parseArgumentType(JsonObject obj)
    {
        String raw = getString(obj, "argumentType");
        if (raw == null || raw.isBlank())
        {
            return StringArgumentType.word();
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        return switch (key)
        {
            case "bool", "boolean", "brigadier:bool" -> BoolArgumentType.bool();
            case "int", "integer", "brigadier:integer" -> {
                int min = obj.has("min") ? obj.get("min").getAsInt() : Integer.MIN_VALUE;
                int max = obj.has("max") ? obj.get("max").getAsInt() : Integer.MAX_VALUE;
                yield IntegerArgumentType.integer(min, max);
            }
            case "long", "brigadier:long" -> {
                long min = obj.has("min") ? obj.get("min").getAsLong() : Long.MIN_VALUE;
                long max = obj.has("max") ? obj.get("max").getAsLong() : Long.MAX_VALUE;
                yield LongArgumentType.longArg(min, max);
            }
            case "float", "brigadier:float" -> {
                float min = obj.has("min") ? obj.get("min").getAsFloat() : -Float.MAX_VALUE;
                float max = obj.has("max") ? obj.get("max").getAsFloat() : Float.MAX_VALUE;
                yield FloatArgumentType.floatArg(min, max);
            }
            case "double", "brigadier:double" -> {
                double min = obj.has("min") ? obj.get("min").getAsDouble() : -Double.MAX_VALUE;
                double max = obj.has("max") ? obj.get("max").getAsDouble() : Double.MAX_VALUE;
                yield DoubleArgumentType.doubleArg(min, max);
            }
            case "string", "quotable_string", "brigadier:string" -> StringArgumentType.string();
            case "greedy_string", "greedy" -> StringArgumentType.greedyString();
            case "word", "single_word" -> StringArgumentType.word();
            case "player", "minecraft:player" -> EntityArgument.player();
            case "players", "minecraft:players" -> EntityArgument.players();
            case "entity", "minecraft:entity" -> EntityArgument.entity();
            case "entities", "minecraft:entities" -> EntityArgument.entities();
            case "block_pos", "pos", "minecraft:block_pos" -> BlockPosArgument.blockPos();
            case "vec3", "minecraft:vec3" -> Vec3Argument.vec3();
            case "resource_location", "id", "minecraft:resource_location" -> ResourceLocationArgument.id();
            case "color", "minecraft:color" -> ColorArgument.color();
            case "nbt", "nbt_compound_tag", "minecraft:nbt_compound_tag" -> NBTCompoundTagArgument.compoundTag();
            case "dimension", "minecraft:dimension" -> DimensionArgument.dimension();
            case "modid", "outlands:modid" -> ModIdArgument.modIdArgument();
            default -> StringArgumentType.word();
        };
    }

    private static List<StaticSuggestion> parseStaticSuggestions(JsonArray array)
    {
        List<StaticSuggestion> out = new ArrayList<>(array.size());
        for (JsonElement elem : array)
        {
            if (elem.isJsonPrimitive())
            {
                String text = elem.getAsString();
                if (!text.isEmpty())
                {
                    out.add(new StaticSuggestion(text, null));
                }
            }
            else if (elem.isJsonObject())
            {
                JsonObject item = elem.getAsJsonObject();
                String text = getString(item, "text");
                String tooltip = getString(item, "tooltip");
                if (text != null && !text.isEmpty())
                {
                    out.add(new StaticSuggestion(text, tooltip));
                }
            }
        }
        return out;
    }

    @Nullable
    private static String getString(JsonObject obj, String key)
    {
        if (obj.has(key) && obj.get(key).isJsonPrimitive())
        {
            return obj.get(key).getAsString();
        }
        return null;
    }

    private record StaticSuggestion(String text, @Nullable String tooltip) {}
}
