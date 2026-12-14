package net.minecraftforge.client;

import java.util.function.Supplier;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraftforge.oredict.OreDictionary;

/**
 * The advanced tooltip lines that cost something to produce, kept per item.
 *
 * <p>Burn time and ore dictionary names are asked for every time the advanced tooltip is drawn - which is every frame
 * while something is hovered - and neither is cheap: the burn time posts {@code FurnaceFuelBurnTimeEvent} and, when no
 * mod answers, walks the whole smelting list comparing item stacks. A stack with NBT is not cached, because a mod is
 * allowed to answer differently for every stack, and the whole cache is dropped when the registries are remapped.
 */
public final class AdvancedTooltipCache {

    private static final int[] NO_ORE_IDS = new int[0];

    /** What a burn time that was never asked for reads as; one that happens to be this is simply asked for again. */
    private static final int NO_BURN_TIME = Integer.MIN_VALUE;

    private static final Long2IntOpenHashMap BURN_TIMES = new Long2IntOpenHashMap();
    private static final Long2ObjectOpenHashMap<int[]> ORE_IDS = new Long2ObjectOpenHashMap<>();

    static {
        BURN_TIMES.defaultReturnValue(NO_BURN_TIME);
    }

    private AdvancedTooltipCache() {
    }

    /** The burn time of {@code stack} in ticks, or 0 when it is not fuel. */
    public static int burnTime(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }

        // A stack with NBT can be answered differently by a mod for every stack, so it is never what the cache holds.
        if (stack.hasTagCompound()) {
            return TileEntityFurnace.getItemBurnTime(stack);
        }

        long key = key(stack);
        int known = BURN_TIMES.get(key);

        if (known != NO_BURN_TIME) {
            return known;
        }

        int computed = TileEntityFurnace.getItemBurnTime(stack);
        BURN_TIMES.put(key, computed);
        return computed;
    }

    /** The ore dictionary ids {@code stack} is registered under. */
    public static int[] oreIds(ItemStack stack) {
        return memo(ORE_IDS, stack, () -> OreDictionary.getOreIDs(stack), NO_ORE_IDS);
    }

    /** Drops everything: the answers depend on the ore dictionary and on the recipes, both of which move. */
    public static void invalidate() {
        BURN_TIMES.clear();
        ORE_IDS.clear();
    }

    private static <T> T memo(Long2ObjectMap<T> cache, ItemStack stack, Supplier<T> compute, T fallback) {
        if (stack.isEmpty()) {
            return fallback;
        }

        // A stack with NBT can be answered differently by a mod for every stack, so it is never what the cache holds.
        boolean cacheable = !stack.hasTagCompound();
        return memo(cache, key(stack), cacheable, compute);
    }

    static <T> T memo(Long2ObjectMap<T> cache, long key, boolean cacheable, Supplier<T> compute) {
        if (!cacheable) {
            return compute.get();
        }

        T known = cache.get(key);

        if (known != null) {
            return known;
        }

        T computed = compute.get();
        cache.put(key, computed);
        return computed;
    }

    private static long key(ItemStack stack) {
        return ((long) net.minecraft.item.Item.getIdFromItem(stack.getItem()) << 16) | (stack.getMetadata() & 0xFFFF);
    }
}
