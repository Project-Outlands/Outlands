package net.minecraftforge.client.render.font;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import net.minecraft.util.ResourceLocation;

final class FontChange {
    private FontChange() {}

    static <T> EnumMap<FontRole, T> apply(Map<FontRole, ResourceLocation> choices,
            EnumMap<FontRole, ResourceLocation> active, EnumMap<FontRole, ResourceLocation> saved,
            Path file, BiFunction<FontRole, ResourceLocation, T> create,
            BiFunction<FontRole, T, T> replace, Consumer<T> release) throws IOException {
        var staged = new EnumMap<FontRole, T>(FontRole.class);
        var previous = new EnumMap<FontRole, T>(FontRole.class);
        var next = new EnumMap<>(saved);
        try {
            for (var choice : choices.entrySet()) {
                FontRole role = choice.getKey();
                ResourceLocation id = choice.getValue();
                if (!id.equals(active.get(role))) staged.put(role, create.apply(role, id));
                if (!id.equals(active.get(role)) || saved.containsKey(role)) next.put(role, id);
            }
            staged.forEach((role, font) -> previous.put(role, replace.apply(role, font)));
            if (!next.equals(saved)) FontPreferences.save(file, next);
        } catch (IOException | RuntimeException | Error failure) {
            for (var entry : previous.entrySet()) {
                try {
                    replace.apply(entry.getKey(), entry.getValue());
                } catch (RuntimeException | Error rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                    staged.remove(entry.getKey());
                    FontRenderers.LOG.error("Could not restore {} font after failed selection", entry.getKey(), rollbackFailure);
                }
            }
            staged.values().forEach(release);
            throw failure;
        }
        saved.putAll(next);
        active.putAll(choices);
        previous.values().forEach(release);
        return staged;
    }
}
