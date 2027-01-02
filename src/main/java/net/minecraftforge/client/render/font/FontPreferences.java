package net.minecraftforge.client.render.font;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import net.minecraft.util.ResourceLocation;

final class FontPreferences {
    private FontPreferences() {}

    static Map<FontRole, ResourceLocation> load(Path file) {
        Properties values = new Properties();
        try (var in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            values.load(in);
        } catch (NoSuchFileException absent) {
            return Map.of();
        } catch (IOException | IllegalArgumentException failure) {
            FontRenderers.LOG.warn("Cannot read font selections from {}; using defaults", file, failure);
            return Map.of();
        }
        var result = new EnumMap<FontRole, ResourceLocation>(FontRole.class);
        for (FontRole role : FontRole.values()) {
            String value = values.getProperty(role.name().toLowerCase(Locale.ROOT));
            if (value != null) result.put(role, new ResourceLocation(value));
        }
        return result;
    }

    static void save(Path file, Map<FontRole, ResourceLocation> selected) throws IOException {
        var values = new Properties();
        selected.forEach((role, id) -> values.setProperty(role.name().toLowerCase(Locale.ROOT), id.toString()));
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "fonts-", ".tmp");
        try {
            try (var out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                values.store(out, null);
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
