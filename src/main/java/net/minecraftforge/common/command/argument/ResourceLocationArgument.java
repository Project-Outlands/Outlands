package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.block.Block;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.Item;
import net.minecraft.potion.Potion;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.util.Arrays;
import java.util.Collection;

/**
 * Parses a Minecraft {@link ResourceLocation} (e.g. {@code minecraft:diamond_sword} or {@code stone}).
 */
public class ResourceLocationArgument implements ArgumentType<ResourceLocation>
{
    private static final Collection<String> EXAMPLES = Arrays.asList("foo", "foo:bar", "minecraft:stone");
    private static final SimpleCommandExceptionType ERROR_INVALID_ID =
            new SimpleCommandExceptionType(new LiteralMessage("Invalid resource location"));
    private static final DynamicCommandExceptionType ERROR_UNKNOWN_ITEM =
            new DynamicCommandExceptionType(id -> new LiteralMessage("Unknown item: " + id));
    private static final DynamicCommandExceptionType ERROR_UNKNOWN_BLOCK =
            new DynamicCommandExceptionType(id -> new LiteralMessage("Unknown block: " + id));
    private static final DynamicCommandExceptionType ERROR_UNKNOWN_POTION =
            new DynamicCommandExceptionType(id -> new LiteralMessage("Unknown potion: " + id));
    private static final DynamicCommandExceptionType ERROR_UNKNOWN_ENCHANTMENT =
            new DynamicCommandExceptionType(id -> new LiteralMessage("Unknown enchantment: " + id));

    public static ResourceLocationArgument id()
    {
        return new ResourceLocationArgument();
    }

    public static ResourceLocation getId(CommandContext<CommandSource> context, String name)
    {
        return context.getArgument(name, ResourceLocation.class);
    }

    public static Item getItem(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        ResourceLocation id = getId(context, name);
        Item item = ForgeRegistries.ITEMS.getValue(id);
        if (item == null)
        {
            throw ERROR_UNKNOWN_ITEM.create(id);
        }
        return item;
    }

    public static Block getBlock(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        ResourceLocation id = getId(context, name);
        Block block = ForgeRegistries.BLOCKS.getValue(id);
        if (block == null)
        {
            throw ERROR_UNKNOWN_BLOCK.create(id);
        }
        return block;
    }

    public static Potion getPotion(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        ResourceLocation id = getId(context, name);
        Potion potion = ForgeRegistries.POTIONS.getValue(id);
        if (potion == null)
        {
            throw ERROR_UNKNOWN_POTION.create(id);
        }
        return potion;
    }

    public static Enchantment getEnchantment(CommandContext<CommandSource> context, String name) throws CommandSyntaxException
    {
        ResourceLocation id = getId(context, name);
        Enchantment ench = ForgeRegistries.ENCHANTMENTS.getValue(id);
        if (ench == null)
        {
            throw ERROR_UNKNOWN_ENCHANTMENT.create(id);
        }
        return ench;
    }

    @Override
    public ResourceLocation parse(StringReader reader) throws CommandSyntaxException
    {
        int start = reader.getCursor();
        while (reader.canRead() && isAllowedChar(reader.peek()))
        {
            reader.skip();
        }
        String raw = reader.getString().substring(start, reader.getCursor());
        if (raw.isEmpty())
        {
            reader.setCursor(start);
            throw ERROR_INVALID_ID.createWithContext(reader);
        }
        return new ResourceLocation(raw);
    }

    private static boolean isAllowedChar(char c)
    {
        return (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || c == '_' || c == ':' || c == '/' || c == '.' || c == '-';
    }

    @Override
    public Collection<String> getExamples()
    {
        return EXAMPLES;
    }
}
