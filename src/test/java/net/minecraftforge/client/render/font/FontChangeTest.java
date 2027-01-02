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

    @Test void defaultsAreStableAndExplicitUnchangedSelectionPersists() throws IOException {
        var a = new FontRenderers.Candidate(first, 10);
        var b = new FontRenderers.Candidate(second, 10);
        assertEquals(a, FontRenderers.Candidate.preferred(b, a));
        assertEquals(a, FontRenderers.Candidate.preferred(a, b));
        assertEquals(b, FontRenderers.Candidate.preferred(new FontRenderers.Candidate(first, 1), b));
        Path file = directory.resolve("fonts.properties");
        var active = new EnumMap<FontRole, ResourceLocation>(FontRole.class);
        active.put(FontRole.DEFAULT, first);
        FontChange.apply(Map.of(FontRole.DEFAULT, first), active, saved, file,
                (role, id) -> id, (role, id) -> fail(), unused -> fail());
        assertEquals(active, FontPreferences.load(file));
    }

    @Test void failedSecondCandidateReleasesFirstAndKeepsSavedChoices() throws IOException {
        Path file = directory.resolve("fonts.properties");
        saved.put(FontRole.DEFAULT, first);
        FontPreferences.save(file, saved);
        var changes = new EnumMap<FontRole, ResourceLocation>(FontRole.class);
        changes.put(FontRole.DEFAULT, second);
        changes.put(FontRole.ENCHANTING, second);
        var closed = new ArrayList<ResourceLocation>();
        assertThrows(IllegalStateException.class, () -> FontChange.apply(changes, new EnumMap<>(saved), saved, file, (role, id) -> {
            if (role == FontRole.ENCHANTING) throw new IllegalStateException("missing glyph atlas");
            return id;
        }, (role, font) -> fail("Unprepared change was published"), closed::add));
        assertEquals(Map.of(FontRole.DEFAULT, first), saved);
        assertEquals(saved, FontPreferences.load(file));
        assertEquals(List.of(second), closed);
    }

    @Test void failedSaveReleasesEveryCandidate() throws IOException {
        Path obstruction = Files.createFile(directory.resolve("not-a-directory"));
        var closed = new ArrayList<ResourceLocation>();
        var installed = new EnumMap<FontRole, ResourceLocation>(FontRole.class);
        installed.put(FontRole.DEFAULT, second);
        var active = new EnumMap<>(installed);
        assertThrows(IOException.class, () -> FontChange.apply(Map.of(FontRole.DEFAULT, first), active, saved,
                obstruction.resolve("fonts.properties"), (role, id) -> id, installed::put, closed::add));
        assertEquals(List.of(first), closed);
        assertEquals(Map.of(FontRole.DEFAULT, second), installed);
        assertEquals(installed, active);
        assertTrue(saved.isEmpty());
    }

    @Test void changingOneRolePreservesUnavailableIdForOtherRole() throws IOException {
        saved.put(FontRole.ENCHANTING, first);
        Path file = directory.resolve("fonts.properties");
        var installed = new EnumMap<FontRole, ResourceLocation>(FontRole.class);
        installed.put(FontRole.DEFAULT, first);
        var released = new ArrayList<ResourceLocation>();
        var active = new EnumMap<>(installed);
        var next = FontChange.apply(Map.of(FontRole.DEFAULT, second), active, saved, file,
                (role, id) -> id, installed::put, retired -> {
                    assertEquals(second, active.get(FontRole.DEFAULT));
                    released.add(retired);
                });
        assertEquals(Map.of(FontRole.DEFAULT, second), next);
        assertEquals(next, installed);
        assertEquals(List.of(first), released);
        assertEquals(Map.of(FontRole.ENCHANTING, first, FontRole.DEFAULT, second), FontPreferences.load(file));
        assertTrue(FontChange.apply(next, next, saved, file,
                (role, id) -> fail("Unchanged font was recreated"),
                (role, font) -> fail("Unchanged font was replaced"), unused -> fail()).isEmpty());
    }

    @Test void failedSecondSwapRestoresFirstAndReleasesCandidates() throws IOException {
        Path file = directory.resolve("fonts.properties");
        saved.put(FontRole.DEFAULT, first);
        saved.put(FontRole.ENCHANTING, first);
        FontPreferences.save(file, saved);
        var installed = new EnumMap<>(saved);
        var changes = Map.of(FontRole.DEFAULT, second, FontRole.ENCHANTING, second);
        var closed = new ArrayList<ResourceLocation>();

        var active = new EnumMap<>(saved);
        assertThrows(IllegalStateException.class, () -> FontChange.apply(changes, active, saved, file,
                (role, id) -> id, (role, font) -> {
                    if (role == FontRole.ENCHANTING) throw new IllegalStateException("swap failed");
                    return installed.put(role, font);
                }, closed::add));

        assertEquals(saved, installed);
        assertEquals(saved, active);
        assertEquals(saved, FontPreferences.load(file));
        assertEquals(List.of(second, second), closed);
    }
}
