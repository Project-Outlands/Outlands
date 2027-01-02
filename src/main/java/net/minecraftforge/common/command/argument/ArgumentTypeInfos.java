package net.minecraftforge.common.command.argument;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.command.Commands;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry mapping {@link ArgumentType} classes and {@link ResourceLocation} IDs to their
 * {@link ArgumentTypeInfo} serializers. Mirrors NeoForge's {@code ArgumentTypeInfos}.
 */
public final class ArgumentTypeInfos
{
    private static final Map<Class<?>, ArgumentTypeInfo<?, ?>> BY_CLASS = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, ArgumentTypeInfo<?, ?>> BY_ID = new ConcurrentHashMap<>();
    private static final Map<ArgumentTypeInfo<?, ?>, ResourceLocation> ID_BY_INFO = new ConcurrentHashMap<>();

    static
    {
        // Brigadier primitives
        register(new ResourceLocation("brigadier", "bool"), BoolArgumentType.class, SingletonArgumentInfo.contextFree(BoolArgumentType::bool));
        register(new ResourceLocation("brigadier", "float"), FloatArgumentType.class, new FloatInfo());
        register(new ResourceLocation("brigadier", "double"), DoubleArgumentType.class, new DoubleInfo());
        register(new ResourceLocation("brigadier", "integer"), IntegerArgumentType.class, new IntegerInfo());
        register(new ResourceLocation("brigadier", "long"), LongArgumentType.class, new LongInfo());
        register(new ResourceLocation("brigadier", "string"), StringArgumentType.class, new StringInfo());

        // Minecraft & NeoForge-compatible built-ins
        register(new ResourceLocation("minecraft", "resource_location"), ResourceLocationArgument.class,
                SingletonArgumentInfo.contextFree(ResourceLocationArgument::id));
        register(new ResourceLocation("minecraft", "entity"), EntityArgument.class, new EntityArgument.Info());
        register(new ResourceLocation("minecraft", "block_pos"), BlockPosArgument.class,
                SingletonArgumentInfo.contextFree(BlockPosArgument::blockPos));
        register(new ResourceLocation("minecraft", "vec3"), Vec3Argument.class,
                SingletonArgumentInfo.contextFree(Vec3Argument::vec3));
        register(new ResourceLocation("minecraft", "color"), ColorArgument.class,
                SingletonArgumentInfo.contextFree(ColorArgument::color));
        register(new ResourceLocation("minecraft", "nbt_compound_tag"), NBTCompoundTagArgument.class,
                SingletonArgumentInfo.contextFree(NBTCompoundTagArgument::compoundTag));
        register(new ResourceLocation("minecraft", "dimension"), DimensionArgument.class,
                SingletonArgumentInfo.contextFree(DimensionArgument::dimension));
        registerEnumInfo();
        register(new ResourceLocation("outlands", "modid"), ModIdArgument.class,
                SingletonArgumentInfo.contextFree(ModIdArgument::modIdArgument));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void registerEnumInfo()
    {
        register(new ResourceLocation("outlands", "enum"), (Class) EnumArgument.class, new EnumArgument.Info());
    }

    private ArgumentTypeInfos() {}

    /**
     * Associates a custom {@link ArgumentType} class with its {@link ArgumentTypeInfo} and registers it under {@code id}.
     */
    public static <A extends ArgumentType<?>, T extends ArgumentTypeInfo.Template<A>, I extends ArgumentTypeInfo<A, T>> I register(
            ResourceLocation id,
            Class<A> clazz,
            I info
    )
    {
        BY_CLASS.put(clazz, info);
        BY_ID.put(id, info);
        ID_BY_INFO.put(info, id);
        return info;
    }

    /**
     * NeoForge-compatible alias for registering by class (requires also binding an ID via {@link #register}).
     */
    public static <A extends ArgumentType<?>, T extends ArgumentTypeInfo.Template<A>, I extends ArgumentTypeInfo<A, T>> I registerByClass(
            Class<A> clazz,
            I info
    )
    {
        BY_CLASS.put(clazz, info);
        return info;
    }

    public static boolean isClassRecognized(Class<?> clazz)
    {
        return BY_CLASS.containsKey(clazz);
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static <A extends ArgumentType<?>> ArgumentTypeInfo<A, ?> byClass(A argument)
    {
        return (ArgumentTypeInfo<A, ?>) BY_CLASS.get(argument.getClass());
    }

    @Nullable
    public static ArgumentTypeInfo<?, ?> byId(ResourceLocation id)
    {
        return BY_ID.get(id);
    }

    @Nullable
    public static ResourceLocation getId(ArgumentTypeInfo<?, ?> info)
    {
        return ID_BY_INFO.get(info);
    }

    @SuppressWarnings("unchecked")
    public static <A extends ArgumentType<?>, T extends ArgumentTypeInfo.Template<A>> void serializeArgument(
            PacketBuffer buf,
            A argument
    )
    {
        PacketBuffer payload = new PacketBuffer(buf.alloc().buffer());
        try
        {
            serializeArgumentPayload(payload, argument);
            if (payload.readableBytes() > 1024 * 1024)
            {
                throw new IllegalArgumentException("Argument type payload too large");
            }
            buf.writeResourceLocation(readArgumentId(payload));
            buf.writeVarInt(payload.readableBytes());
            buf.writeBytes(payload, payload.readerIndex(), payload.readableBytes());
        }
        finally
        {
            payload.release();
        }
    }

    private static ResourceLocation readArgumentId(PacketBuffer payload)
    {
        return payload.readResourceLocation();
    }

    @SuppressWarnings("unchecked")
    private static <A extends ArgumentType<?>, T extends ArgumentTypeInfo.Template<A>> void serializeArgumentPayload(PacketBuffer buf, A argument)
    {
        ArgumentTypeInfo<A, T> info = (ArgumentTypeInfo<A, T>) byClass(argument);
        if (info == null)
        {
            // Gracefully degrade unrecognized custom argument types to greedy/word string on client
            info = (ArgumentTypeInfo<A, T>) byClass(StringArgumentType.word());
            ResourceLocation id = getId(info);
            buf.writeResourceLocation(id);
            ((StringInfo) info).serializeToNetwork(((StringInfo) info).unpack(StringArgumentType.word()), buf);
            return;
        }
        ResourceLocation id = getId(info);
        if (id == null)
        {
            id = new ResourceLocation("brigadier", "string");
            buf.writeResourceLocation(id);
            buf.writeVarInt(0);
            return;
        }
        buf.writeResourceLocation(id);
        T template = info.unpack(argument);
        info.serializeToNetwork(template, buf);
    }

    public static ArgumentType<?> deserializeArgument(PacketBuffer buf, Commands.CommandBuildContext context)
    {
        ResourceLocation id = buf.readResourceLocation();
        int length = buf.readVarInt();
        if (length < 0 || length > 1024 * 1024 || length > buf.readableBytes())
        {
            throw new IllegalArgumentException("Invalid argument type payload length: " + length);
        }
        PacketBuffer payload = new PacketBuffer(buf.readSlice(length));
        ArgumentTypeInfo<?, ?> info = byId(id);
        if (info == null)
        {
            return StringArgumentType.word();
        }
        ArgumentTypeInfo.Template<?> template = info.deserializeFromNetwork(payload);
        if (payload.isReadable())
        {
            throw new IllegalArgumentException("Argument type payload was not fully consumed: " + id);
        }
        return template.instantiate(context);
    }

    // ---- Built-in Brigadier primitive serializers ----

    private static byte createNumberFlags(boolean hasMin, boolean hasMax)
    {
        byte flags = 0;
        if (hasMin) flags |= 1;
        if (hasMax) flags |= 2;
        return flags;
    }

    private static final class FloatInfo implements ArgumentTypeInfo<FloatArgumentType, FloatInfo.Template>
    {
        @Override
        public void serializeToNetwork(Template template, PacketBuffer buf)
        {
            boolean hasMin = template.min != -Float.MAX_VALUE;
            boolean hasMax = template.max != Float.MAX_VALUE;
            buf.writeByte(createNumberFlags(hasMin, hasMax));
            if (hasMin) buf.writeFloat(template.min);
            if (hasMax) buf.writeFloat(template.max);
        }

        @Override
        public Template deserializeFromNetwork(PacketBuffer buf)
        {
            byte flags = buf.readByte();
            float min = (flags & 1) != 0 ? buf.readFloat() : -Float.MAX_VALUE;
            float max = (flags & 2) != 0 ? buf.readFloat() : Float.MAX_VALUE;
            return new Template(min, max);
        }

        @Override
        public Template unpack(FloatArgumentType arg)
        {
            return new Template(arg.getMinimum(), arg.getMaximum());
        }

        final class Template implements ArgumentTypeInfo.Template<FloatArgumentType>
        {
            final float min, max;
            Template(float min, float max) { this.min = min; this.max = max; }
            @Override public FloatArgumentType instantiate(Commands.CommandBuildContext ctx) { return FloatArgumentType.floatArg(min, max); }
            @Override public ArgumentTypeInfo<FloatArgumentType, ?> type() { return FloatInfo.this; }
        }
    }

    private static final class DoubleInfo implements ArgumentTypeInfo<DoubleArgumentType, DoubleInfo.Template>
    {
        @Override
        public void serializeToNetwork(Template template, PacketBuffer buf)
        {
            boolean hasMin = template.min != -Double.MAX_VALUE;
            boolean hasMax = template.max != Double.MAX_VALUE;
            buf.writeByte(createNumberFlags(hasMin, hasMax));
            if (hasMin) buf.writeDouble(template.min);
            if (hasMax) buf.writeDouble(template.max);
        }

        @Override
        public Template deserializeFromNetwork(PacketBuffer buf)
        {
            byte flags = buf.readByte();
            double min = (flags & 1) != 0 ? buf.readDouble() : -Double.MAX_VALUE;
            double max = (flags & 2) != 0 ? buf.readDouble() : Double.MAX_VALUE;
            return new Template(min, max);
        }

        @Override
        public Template unpack(DoubleArgumentType arg)
        {
            return new Template(arg.getMinimum(), arg.getMaximum());
        }

        final class Template implements ArgumentTypeInfo.Template<DoubleArgumentType>
        {
            final double min, max;
            Template(double min, double max) { this.min = min; this.max = max; }
            @Override public DoubleArgumentType instantiate(Commands.CommandBuildContext ctx) { return DoubleArgumentType.doubleArg(min, max); }
            @Override public ArgumentTypeInfo<DoubleArgumentType, ?> type() { return DoubleInfo.this; }
        }
    }

    private static final class IntegerInfo implements ArgumentTypeInfo<IntegerArgumentType, IntegerInfo.Template>
    {
        @Override
        public void serializeToNetwork(Template template, PacketBuffer buf)
        {
            boolean hasMin = template.min != Integer.MIN_VALUE;
            boolean hasMax = template.max != Integer.MAX_VALUE;
            buf.writeByte(createNumberFlags(hasMin, hasMax));
            if (hasMin) buf.writeInt(template.min);
            if (hasMax) buf.writeInt(template.max);
        }

        @Override
        public Template deserializeFromNetwork(PacketBuffer buf)
        {
            byte flags = buf.readByte();
            int min = (flags & 1) != 0 ? buf.readInt() : Integer.MIN_VALUE;
            int max = (flags & 2) != 0 ? buf.readInt() : Integer.MAX_VALUE;
            return new Template(min, max);
        }

        @Override
        public Template unpack(IntegerArgumentType arg)
        {
            return new Template(arg.getMinimum(), arg.getMaximum());
        }

        final class Template implements ArgumentTypeInfo.Template<IntegerArgumentType>
        {
            final int min, max;
            Template(int min, int max) { this.min = min; this.max = max; }
            @Override public IntegerArgumentType instantiate(Commands.CommandBuildContext ctx) { return IntegerArgumentType.integer(min, max); }
            @Override public ArgumentTypeInfo<IntegerArgumentType, ?> type() { return IntegerInfo.this; }
        }
    }

    private static final class LongInfo implements ArgumentTypeInfo<LongArgumentType, LongInfo.Template>
    {
        @Override
        public void serializeToNetwork(Template template, PacketBuffer buf)
        {
            boolean hasMin = template.min != Long.MIN_VALUE;
            boolean hasMax = template.max != Long.MAX_VALUE;
            buf.writeByte(createNumberFlags(hasMin, hasMax));
            if (hasMin) buf.writeLong(template.min);
            if (hasMax) buf.writeLong(template.max);
        }

        @Override
        public Template deserializeFromNetwork(PacketBuffer buf)
        {
            byte flags = buf.readByte();
            long min = (flags & 1) != 0 ? buf.readLong() : Long.MIN_VALUE;
            long max = (flags & 2) != 0 ? buf.readLong() : Long.MAX_VALUE;
            return new Template(min, max);
        }

        @Override
        public Template unpack(LongArgumentType arg)
        {
            return new Template(arg.getMinimum(), arg.getMaximum());
        }

        final class Template implements ArgumentTypeInfo.Template<LongArgumentType>
        {
            final long min, max;
            Template(long min, long max) { this.min = min; this.max = max; }
            @Override public LongArgumentType instantiate(Commands.CommandBuildContext ctx) { return LongArgumentType.longArg(min, max); }
            @Override public ArgumentTypeInfo<LongArgumentType, ?> type() { return LongInfo.this; }
        }
    }

    private static final class StringInfo implements ArgumentTypeInfo<StringArgumentType, StringInfo.Template>
    {
        @Override
        public void serializeToNetwork(Template template, PacketBuffer buf)
        {
            buf.writeVarInt(template.type.ordinal());
        }

        @Override
        public Template deserializeFromNetwork(PacketBuffer buf)
        {
            int ord = buf.readVarInt();
            StringArgumentType.StringType[] values = StringArgumentType.StringType.values();
            StringArgumentType.StringType st = (ord >= 0 && ord < values.length) ? values[ord] : StringArgumentType.StringType.SINGLE_WORD;
            return new Template(st);
        }

        @Override
        public Template unpack(StringArgumentType arg)
        {
            return new Template(arg.getType());
        }

        final class Template implements ArgumentTypeInfo.Template<StringArgumentType>
        {
            final StringArgumentType.StringType type;
            Template(StringArgumentType.StringType type) { this.type = type; }
            @Override
            public StringArgumentType instantiate(Commands.CommandBuildContext ctx)
            {
                return switch (this.type)
                {
                    case SINGLE_WORD -> StringArgumentType.word();
                    case QUOTABLE_PHRASE -> StringArgumentType.string();
                    case GREEDY_PHRASE -> StringArgumentType.greedyString();
                };
            }
            @Override public ArgumentTypeInfo<StringArgumentType, ?> type() { return StringInfo.this; }
        }
    }
}
