package net.minecraftforge.client.resource;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The zip behind the vanilla assets: it has to answer for the entries it has, say nothing about the
 * ones it does not (so the caller can fall back to the class path), and refuse anything that is not a
 * jar at all.
 */
public class ClasspathJarTest
{
    private static Path jar(Path dir, boolean vanilla) throws IOException
    {
        Path file = dir.resolve(vanilla ? "client.jar" : "other.jar");

        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file)))
        {
            if (vanilla)
            {
                out.putNextEntry(new ZipEntry(ClasspathJar.MARKER.substring(1)));
                out.closeEntry();
            }

            out.putNextEntry(new ZipEntry("assets/minecraft/textures/block/stone.png"));
            out.write("pixels".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }

        return file;
    }

    private static URL entryOf(Path file, String entry)
    {
        try
        {
            return new URL("jar:" + file.toUri().toURL() + "!/" + entry);
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
    }

    @Test
    public void answersForTheEntriesItHas(@TempDir Path dir) throws IOException
    {
        Path file = jar(dir, true);

        try (ClasspathJar jar = ClasspathJar.of(entryOf(file, ClasspathJar.MARKER.substring(1))))
        {
            Assertions.assertNotNull(jar);
            Assertions.assertTrue(jar.hasEntry(ClasspathJar.MARKER));
            Assertions.assertTrue(jar.hasEntry("/assets/.mcassetsroot"), "a leading slash is not part of the name");

            URL url = jar.urlFor("/assets/minecraft/textures/block/stone.png");
            Assertions.assertNotNull(url);

            try (InputStream in = url.openStream())
            {
                Assertions.assertEquals("pixels", new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    public void saysNothingAboutEntriesItDoesNotHave(@TempDir Path dir) throws IOException
    {
        Path file = jar(dir, true);

        try (ClasspathJar jar = ClasspathJar.of(entryOf(file, "assets/.mcassetsroot")))
        {
            Assertions.assertNull(jar.urlFor("/assets/thaumcraft/textures/block/nope.png"));
            Assertions.assertNull(jar.open("/assets/thaumcraft/textures/block/nope.png"));
            Assertions.assertFalse(jar.hasEntry("/assets/thaumcraft/textures/block/nope.png"));
        }
    }

    @Test
    public void onlyAClientJarCarriesTheMarker(@TempDir Path dir) throws IOException
    {
        Path vanilla = jar(dir, true);
        Path sub = Files.createDirectories(dir.resolve("sub"));
        Path other = jar(sub, false);

        try (ClasspathJar jar = ClasspathJar.of(entryOf(vanilla, "assets/.mcassetsroot")))
        {
            Assertions.assertTrue(jar.hasEntry(ClasspathJar.MARKER));
        }

        try (ClasspathJar jar = ClasspathJar.of(entryOf(other, "assets/minecraft/textures/block/stone.png")))
        {
            Assertions.assertFalse(jar.hasEntry(ClasspathJar.MARKER), "a mod jar does not claim the vanilla assets");
        }
    }

    @Test
    public void aUrlThatIsNotAJarIsRefused(@TempDir Path dir) throws IOException
    {
        Path file = Files.createFile(dir.resolve("not-a-jar.png"));
        Assertions.assertNull(ClasspathJar.of(file.toUri().toURL()));
        Assertions.assertNull(ClasspathJar.of(null));
        Assertions.assertNull(ClasspathJar.of(new URL("https://example.invalid/x.jar")));
    }
}
