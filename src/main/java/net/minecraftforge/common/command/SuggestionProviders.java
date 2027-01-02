package net.minecraftforge.common.command;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.entity.EntityList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of named, network-synchronizable {@link SuggestionProvider}s,
 * mirroring modern Minecraft/NeoForge's {@code SuggestionProviders}.
 */
public final class SuggestionProviders
{
    private static final Map<ResourceLocation, SuggestionProvider<ISuggestionProvider>> PROVIDERS_BY_NAME = new ConcurrentHashMap<>();
    private static final Map<SuggestionProvider<?>, ResourceLocation> NAMES_BY_PROVIDER = new ConcurrentHashMap<>();

    public static final ResourceLocation DEFAULT_NAME = new ResourceLocation("minecraft", "ask_server");

    /** Delegates suggestion generation to the server via custom suggestion packet. */
    public static final SuggestionProvider<ISuggestionProvider> ASK_SERVER = register(
            DEFAULT_NAME,
            (ctx, builder) -> ctx.getSource().customSuggestion(
                    ctx, builder.getStart() + builder.getRemaining().length())
    );

    public static final SuggestionProvider<ISuggestionProvider> ALL_RECIPES = register(
            new ResourceLocation("minecraft", "all_recipes"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(ctx.getSource().getRecipeNames(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> AVAILABLE_SOUNDS = register(
            new ResourceLocation("minecraft", "available_sounds"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(ctx.getSource().getSoundResourceLocations(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> SUMMONABLE_ENTITIES = register(
            new ResourceLocation("minecraft", "summonable_entities"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(EntityList.getEntityNameList(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> ITEMS = register(
            new ResourceLocation("outlands", "items"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(ForgeRegistries.ITEMS.getKeys(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> BLOCKS = register(
            new ResourceLocation("outlands", "blocks"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(ForgeRegistries.BLOCKS.getKeys(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> POTIONS = register(
            new ResourceLocation("outlands", "potions"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(ForgeRegistries.POTIONS.getKeys(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> ENCHANTMENTS = register(
            new ResourceLocation("outlands", "enchantments"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(ForgeRegistries.ENCHANTMENTS.getKeys(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> BIOMES = register(
            new ResourceLocation("outlands", "biomes"),
            (ctx, builder) -> ISuggestionProvider.suggestResource(ForgeRegistries.BIOMES.getKeys(), builder)
    );

    public static final SuggestionProvider<ISuggestionProvider> BOOLEANS = register(
            new ResourceLocation("outlands", "booleans"),
            (ctx, builder) -> ISuggestionProvider.suggest(new String[] {"true", "false"}, builder)
    );

    private SuggestionProviders() {}

    public static SuggestionProvider<ISuggestionProvider> register(
            ResourceLocation id,
            SuggestionProvider<ISuggestionProvider> provider
    )
    {
        Wrapper wrapper = new Wrapper(id, provider);
        PROVIDERS_BY_NAME.put(id, wrapper);
        NAMES_BY_PROVIDER.put(wrapper, id);
        return wrapper;
    }

    public static SuggestionProvider<ISuggestionProvider> getProvider(ResourceLocation id)
    {
        return PROVIDERS_BY_NAME.getOrDefault(id, ASK_SERVER);
    }

    public static ResourceLocation getName(SuggestionProvider<?> provider)
    {
        if (provider instanceof Wrapper w)
        {
            return w.id;
        }
        return NAMES_BY_PROVIDER.getOrDefault(provider, DEFAULT_NAME);
    }

    @SuppressWarnings("unchecked")
    public static <S extends ISuggestionProvider> SuggestionProvider<S> safelySwap(SuggestionProvider<ISuggestionProvider> provider)
    {
        return (SuggestionProvider<S>) provider;
    }

    public static final class Wrapper implements SuggestionProvider<ISuggestionProvider>
    {
        private final ResourceLocation id;
        private final SuggestionProvider<ISuggestionProvider> delegate;

        Wrapper(ResourceLocation id, SuggestionProvider<ISuggestionProvider> delegate)
        {
            this.id = id;
            this.delegate = delegate;
        }

        public ResourceLocation getId()
        {
            return this.id;
        }

        @Override
        public CompletableFuture<Suggestions> getSuggestions(CommandContext<ISuggestionProvider> context, SuggestionsBuilder builder)
                throws CommandSyntaxException
        {
            return this.delegate.getSuggestions(context, builder);
        }
    }
}
