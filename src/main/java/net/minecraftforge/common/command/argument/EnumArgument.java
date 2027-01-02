package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.Dynamic2CommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.common.command.ISuggestionProvider;

import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Generic Java {@link Enum} argument type with automatic tab-completion and network sync.
 * Mirrors NeoForge's {@code EnumArgument<T>}.
 */
public class EnumArgument<T extends Enum<T>> implements ArgumentType<T>
{
    private static final Dynamic2CommandExceptionType INVALID_ENUM = new Dynamic2CommandExceptionType(
            (found, constants) -> new LiteralMessage("Invalid value '" + found + "', expected one of: " + constants)
    );

    private final Class<T> enumClass;

    private EnumArgument(Class<T> enumClass)
    {
        this.enumClass = enumClass;
    }

    public static <R extends Enum<R>> EnumArgument<R> enumArgument(Class<R> enumClass)
    {
        return new EnumArgument<>(enumClass);
    }

    public Class<T> getEnumClass()
    {
        return this.enumClass;
    }

    @Override
    public T parse(StringReader reader) throws CommandSyntaxException
    {
        String name = reader.readUnquotedString();
        T[] constants = this.enumClass.getEnumConstants();
        if (constants != null)
        {
            for (T constant : constants)
            {
                if (constant.name().equalsIgnoreCase(name))
                {
                    return constant;
                }
            }
        }
        String valid = constants == null ? "" : Arrays.stream(constants)
                .map(c -> c.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(", "));
        throw INVALID_ENUM.createWithContext(reader, name, valid);
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder)
    {
        T[] constants = this.enumClass.getEnumConstants();
        if (constants == null)
        {
            return Suggestions.empty();
        }
        return ISuggestionProvider.suggest(
                Stream.of(constants).map(c -> c.name().toLowerCase(Locale.ROOT)),
                builder
        );
    }

    @Override
    public Collection<String> getExamples()
    {
        T[] constants = this.enumClass.getEnumConstants();
        if (constants == null)
        {
            return Arrays.asList();
        }
        return Stream.of(constants)
                .map(c -> c.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.toList());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static final class Info<E extends Enum<E>> implements ArgumentTypeInfo<EnumArgument<E>, Info<E>.Template>
    {
        @Override
        public void serializeToNetwork(Template template, PacketBuffer buf)
        {
            buf.writeString(template.enumClass.getName());
        }

        @Override
        public Template deserializeFromNetwork(PacketBuffer buf)
        {
            String className = buf.readString(32767);
            try
            {
                Class<?> clazz = Class.forName(className, false, EnumArgument.class.getClassLoader());
                if (clazz.isEnum())
                {
                    return new Template((Class<E>) clazz);
                }
            }
            catch (ClassNotFoundException | LinkageError | SecurityException ignored)
            {
            }
            return new Template((Class<E>) (Class<?>) FallbackEnum.class);
        }

        @Override
        public Template unpack(EnumArgument<E> arg)
        {
            return new Template(arg.getEnumClass());
        }

        public final class Template implements ArgumentTypeInfo.Template<EnumArgument<E>>
        {
            final Class<E> enumClass;

            Template(Class<E> enumClass)
            {
                this.enumClass = enumClass;
            }

            @Override
            public EnumArgument<E> instantiate(Commands.CommandBuildContext ctx)
            {
                return new EnumArgument<>(this.enumClass);
            }

            @Override
            public ArgumentTypeInfo<EnumArgument<E>, ?> type()
            {
                return Info.this;
            }
        }
    }

    private enum FallbackEnum {}
}
