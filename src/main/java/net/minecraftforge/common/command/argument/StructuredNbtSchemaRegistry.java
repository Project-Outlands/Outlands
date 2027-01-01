package net.minecraftforge.common.command.argument;

import net.minecraft.util.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Extensible registry describing structured SNBT / item-component-like fields for
 * context-aware autocompletion inside {@link NBTCompoundTagArgument}.
 *
 * <p>Inspired by PowerShell's structured object introspection and Minecraft 1.20.5+ Data Components,
 * adapted cleanly for 1.12.2's {@code NBTTagCompound} ecosystem so both vanilla commands and
 * third-party mods can declare nested key/value completions without requiring DataFixerUpper codecs.</p>
 */
public final class StructuredNbtSchemaRegistry
{
    private static final Map<String, NbtFieldSpec> GLOBAL_FIELDS = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, Map<String, NbtFieldSpec>> SCOPED_FIELDS = new ConcurrentHashMap<>();

    static
    {
        registerVanillaDefaults();
    }

    private StructuredNbtSchemaRegistry() {}

    /**
     * Registers a globally available top-level SNBT field specification.
     */
    public static void registerGlobalField(NbtFieldSpec spec)
    {
        if (spec != null && spec.key() != null && !spec.key().isEmpty())
        {
            GLOBAL_FIELDS.put(spec.key(), spec);
        }
    }

    /**
     * Registers a field specification scoped to a specific item, block, or entity {@link ResourceLocation}.
     */
    public static void registerScopedField(ResourceLocation targetId, NbtFieldSpec spec)
    {
        if (targetId != null && spec != null && spec.key() != null && !spec.key().isEmpty())
        {
            SCOPED_FIELDS.computeIfAbsent(targetId, k -> new ConcurrentHashMap<>()).put(spec.key(), spec);
        }
    }

    /**
     * Resolves the available fields at a nested key path (empty path = top-level compound).
     */
    public static Map<String, NbtFieldSpec> getFieldsAtPath(@Nullable ResourceLocation scope, List<String> path)
    {
        Map<String, NbtFieldSpec> root = new LinkedHashMap<>(GLOBAL_FIELDS);
        if (scope != null)
        {
            Map<String, NbtFieldSpec> scoped = SCOPED_FIELDS.get(scope);
            if (scoped != null)
            {
                root.putAll(scoped);
            }
        }
        Map<String, NbtFieldSpec> current = root;
        for (String segment : path)
        {
            NbtFieldSpec next = current.get(segment);
            if (next == null || next.nested().isEmpty())
            {
                return Collections.emptyMap();
            }
            current = next.nested();
        }
        return Collections.unmodifiableMap(current);
    }

    @Nullable
    public static NbtFieldSpec getField(@Nullable ResourceLocation scope, List<String> parentPath, String key)
    {
        return getFieldsAtPath(scope, parentPath).get(key);
    }

    private static void registerVanillaDefaults()
    {
        // ItemStack display compound
        Map<String, NbtFieldSpec> displayNested = new LinkedHashMap<>();
        displayNested.put("Name", NbtFieldSpec.of("Name", FieldType.STRING, "Custom item name", List.of("\"\"")));
        displayNested.put("Lore", NbtFieldSpec.of("Lore", FieldType.LIST, "Item lore lines", List.of("[\"\"]")));
        displayNested.put("color", NbtFieldSpec.of("color", FieldType.INTEGER, "Leather armor RGB color", List.of("16711680", "65280", "255")));
        registerGlobalField(NbtFieldSpec.compound("display", "Item display properties", displayNested));

        // Common ItemStack NBT
        registerGlobalField(NbtFieldSpec.of("Unbreakable", FieldType.BOOLEAN, "Prevent durability loss", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("HideFlags", FieldType.INTEGER, "Bitmask hiding tooltip sections", List.of("63", "1", "2", "4")));
        registerGlobalField(NbtFieldSpec.of("ench", FieldType.LIST, "Item enchantments", List.of("[{id:16,lvl:1}]")));
        registerGlobalField(NbtFieldSpec.of("AttributeModifiers", FieldType.LIST, "Custom attribute modifiers", List.of("[]")));
        registerGlobalField(NbtFieldSpec.of("CanDestroy", FieldType.LIST, "Adventure mode breakable blocks", List.of("[\"minecraft:stone\"]")));
        registerGlobalField(NbtFieldSpec.of("CanPlaceOn", FieldType.LIST, "Adventure mode placeable blocks", List.of("[\"minecraft:stone\"]")));
        registerGlobalField(NbtFieldSpec.of("RepairCost", FieldType.INTEGER, "Anvil repair cost", List.of("0")));
        registerGlobalField(NbtFieldSpec.of("SkullOwner", FieldType.STRING, "Player skull owner name", List.of("\"\"")));

        // Common Entity NBT
        registerGlobalField(NbtFieldSpec.of("CustomName", FieldType.STRING, "Custom entity display name", List.of("\"\"")));
        registerGlobalField(NbtFieldSpec.of("CustomNameVisible", FieldType.BOOLEAN, "Always render custom name", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("NoAI", FieldType.BOOLEAN, "Disable mob AI", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("Silent", FieldType.BOOLEAN, "Mute entity sounds", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("Invulnerable", FieldType.BOOLEAN, "Prevent non-creative damage", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("NoGravity", FieldType.BOOLEAN, "Disable gravity", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("Glowing", FieldType.BOOLEAN, "Render glowing outline", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("PersistenceRequired", FieldType.BOOLEAN, "Prevent natural despawn", List.of("1b", "0b")));
        registerGlobalField(NbtFieldSpec.of("Health", FieldType.FLOAT, "Entity current health", List.of("20.0f")));
        registerGlobalField(NbtFieldSpec.of("Motion", FieldType.LIST, "Velocity vector [x,y,z]", List.of("[0.0d,0.5d,0.0d]")));
        registerGlobalField(NbtFieldSpec.of("Tags", FieldType.LIST, "Scoreboard tags", List.of("[\"\"]")));
        registerGlobalField(NbtFieldSpec.of("ArmorItems", FieldType.LIST, "Equipped armor [feet,legs,chest,head]", List.of("[{},{},{},{}]")));
        registerGlobalField(NbtFieldSpec.of("HandItems", FieldType.LIST, "Held items [main,off]", List.of("[{},{}]")));
        registerGlobalField(NbtFieldSpec.of("ActiveEffects", FieldType.LIST, "Active potion effects", List.of("[{Id:1,Amplifier:0,Duration:600}]")));
    }

    public enum FieldType
    {
        BOOLEAN,
        INTEGER,
        FLOAT,
        STRING,
        COMPOUND,
        LIST
    }

    public record NbtFieldSpec(
            String key,
            FieldType type,
            @Nullable String description,
            List<String> valueExamples,
            Map<String, NbtFieldSpec> nested
    )
    {
        public static NbtFieldSpec of(String key, FieldType type, @Nullable String description, List<String> valueExamples)
        {
            return new NbtFieldSpec(key, type, description, valueExamples != null ? List.copyOf(valueExamples) : List.of(), Map.of());
        }

        public static NbtFieldSpec compound(String key, @Nullable String description, Map<String, NbtFieldSpec> nested)
        {
            return new NbtFieldSpec(key, FieldType.COMPOUND, description, List.of("{}"), nested != null ? Map.copyOf(nested) : Map.of());
        }
    }
}
