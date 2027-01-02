package net.minecraftforge.common.command;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.Message;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.common.ForgeEarlyConfig;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Shared read-only view of command completion context available on both server
 * ({@link CommandSource}) and client (synced command trees).
 * Mirrors modern Minecraft/NeoForge's {@code SharedSuggestionProvider}.
 */
public interface ISuggestionProvider
{
    Collection<String> getOnlinePlayerNames();

    default Collection<String> getSelectedEntities()
    {
        return Collections.emptyList();
    }

    /**
     * Returns the block position currently targeted by the player's crosshair (or command block position), if any.
     */
    @Nullable
    default BlockPos getTargetedBlockPos()
    {
        return null;
    }

    Collection<String> getAllTeams();

    Collection<ResourceLocation> getSoundResourceLocations();

    Collection<ResourceLocation> getRecipeNames();

    Collection<Integer> getDimensionIds();

    boolean hasPermission(int level);

    /**
     * Requests dynamic suggestions from the authoritative side (used for {@code ASK_SERVER} nodes).
     */
    CompletableFuture<Suggestions> customSuggestion(CommandContext<?> context);

    default CompletableFuture<Suggestions> customSuggestion(CommandContext<?> context, int cursor)
    {
        return customSuggestion(context);
    }

    // ---- Zsh-inspired smart matching & suggestion helpers ----

    /**
     * Checks whether {@code candidate} matches {@code remaining} using:
     * prefix match, path-after-colon prefix, substring match, or ordered subsequence match (fzf/zsh style).
     */
    static boolean matchesSmart(String remaining, String candidate)
    {
        return matchScore(remaining, candidate) >= 0;
    }

    /**
     * Computes a match rank for sorting (lower is better, -1 means no match):
     * <ul>
     *   <li>0: exact prefix match</li>
     *   <li>1: namespace path prefix (e.g. {@code diam} -> {@code minecraft:diamond_sword})</li>
     *   <li>2: word-boundary / underscore segment prefix (e.g. {@code sword} -> {@code minecraft:diamond_sword})</li>
     *   <li>3: contiguous substring match</li>
     *   <li>4: ordered subsequence match (e.g. {@code dsw} -> {@code minecraft:diamond_sword})</li>
     * </ul>
     */
    static int matchScore(String remaining, String candidate)
    {
        if (remaining == null || remaining.isEmpty())
        {
            return 0;
        }
        String query = remaining.toLowerCase(Locale.ROOT);
        String target = candidate.toLowerCase(Locale.ROOT);
        if (target.startsWith(query))
        {
            return 0;
        }
        int colon = target.indexOf(':');
        if (colon >= 0 && target.startsWith(query, colon + 1))
        {
            return 1;
        }
        if (!ForgeEarlyConfig.commandFuzzyMatching)
        {
            return -1;
        }
        int idx = target.indexOf(query);
        if (idx >= 0)
        {
            char prev = target.charAt(idx - 1);
            if (prev == '_' || prev == '-' || prev == '.' || prev == '/')
            {
                return 2;
            }
            return 3;
        }
        // Ordered subsequence match for quick zsh/fzf-style abbreviations (only when query >= 2 chars)
        if (query.length() >= 2)
        {
            int searchFrom = colon >= 0 && query.indexOf(':') < 0 ? colon + 1 : 0;
            int qi = 0;
            for (int ti = searchFrom; ti < target.length() && qi < query.length(); ti++)
            {
                if (target.charAt(ti) == query.charAt(qi))
                {
                    qi++;
                }
            }
            if (qi == query.length())
            {
                return 4;
            }
        }
        return -1;
    }

    static CompletableFuture<Suggestions> suggest(Iterable<String> candidates, SuggestionsBuilder builder)
    {
        String remaining = builder.getRemainingLowerCase();
        for (String candidate : candidates)
        {
            if (matchesSmart(remaining, candidate))
            {
                builder.suggest(candidate);
            }
        }
        return builder.buildFuture();
    }

    static CompletableFuture<Suggestions> suggest(String[] candidates, SuggestionsBuilder builder)
    {
        String remaining = builder.getRemainingLowerCase();
        for (String candidate : candidates)
        {
            if (matchesSmart(remaining, candidate))
            {
                builder.suggest(candidate);
            }
        }
        return builder.buildFuture();
    }

    static CompletableFuture<Suggestions> suggest(Stream<String> candidates, SuggestionsBuilder builder)
    {
        String remaining = builder.getRemainingLowerCase();
        candidates.filter(c -> matchesSmart(remaining, c)).forEach(builder::suggest);
        return builder.buildFuture();
    }

