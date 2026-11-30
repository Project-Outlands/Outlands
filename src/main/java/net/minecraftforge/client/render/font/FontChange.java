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

    static <T> EnumMap<FontRole, T> prepare(Map<FontRole, ResourceLocation> choices,
            Map<FontRole, ResourceLocation> active, EnumMap<FontRole, ResourceLocation> saved,
            Path file, BiFunction<FontRole, ResourceLocation, T> create, Consumer<T> release) throws IOException {
        var staged = new EnumMap<FontRole, T>(FontRole.class);
        var next = new EnumMap<>(saved);
        try {
            for (var choice : choices.entrySet()) {
                FontRole role = choice.getKey();
                ResourceLocation id = choice.getValue();
                if (!id.equals(active.get(role))) staged.put(role, create.apply(role, id));
                if (!id.equals(active.get(role)) || saved.containsKey(role)) next.put(role, id);
            }
            if (!next.equals(saved)) FontPreferences.save(file, next);
        } catch (IOException | RuntimeException | Error failure) {
            staged.values().forEach(release);
            throw failure;
        }
        saved.putAll(next);
        return staged;
    }
}
