package net.minecraftforge.common.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

/**
 * Brigadier DSL entry point mirroring modern Minecraft/NeoForge's {@code Commands} class.
 */
public final class Commands
{
    public static final int LEVEL_ALL = 0;
    public static final int LEVEL_MODERATORS = 1;
    public static final int LEVEL_GAMEMASTERS = 2;
    public static final int LEVEL_ADMINS = 3;
    public static final int LEVEL_OWNERS = 4;

    private Commands() {}

    public static LiteralArgumentBuilder<CommandSource> literal(String name)
    {
        return LiteralArgumentBuilder.literal(name);
    }

    public static <T> RequiredArgumentBuilder<CommandSource, T> argument(String name, ArgumentType<T> type)
    {
        return RequiredArgumentBuilder.argument(name, type);
    }

    public enum EnvironmentType
    {
        ALL(true, true),
        DEDICATED(false, true),
        INTEGRATED(true, false);

        public final boolean includeIntegrated;
        public final boolean includeDedicated;

        EnvironmentType(boolean includeIntegrated, boolean includeDedicated)
        {
            this.includeIntegrated = includeIntegrated;
            this.includeDedicated = includeDedicated;
        }
    }

    /**
     * Context passed when building commands or instantiating context-aware argument types.
     * Mirrors NeoForge's {@code CommandBuildContext}.
     */
    public static final class CommandBuildContext
    {
        private static final CommandBuildContext SERVER = new CommandBuildContext(false);
        private static final CommandBuildContext CLIENT = new CommandBuildContext(true);

        private final boolean client;

        private CommandBuildContext(boolean client)
        {
            this.client = client;
        }

        public static CommandBuildContext server()
        {
            return SERVER;
        }

        public static CommandBuildContext client()
        {
            return CLIENT;
        }

        public boolean isClient()
        {
            return this.client;
        }
    }
}