    static <T> void filterResources(Iterable<T> resources, String remaining, Function<T, ResourceLocation> idExtractor, Consumer<T> consumer)
    {
        boolean hasColon = remaining.indexOf(':') > -1;
        String lower = remaining.toLowerCase(Locale.ROOT);
        for (T resource : resources)
        {
            ResourceLocation id = idExtractor.apply(resource);
            if (id == null)
            {
                continue;
            }
            if (hasColon)
            {
                if (matchesSmart(lower, id.toString()))
                {
                    consumer.accept(resource);
                }
            }
            else if (matchesSmart(lower, id.getNamespace()) || matchesSmart(lower, id.getPath()))
            {
                consumer.accept(resource);
            }
        }
    }

    static CompletableFuture<Suggestions> suggestResource(Iterable<ResourceLocation> resources, SuggestionsBuilder builder)
    {
        String remaining = builder.getRemainingLowerCase();
        List<ResourceLocation> matched = new ArrayList<>();
        filterResources(resources, remaining, Function.identity(), matched::add);

        if (ForgeEarlyConfig.commandSegmentFolding && matched.size() > 12)
        {
            if (tryEmitFoldedSegments(matched, remaining, builder))
            {
                return builder.buildFuture();
            }
        }
        for (ResourceLocation id : matched)
        {
            builder.suggest(id.toString());
        }
        return builder.buildFuture();
    }

    /**
     * Folds hierarchical resource IDs (containing {@code '/'} or {@code '.'} segments) one level
     * at a time when many entries share common path prefixes (Zsh path completion style).
     * Returns {@code true} if folding reduced the suggestion count and emitted folded entries.
     */
    static boolean tryEmitFoldedSegments(List<ResourceLocation> matched, String remainingLower, SuggestionsBuilder builder)
    {
        Map<String, Integer> groupCounts = new LinkedHashMap<>();
        List<String> leaves = new ArrayList<>();

        for (ResourceLocation id : matched)
        {
            String full = id.toString();
            String fullLower = full.toLowerCase(Locale.ROOT);
            int colon = fullLower.indexOf(':');
            int scanFrom;
            if (!remainingLower.isEmpty() && fullLower.startsWith(remainingLower))
            {
                scanFrom = Math.max(remainingLower.length(), colon + 1);
            }
            else if (!remainingLower.isEmpty() && remainingLower.indexOf(':') < 0 && fullLower.startsWith(remainingLower, colon + 1))
            {
                scanFrom = colon + 1 + remainingLower.length();
            }
            else
            {
                scanFrom = colon + 1;
            }

            int nextSlash = full.indexOf('/', scanFrom);
            int nextDot = full.indexOf('.', scanFrom);
            int splitAt = -1;
            if (nextSlash >= 0 && nextDot >= 0)
            {
                splitAt = Math.min(nextSlash, nextDot);
            }
            else if (nextSlash >= 0)
            {
                splitAt = nextSlash;
            }
            else if (nextDot >= 0)
            {
                splitAt = nextDot;
            }

            if (splitAt >= 0 && splitAt + 1 < full.length())
            {
                String segment = full.substring(0, splitAt + 1);
                groupCounts.merge(segment, 1, Integer::sum);
            }
            else
            {
                leaves.add(full);
            }
        }

        // Only fold if it actually groups entries into fewer rows
        if (groupCounts.isEmpty() || (groupCounts.size() + leaves.size()) >= matched.size())
        {
            return false;
        }
        for (Map.Entry<String, Integer> entry : groupCounts.entrySet())
        {
            int count = entry.getValue();
            builder.suggest(entry.getKey(), new LiteralMessage(count + " entries"));
        }
        for (String leaf : leaves)
        {
            builder.suggest(leaf);
        }
        return true;
    }

    static <T> CompletableFuture<Suggestions> suggestResource(
            Iterable<T> resources,
            SuggestionsBuilder builder,
            Function<T, ResourceLocation> idExtractor,
            @Nullable Function<T, Message> tooltipExtractor
    )
    {
        String remaining = builder.getRemainingLowerCase();
        filterResources(resources, remaining, idExtractor, resource -> {
            ResourceLocation id = idExtractor.apply(resource);
            Message tooltip = tooltipExtractor != null ? tooltipExtractor.apply(resource) : null;
            if (tooltip != null)
            {
                builder.suggest(id.toString(), tooltip);
            }
            else
            {
                builder.suggest(id.toString());
            }
        });
        return builder.buildFuture();
    }
}
