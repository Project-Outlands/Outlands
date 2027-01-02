package net.minecraftforge.common.command;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec2f;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Immutable command execution context wrapping 1.12.2's {@link ICommandSender}.
 * Mirrors modern Minecraft/NeoForge's {@code CommandSourceStack} for easy mod porting.
 */
public class CommandSource implements ISuggestionProvider
{
    public static final SimpleCommandExceptionType ERROR_NOT_PLAYER =
            new SimpleCommandExceptionType(new LiteralMessage("This command requires a player"));
    public static final SimpleCommandExceptionType ERROR_NOT_ENTITY =
            new SimpleCommandExceptionType(new LiteralMessage("This command requires an entity"));

    private final ICommandSender sender;
    @Nullable
    private final MinecraftServer server;
    @Nullable
    private final World world;
    private final Vec3d position;
    private final Vec2f rotation;
    @Nullable
    private final Entity entity;
    private final int permissionLevel;
    private final boolean silent;

    public CommandSource(
            ICommandSender sender,
            @Nullable MinecraftServer server,
            @Nullable World world,
            Vec3d position,
            Vec2f rotation,
            @Nullable Entity entity,
            int permissionLevel,
            boolean silent
    )
    {
        this.sender = sender;
        this.server = server;
        this.world = world;
        this.position = position;
        this.rotation = rotation;
        this.entity = entity;
        this.permissionLevel = permissionLevel;
        this.silent = silent;
    }

    public static CommandSource fromSender(ICommandSender sender, @Nullable MinecraftServer server)
    {
        MinecraftServer effectiveServer = server != null ? server : sender.getServer();
        World world = sender.getEntityWorld();
        Entity entity = sender.getCommandSenderEntity();
        Vec3d pos = sender.getPositionVector();
        Vec2f rot = entity != null ? new Vec2f(entity.rotationPitch, entity.rotationYaw) : Vec2f.ZERO;
        int permLevel = computePermissionLevel(sender, effectiveServer);
        return new CommandSource(sender, effectiveServer, world, pos, rot, entity, permLevel, false);
    }

    private static int computePermissionLevel(ICommandSender sender, @Nullable MinecraftServer server)
    {
        if (sender instanceof MinecraftServer)
        {
            return Commands.LEVEL_OWNERS;
        }
        if (sender instanceof EntityPlayerMP player && server != null)
        {
            if (server.isSinglePlayer() && server.worlds.length > 0 && server.worlds[0].getWorldInfo().areCommandsAllowed())
            {
                return Commands.LEVEL_OWNERS;
            }
            if (server.getPlayerList().canSendCommands(player.getGameProfile()))
            {
                var entry = server.getPlayerList().getOppedPlayers().getEntry(player.getGameProfile());
                return entry != null ? entry.getPermissionLevel() : server.getOpPermissionLevel();
            }
            return Commands.LEVEL_ALL;
        }
        // Probe standard levels 4..1 via ICommandSender.canUseCommand
        for (int level = Commands.LEVEL_OWNERS; level >= 1; level--)
        {
            if (sender.canUseCommand(level, ""))
            {
                return level;
            }
        }
        return Commands.LEVEL_ALL;
    }

    public ICommandSender getSender()
    {
        return this.sender;
    }

    @Nullable
    public MinecraftServer getServer()
    {
        return this.server;
    }

    @Nullable
    public World getWorld()
    {
        return this.world;
    }

    @Nullable
    public WorldServer getServerWorld()
    {
        return this.world instanceof WorldServer ws ? ws : null;
    }

    public Vec3d getPosition()
    {
        return this.position;
    }

    public BlockPos getBlockPos()
    {
        return new BlockPos(this.position.x, this.position.y, this.position.z);
    }

    public Vec2f getRotation()
    {
        return this.rotation;
    }

    @Nullable
    public Entity getEntity()
    {
        return this.entity;
    }

