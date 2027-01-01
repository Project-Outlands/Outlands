package net.minecraftforge.common.command;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraftforge.common.command.argument.BlockPosArgument;
import net.minecraftforge.common.command.argument.EntityArgument;
import net.minecraftforge.common.command.argument.NBTCompoundTagArgument;
import net.minecraftforge.common.command.argument.ResourceLocationArgument;
import net.minecraftforge.common.command.argument.Vec3Argument;
import net.minecraftforge.event.RegisterCommandSchemasEvent;

/**
 * Built-in Brigadier completion & syntax highlighting schemas for 1.12.2 vanilla commands.
 * Registered through the exact same {@link RegisterCommandSchemasEvent} mechanism available to
 * third-party compatibility mods: execution remains delegated to vanilla {@code ICommand}s.
 */
public final class VanillaCommandSchemas
{
    private VanillaCommandSchemas() {}

    public static void registerAll(RegisterCommandSchemasEvent event)
    {
        // /gamemode <mode> [player]
        event.describe("gamemode", root -> {
            for (String mode : new String[] {"survival", "creative", "adventure", "spectator", "0", "1", "2", "3"})
            {
                root.then(Commands.literal(mode)
                        .then(Commands.argument("player", EntityArgument.players())));
            }
        });

        // /give <player> <item> [amount] [data] [nbt]
        event.describe("give", root -> root
                .then(Commands.argument("player", EntityArgument.players())
                        .then(Commands.argument("item", ResourceLocationArgument.id())
                                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ITEMS))
                                .then(Commands.argument("amount", IntegerArgumentType.integer(1, 64))
                                        .then(Commands.argument("data", IntegerArgumentType.integer(0))
                                                .then(Commands.argument("nbt", NBTCompoundTagArgument.compoundTag())))))));

        // /tp [target] <destination | x y z>
        event.describe("tp", root -> root
                .then(Commands.argument("target", EntityArgument.entities())
                        .then(Commands.argument("destination", EntityArgument.entity()))
                        .then(Commands.argument("pos", Vec3Argument.vec3())))
                .then(Commands.argument("pos", Vec3Argument.vec3())));

        // /teleport <entity> <x y z> [y-rot] [x-rot]
        event.describe("teleport", root -> root
                .then(Commands.argument("target", EntityArgument.entities())
                        .then(Commands.argument("pos", Vec3Argument.vec3())
                                .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                        .then(Commands.argument("pitch", FloatArgumentType.floatArg()))))));

        // /effect <player> <clear | effect [seconds] [amplifier] [hideParticles]>
        event.describe("effect", root -> root
                .then(Commands.argument("player", EntityArgument.entities())
                        .then(Commands.literal("clear"))
                        .then(Commands.argument("effect", ResourceLocationArgument.id())
                                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.POTIONS))
                                .then(Commands.argument("seconds", IntegerArgumentType.integer(0, 1000000))
                                        .then(Commands.argument("amplifier", IntegerArgumentType.integer(0, 255))
                                                .then(Commands.argument("hideParticles", BoolArgumentType.bool())))))));

        // /enchant <player> <enchantment> [level]
        event.describe("enchant", root -> root
                .then(Commands.argument("player", EntityArgument.players())
                        .then(Commands.argument("enchantment", ResourceLocationArgument.id())
                                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ENCHANTMENTS))
                                .then(Commands.argument("level", IntegerArgumentType.integer(1))))));

        // /time <set|add|query> ...
        event.describe("time", root -> root
                .then(Commands.literal("set")
                        .then(Commands.literal("day"))
                        .then(Commands.literal("night"))
                        .then(Commands.argument("value", IntegerArgumentType.integer(0))))
                .then(Commands.literal("add")
                        .then(Commands.argument("value", IntegerArgumentType.integer(0))))
                .then(Commands.literal("query")
                        .then(Commands.literal("daytime"))
                        .then(Commands.literal("gametime"))
                        .then(Commands.literal("day"))));

        // /weather <clear|rain|thunder> [duration]
        event.describe("weather", root -> {
            for (String w : new String[] {"clear", "rain", "thunder"})
            {
                root.then(Commands.literal(w)
                        .then(Commands.argument("duration", IntegerArgumentType.integer(1, 1000000))));
            }
        });

        // /difficulty <peaceful|easy|normal|hard>
        event.describe("difficulty", root -> {
            for (String d : new String[] {"peaceful", "easy", "normal", "hard", "0", "1", "2", "3"})
            {
                root.then(Commands.literal(d));
            }
        });

        // /gamerule <rule> [value]
        event.describe("gamerule", root -> root
                .then(Commands.argument("rule", StringArgumentType.word())
                        .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ASK_SERVER))
                        .then(Commands.argument("value", StringArgumentType.word())
                                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.BOOLEANS))))
                .fallbackToLegacy());

        // /kill [target]
        event.describe("kill", root -> root
                .then(Commands.argument("target", EntityArgument.entities())));

        // /clear [player] [item] [data] [maxCount] [nbt]
        event.describe("clear", root -> root
                .then(Commands.argument("player", EntityArgument.players())
                        .then(Commands.argument("item", ResourceLocationArgument.id())
                                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ITEMS))
                                .then(Commands.argument("data", IntegerArgumentType.integer(-1))
                                        .then(Commands.argument("maxCount", IntegerArgumentType.integer(-1))
                                                .then(Commands.argument("nbt", NBTCompoundTagArgument.compoundTag())))))));

        // /xp <amount[L]> [player]
        event.describe("xp", root -> root
                .then(Commands.argument("amount", StringArgumentType.word())
                        .then(Commands.argument("player", EntityArgument.players()))));

        // /setblock <pos> <block> [data] [oldBlockHandling] [nbt]
        event.describe("setblock", root -> root
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(Commands.argument("block", ResourceLocationArgument.id())
                                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.BLOCKS))
                                .then(Commands.argument("data", StringArgumentType.word())
                                        .then(Commands.literal("replace").then(Commands.argument("nbt", NBTCompoundTagArgument.compoundTag())))
                                        .then(Commands.literal("destroy").then(Commands.argument("nbt", NBTCompoundTagArgument.compoundTag())))
                                        .then(Commands.literal("keep").then(Commands.argument("nbt", NBTCompoundTagArgument.compoundTag())))))));

        // /fill <from> <to> <block> [data] [mode]
        event.describe("fill", root -> root
                .then(Commands.argument("from", BlockPosArgument.blockPos())
                        .then(Commands.argument("to", BlockPosArgument.blockPos())
                                .then(Commands.argument("block", ResourceLocationArgument.id())
                                        .suggests(SuggestionProviders.safelySwap(SuggestionProviders.BLOCKS))
                                        .then(Commands.argument("data", StringArgumentType.word())
                                                .then(Commands.literal("replace"))
                                                .then(Commands.literal("destroy"))
                                                .then(Commands.literal("keep"))
                                                .then(Commands.literal("hollow"))
                                                .then(Commands.literal("outline")))))));

        // /summon <entity> [pos] [nbt]
        event.describe("summon", root -> root
                .then(Commands.argument("entity", ResourceLocationArgument.id())
                        .suggests(SuggestionProviders.safelySwap(SuggestionProviders.SUMMONABLE_ENTITIES))
                        .then(Commands.argument("pos", Vec3Argument.vec3())
                                .then(Commands.argument("nbt", NBTCompoundTagArgument.compoundTag())))));

        // /locate <structure>
        event.describe("locate", root -> {
            for (String s : new String[] {"Stronghold", "Monument", "Village", "Mansion", "EndCity", "Fortress", "Temple", "Mineshaft"})
            {
                root.then(Commands.literal(s));
            }
            root.fallbackToLegacy();
        });

        // /playsound <sound> <source> <player> [pos] [volume] [pitch] [minVolume]
        event.describe("playsound", root -> {
            var soundArg = Commands.argument("sound", ResourceLocationArgument.id())
                    .suggests(SuggestionProviders.safelySwap(SuggestionProviders.AVAILABLE_SOUNDS));
            for (String cat : new String[] {"master", "music", "record", "weather", "block", "hostile", "neutral", "player", "ambient", "voice"})
            {
                soundArg.then(Commands.literal(cat)
                        .then(Commands.argument("player", EntityArgument.players())
                                .then(Commands.argument("pos", Vec3Argument.vec3())
                                        .then(Commands.argument("volume", FloatArgumentType.floatArg(0.0F))
                                                .then(Commands.argument("pitch", FloatArgumentType.floatArg(0.0F, 2.0F))
                                                        .then(Commands.argument("minVolume", FloatArgumentType.floatArg(0.0F, 1.0F))))))));
            }
            root.then(soundArg);
        });

        // /spawnpoint [player] [pos]
        event.describe("spawnpoint", root -> root
                .then(Commands.argument("player", EntityArgument.players())
                        .then(Commands.argument("pos", BlockPosArgument.blockPos()))));

        // /setworldspawn [pos]
        event.describe("setworldspawn", root -> root
                .then(Commands.argument("pos", BlockPosArgument.blockPos())));

        // /tell <player> <message>
        event.describe("tell", root -> root
                .then(Commands.argument("player", EntityArgument.player())
                        .then(Commands.argument("message", StringArgumentType.greedyString()))));

        // /op, /deop, /kick, /ban, /pardon
        event.describe("op", root -> root.then(Commands.argument("player", EntityArgument.player())));
        event.describe("deop", root -> root.then(Commands.argument("player", StringArgumentType.word())
                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ASK_SERVER))));
        event.describe("kick", root -> root.then(Commands.argument("player", EntityArgument.player())
                .then(Commands.argument("reason", StringArgumentType.greedyString()))));
        event.describe("ban", root -> root.then(Commands.argument("player", EntityArgument.player())
                .then(Commands.argument("reason", StringArgumentType.greedyString()))));
        event.describe("pardon", root -> root.then(Commands.argument("player", StringArgumentType.word())
                .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ASK_SERVER))));

        // /whitelist <on|off|list|add|remove|reload>
        event.describe("whitelist", root -> root
                .then(Commands.literal("on"))
                .then(Commands.literal("off"))
                .then(Commands.literal("list"))
                .then(Commands.literal("reload"))
                .then(Commands.literal("add").then(Commands.argument("player", EntityArgument.player())))
                .then(Commands.literal("remove").then(Commands.argument("player", StringArgumentType.word())
                        .suggests(SuggestionProviders.safelySwap(SuggestionProviders.ASK_SERVER)))));

        // /say, /me
        event.describe("say", root -> root.then(Commands.argument("message", StringArgumentType.greedyString())));
        event.describe("me", root -> root.then(Commands.argument("action", StringArgumentType.greedyString())));

        // /help [command | page]
        event.describe("help", root -> root.fallbackToLegacy());
    }
}
