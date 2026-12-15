package net.minecraftforge.common;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the classic {@link Configuration} based early settings: every key follows the naming and metadata
 * convention, an unreadable value falls back, and a save/reload keeps values intact.
 */
class ForgeEarlyConfigTest {

    @AfterEach
    void reset() {
        ForgeConfig.reset();
        ForgeEarlyConfig.resetForTesting();
    }

    private static Path configDir(Path root) throws IOException {
        Path dir = root.resolve("config");
        Files.createDirectories(dir);
        return dir;
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private static Property prop(Configuration cfg, String category, String key) {
        assertTrue(cfg.hasCategory(category), "no category " + category + " in " + cfg.getCategoryNames());
        Property p = cfg.getCategory(category).get(key);
        assertNotNull(p, "no property " + category + "." + key);
        return p;
    }

    @Test
    void everyEarlyKeyIsCamelCaseAndCarriesItsCommentAndLanguageKey(@TempDir Path root) throws IOException {
        Path dir = configDir(root);
        ForgeEarlyConfig.loadEarly(dir.toFile());

        Configuration cfg = ForgeConfig.get(dir.toFile());
        int checked = 0;
        for (String category : cfg.getCategoryNames()) {
            if (!"early".equals(category) && !category.startsWith("early.") && !"debug".equals(category)) {
                continue;
            }
            for (Property property : cfg.getCategory(category).values()) {
                String key = category + "." + property.getName();
                assertTrue(property.getName().matches("[a-z][a-zA-Z0-9]*"), "the key is camelCase: " + key);
                assertNotNull(property.getComment(), "the key has a comment: " + key);
                assertFalse(property.getComment().isBlank(), "the comment is not blank: " + key);
                assertEquals("forge.configgui." + category + "." + property.getName(), property.getLanguageKey(), key);
                checked++;
            }
        }
        assertTrue(checked > 0, "the early settings have keys");
    }

    @Test
    void savingAndReloadingKeepsValues(@TempDir Path root) throws IOException {
        Path dir = configDir(root);
        ForgeEarlyConfig.loadEarly(dir.toFile());

        Configuration cfg = ForgeConfig.get(dir.toFile());
        prop(cfg, "early", "openglVersionMajor").setValue("3");
        prop(cfg, "early", "commandCompletion").setValue("true");
        ForgeEarlyConfig.sync(cfg, true);

        assertEquals(3, ForgeEarlyConfig.openglVersionMajor);
        assertTrue(ForgeEarlyConfig.commandCompletion);

        String text = Files.readString(cfg.getConfigFile().toPath());
        assertTrue(text.contains("early {"), text);
        assertTrue(text.contains("I:openglVersionMajor=3"), text);
        assertTrue(text.contains("B:commandCompletion=true"), text);

        ForgeConfig.reset();
        Configuration reread = new Configuration(cfg.getConfigFile());
        reread.load();
        assertEquals(3, prop(reread, "early", "openglVersionMajor").getInt());
        assertTrue(prop(reread, "early", "commandCompletion").getBoolean());
    }

    @Test
    void frameDumpOnScreenshotDefaultsOffAndCanBeEnabled(@TempDir Path root) throws IOException {
        Path dir = configDir(root);
        ForgeEarlyConfig.loadEarly(dir.toFile());
        assertFalse(ForgeEarlyConfig.frameDumpOnScreenshot);

        Configuration cfg = ForgeConfig.get(dir.toFile());
        prop(cfg, "debug", "frameDumpOnScreenshot").setValue("true");
        ForgeEarlyConfig.sync(cfg, true);

        assertTrue(ForgeEarlyConfig.frameDumpOnScreenshot);
        assertTrue(Files.readString(cfg.getConfigFile().toPath()).contains("B:frameDumpOnScreenshot=true"));
    }

    @Test
    void invalidScanDepthFallsBackToFlat(@TempDir Path root) throws IOException {
        Path dir = configDir(root);
        write(dir.resolve("forge.cfg"), "early {\n    S:modScanDepth=NONSENSE\n}\n");

        ForgeEarlyConfig.loadEarly(dir.toFile());

        assertEquals(ForgeEarlyConfig.ModScanDepth.FLAT, ForgeEarlyConfig.modScanDepth);
        assertEquals("FLAT", prop(ForgeConfig.get(dir.toFile()), "early", "modScanDepth").getString());
    }

    @Test
    void sharedConfigurationIsOneInstancePerFile(@TempDir Path root) throws IOException {
        Path dir = configDir(root);
        ForgeConfig.reset();

        Configuration first = ForgeConfig.get(dir.toFile());
        Configuration second = ForgeConfig.get(dir.toFile());
        Configuration third = ForgeConfig.get(new File(dir.toFile(), "."));

        assertTrue(first == second, "repeated get must return the same object");
        assertTrue(first == third, "the canonical path must be the same instance");
    }
}
