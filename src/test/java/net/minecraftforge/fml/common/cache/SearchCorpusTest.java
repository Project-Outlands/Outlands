package net.minecraftforge.fml.common.cache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class SearchCorpusTest {

    private static Map<String, List<String>> corpus() {
        return Map.of(
            "minecraft:stone#0", List.of("Stone", "A block of stone"),
            "minecraft:dirt#0", List.of("Dirt"));
    }

    @Test
    public void theFileLivesInTheInstanceSearchNamespace(@TempDir Path dir) {
        Assertions.assertEquals(dir.resolve(".outlands/cache/search").resolve(SearchCorpus.FILE),
            SearchCorpus.file(dir.toFile()));
        Assertions.assertNull(SearchCorpus.file(null));
    }

    @Test
    public void whatIsStoredComesBack(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);
        SearchCorpus.store(file, 42L, corpus());

        Assertions.assertTrue(Files.exists(file));
        Assertions.assertEquals(corpus(), SearchCorpus.load(file, 42L));
    }

    @Test
    public void aCorpusForAnotherKeyIsNotUsed(@TempDir Path dir) {
        Path file = dir.resolve(SearchCorpus.FILE);
        SearchCorpus.store(file, 42L, corpus());

        Assertions.assertNull(SearchCorpus.load(file, 43L));
    }

    @Test
    public void aTruncatedFileIsAMiss(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(SearchCorpus.FILE);
        SearchCorpus.store(file, 42L, corpus());
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(bytes, bytes.length / 2));

        Assertions.assertNull(SearchCorpus.load(file, 42L));
    }

    @Test
    public void aFileThatIsNotACorpusIsAMiss(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(SearchCorpus.FILE);
        Files.write(file, new byte[]{1, 2, 3, 4, 5});

        Assertions.assertNull(SearchCorpus.load(file, 42L));
    }

    @Test
    public void aMissingFileIsAMiss(@TempDir Path dir) {
        Assertions.assertNull(SearchCorpus.load(dir.resolve("nothing"), 42L));
    }

    @Test
    public void theKeyDoesNotDependOnTheOrderOfTheMods() {
        Assertions.assertEquals(
            SearchCorpus.key("en_us", List.of("forge@1", "mod@2")),
            SearchCorpus.key("en_us", List.of("mod@2", "forge@1")));
    }

    @Test
    public void theKeyCoversTheLanguageAndTheModVersions() {
        long base = SearchCorpus.key("en_us", List.of("mod@1"));

        Assertions.assertNotEquals(base, SearchCorpus.key("de_de", List.of("mod@1")),
            "a tooltip is translated");
        Assertions.assertNotEquals(base, SearchCorpus.key("en_us", List.of("mod@2")),
            "a mod version can change a tooltip");
        Assertions.assertNotEquals(base, SearchCorpus.key("en_us", List.of("mod@1", "other@1")),
            "a mod that was not there before can change a tooltip");
    }
}