    public Entity getEntityOrException() throws CommandSyntaxException
    {
        if (this.entity == null)
        {
            throw ERROR_NOT_ENTITY.create();
        }
        return this.entity;
    }

    @Nullable
    public EntityPlayer getPlayer()
    {
        return this.entity instanceof EntityPlayer p ? p : null;
    }

    public EntityPlayerMP getPlayerOrException() throws CommandSyntaxException
    {
        if (this.entity instanceof EntityPlayerMP mp)
        {
            return mp;
        }
        throw ERROR_NOT_PLAYER.create();
    }

    public int getPermissionLevel()
    {
        return this.permissionLevel;
    }

    @Override
    public boolean hasPermission(int level)
    {
        return this.permissionLevel >= level;
    }

    public boolean canUseCommand(int permLevel, String commandName)
    {
        return this.permissionLevel >= permLevel && this.sender.canUseCommand(permLevel, commandName);
    }

    public CommandSource withPosition(Vec3d position)
    {
        return new CommandSource(this.sender, this.server, this.world, position, this.rotation, this.entity, this.permissionLevel, this.silent);
    }

    public CommandSource withRotation(Vec2f rotation)
    {
        return new CommandSource(this.sender, this.server, this.world, this.position, rotation, this.entity, this.permissionLevel, this.silent);
    }

    public CommandSource withEntity(@Nullable Entity entity)
    {
        return new CommandSource(this.sender, this.server, this.world, this.position, this.rotation, entity, this.permissionLevel, this.silent);
    }

    public CommandSource withWorld(@Nullable World world)
    {
        return new CommandSource(this.sender, this.server, world, this.position, this.rotation, this.entity, this.permissionLevel, this.silent);
    }

    public CommandSource withPermission(int level)
    {
        return new CommandSource(this.sender, this.server, this.world, this.position, this.rotation, this.entity, level, this.silent);
    }

    public CommandSource withSuppressedOutput()
    {
        return new CommandSource(this.sender, this.server, this.world, this.position, this.rotation, this.entity, this.permissionLevel, true);
    }

    public void sendSuccess(Supplier<ITextComponent> messageSupplier, boolean allowLogging)
    {
        // EntityPlayer.sendCommandFeedback reads server.worlds, unavailable on a client player
        // even when an integrated server exists. Local command output belongs to this GUI.
        if (!this.silent && ((this.world != null && this.world.isRemote) || this.sender.sendCommandFeedback()))
        {
            this.sender.sendMessage(messageSupplier.get());
        }
    }

    public void sendSuccess(ITextComponent message)
    {
        this.sendSuccess(() -> message, false);
    }

    public void sendFailure(ITextComponent message)
    {
        if (!this.silent)
        {
            ITextComponent copy = message.createCopy();
            copy.getStyle().setColor(TextFormatting.RED);
            this.sender.sendMessage(copy);
        }
    }

    public void sendFailure(String message)
    {
        this.sendFailure(new TextComponentString(message));
    }

    @Override
    public Collection<String> getOnlinePlayerNames()
    {
        if (this.server != null)
        {
            return Arrays.asList(this.server.getOnlinePlayerNames());
        }
        return Collections.emptyList();
    }

    @Override
    public Collection<String> getAllTeams()
    {
        if (this.world != null)
        {
            return this.world.getScoreboard().getTeamNames();
        }
        return Collections.emptyList();
    }

    @Override
    public Collection<ResourceLocation> getSoundResourceLocations()
    {
        return SoundEvent.REGISTRY.getKeys();
    }

    @Override
    public Collection<ResourceLocation> getRecipeNames()
    {
        return CraftingManager.REGISTRY.getKeys();
    }

    @Override
    public Collection<Integer> getDimensionIds()
    {
        return Arrays.asList(DimensionManager.getIDs());
    }

    @Override
    public CompletableFuture<Suggestions> customSuggestion(CommandContext<?> context)
    {
        return Suggestions.empty();
    }

}
