package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.arguments.ArgumentType;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.common.command.Commands;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Convenience {@link ArgumentTypeInfo} for stateless argument types that require no serialized payload.
 * Mirrors NeoForge/Vanilla's {@code SingletonArgumentInfo}.
 */
public final class SingletonArgumentInfo<A extends ArgumentType<?>>
        implements ArgumentTypeInfo<A, SingletonArgumentInfo<A>.Template>
{
    private final Template template;

    private SingletonArgumentInfo(Function<Commands.CommandBuildContext, A> factory)
    {
        this.template = new Template(factory);
    }

    public static <T extends ArgumentType<?>> SingletonArgumentInfo<T> contextFree(Supplier<T> supplier)
    {
        return new SingletonArgumentInfo<>(ctx -> supplier.get());
    }

    public static <T extends ArgumentType<?>> SingletonArgumentInfo<T> contextAware(Function<Commands.CommandBuildContext, T> factory)
    {
        return new SingletonArgumentInfo<>(factory);
    }

    @Override
    public void serializeToNetwork(Template template, PacketBuffer buffer)
    {
        // Stateless: nothing to write
    }

    @Override
    public Template deserializeFromNetwork(PacketBuffer buffer)
    {
        return this.template;
    }

    @Override
    public Template unpack(A argument)
    {
        return this.template;
    }

    public final class Template implements ArgumentTypeInfo.Template<A>
    {
        private final Function<Commands.CommandBuildContext, A> factory;

        Template(Function<Commands.CommandBuildContext, A> factory)
        {
            this.factory = factory;
        }

        @Override
        public A instantiate(Commands.CommandBuildContext context)
        {
            return this.factory.apply(context);
        }

        @Override
        public ArgumentTypeInfo<A, ?> type()
        {
            return SingletonArgumentInfo.this;
        }
    }
}
