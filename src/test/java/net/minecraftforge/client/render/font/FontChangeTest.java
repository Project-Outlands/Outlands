package net.minecraftforge.client.render.font;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Map;
import java.util.List;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FontChangeTest {
    @TempDir Path directory;
    private final ResourceLocation first = new ResourceLocation("test", "first");
    private final ResourceLocation second = new ResourceLocation("test", "second");
    private final EnumMap<FontRole, ResourceLocation> saved = new EnumMap<>(FontRole.class);

    @Test void failedSecondCandidateReleasesFirstAndKeepsSavedChoices() throws IOException {
        Path file = directory.resolve("fonts.properties");
        saved.put(FontRole.DEFAULT, first);
        FontPreferences.save(file, saved);
        var changes = new EnumMap<FontRole, ResourceLocation>(FontRole.class);
        changes.put(FontRole.DEFAULT, second);
        changes.put(FontRole.ENCHANTING, second);
        var closed = new ArrayList<ResourceLocation>();
        assertThrows(IllegalStateException.class, () -> FontChange.prepare(changes, Map.copyOf(saved), saved, file, (role, id) -> {
            if (role == FontRole.ENCHANTING) throw new IllegalStateException("missing glyph atlas");
            return id;
        }, closed::add));
        assertEquals(Map.of(FontRole.DEFAULT, first), saved);
        assertEquals(saved, FontPreferences.load(file));
        assertEquals(List.of(second), closed);
    }

    @Test void failedSaveReleasesEveryCandidate() throws IOException {
        Path obstruction = Files.createFile(directory.resolve("not-a-directory"));
        var closed = new ArrayList<ResourceLocation>();
        assertThrows(IOException.class, () -> FontChange.prepare(Map.of(FontRole.DEFAULT, first), Map.of(), saved,
                obstruction.resolve("fonts.properties"), (role, id) -> id, closed::add));
        assertEquals(List.of(first), closed);
        assertTrue(saved.isEmpty());
    }

    @Test void changingOneRolePreservesUnavailableIdForOtherRole() throws IOException {
        saved.put(FontRole.ENCHANTING, first);
        Path file = directory.resolve("fonts.properties");
        var next = FontChange.prepare(Map.of(FontRole.DEFAULT, second), Map.of(), saved, file,
                (role, id) -> id, unused -> fail("Published candidate was released"));
        assertEquals(Map.of(FontRole.DEFAULT, second), next);
        assertEquals(Map.of(FontRole.ENCHANTING, first, FontRole.DEFAULT, second), FontPreferences.load(file));
        assertTrue(FontChange.prepare(next, next, saved, file,
                (role, id) -> fail("Unchanged font was recreated"), unused -> fail()).isEmpty());
    }
}
