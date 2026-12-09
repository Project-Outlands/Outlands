package net.minecraftforge.client.resource;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.annotation.Nullable;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * The class path entry the vanilla assets are served from, read as a plain zip.
 *
 * <p>{@link net.minecraft.client.resources.DefaultResourcePack} used to ask {@code Class.getResource} for every asset, which is a walk over every
 * class path entry until the one that has the file answers, through a {@code JarFile}: that adds the multi-release
 * lookup to every entry and verifies the signature of every entry it reads - the client jar is signed and the mods
 * are not, so all of that work is spent on the one jar that never changes.
 *
 * <p>A plain {@link ZipFile} does neither. It is not a replacement for the class path in general: this class only
 * answers for the jar the class path resolved to, and a miss means "ask the class path".
 */
@SideOnly(Side.CLIENT)
public final class ClasspathJar implements AutoCloseable
{
    /** Present in the client jar and in nothing else that ships assets this way. */
    public static final String MARKER = "/assets/.mcassetsroot";

    private final ZipFile zip;
    private final URL base;

    private ClasspathJar(ZipFile zip, URL base)
    {
        this.zip = zip;
        this.base = base;
    }

    /**
     * @return the jar a {@code jar:file:/...!/entry} URL points into, or {@code null} when the URL names something
     *         that is not a jar (a folder, a network resource, a missing file)
     */
    @Nullable
    public static ClasspathJar of(@Nullable URL url)
    {
        if (url == null || !"jar".equals(url.getProtocol()))
        {
            return null;
        }

        try
        {
            URL jarFile = new URL(url.getPath().substring(0, url.getPath().indexOf("!/")));
            ZipFile zip = new ZipFile(new File(jarFile.toURI()));
            return new ClasspathJar(zip, new URL("jar:" + jarFile + "!/"));
        }
        catch (IOException | URISyntaxException | RuntimeException e)
        {
            return null;
        }
    }

    public boolean hasEntry(String path)
    {
        return this.zip.getEntry(entryName(path)) != null;
    }

    /**
     * @return a URL for {@code path} when this jar has it, {@code null} when it does not - so a caller can fall back
     *         to the class path without having to know whether the answer would have been different there
     */
    @Nullable
    public URL urlFor(String path)
    {
        String name = entryName(path);
        ZipEntry entry = this.zip.getEntry(name);

        if (entry == null)
        {
            return null;
        }

        try
        {
            return new URL(this.base + name);
        }
        catch (IOException e)
        {
            return null;
        }
    }

    @Nullable
    public InputStream open(String path)
    {
        String name = entryName(path);
        ZipEntry entry = this.zip.getEntry(name);

        if (entry == null)
        {
            return null;
        }

        try
        {
            return this.zip.getInputStream(entry);
        }
        catch (IOException e)
        {
            return null;
        }
    }

    private static String entryName(String path)
    {
        return path.startsWith("/") ? path.substring(1) : path;
    }

    @Override
    public void close()
    {
        try
        {
            this.zip.close();
        }
        catch (IOException ignored)
        {
            // nothing is read from it any more
        }
    }
}