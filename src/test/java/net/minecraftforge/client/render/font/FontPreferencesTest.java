package net.minecraftforge.client.render.font;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FontPreferencesTest {
    @TempDir Path directory;

    @Test void missingFileUsesDefaults() throws IOException {
        assertTrue(FontPreferences.load(directory.resolve("missing.properties")).isEmpty());
    }

    @Test void unreadableFileUsesDefaults() throws IOException {
        assertTrue(FontPreferences.load(directory).isEmpty());
    }

    @Test void malformedEscapeDiscardsPartialSelectionsAndPreservesFile() throws IOException {
        Path file = directory.resolve("fonts.properties");
        String contents = "default=test:first\nenchanting=\\uZZZZ\n";
        Files.writeString(file, contents);

        assertTrue(FontPreferences.load(file).isEmpty());
        assertEquals(contents, Files.readString(file));
    }

    @Test void validSelectionsStillLoadAfterMalformedFileIsCorrected() throws IOException {
        Path file = directory.resolve("fonts.properties");
        Files.writeString(file, "default=\\uZZZZ\n");
        assertTrue(FontPreferences.load(file).isEmpty());

        var choices = Map.of(FontRole.DEFAULT, new ResourceLocation("test", "first"),
                FontRole.ENCHANTING, new ResourceLocation("test", "second"));
        FontPreferences.save(file, choices);

        assertEquals(choices, FontPreferences.load(file));
    }
}
