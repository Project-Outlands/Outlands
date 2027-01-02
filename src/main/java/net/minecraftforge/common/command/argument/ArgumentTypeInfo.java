package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.arguments.ArgumentType;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.common.command.Commands;

/**
 * Serializer descriptor for synchronizing Brigadier {@link ArgumentType}s between server and client.
 * Mirrors modern Minecraft/NeoForge's {@code ArgumentTypeInfo}.
 */
public interface ArgumentTypeInfo<A extends ArgumentType<?>, T extends ArgumentTypeInfo.Template<A>>
{
    void serializeToNetwork(T template, PacketBuffer buffer);

    T deserializeFromNetwork(PacketBuffer buffer);

    T unpack(A argument);

    interface Template<A extends ArgumentType<?>>
    {
        A instantiate(Commands.CommandBuildContext context);

        ArgumentTypeInfo<A, ?> type();
    }
}
