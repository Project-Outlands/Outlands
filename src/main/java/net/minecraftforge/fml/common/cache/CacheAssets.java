package net.minecraftforge.fml.common.cache;

import java.util.function.Predicate;

/**
 * Which entries of a jar feed the asset caches.
 *
 * <p>A jar's cache key covers what the caches actually read from it: the model and blockstate
 * definitions (and OBJ models, which are models too) and nothing else. Textures are deliberately
 * left out - a baked model stores sprite <em>names</em>, so a texture changing in one jar cannot
 * make another jar's baked geometry stale, and the atlas has its own composite key.
 */
public final class CacheAssets {

    /** The entries a jar's asset fingerprint folds. */
    public static final Predicate<String> ENTRIES = name ->
        name.startsWith("assets/")
            && ((name.endsWith(".json") && (name.contains("/models/") || name.contains("/blockstates/")))
                || (name.endsWith(".obj") && name.contains("/models/")));

    private CacheAssets() {
    }
}
