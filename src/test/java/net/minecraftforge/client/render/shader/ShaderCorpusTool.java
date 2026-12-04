package net.minecraftforge.client.render.shader;

import net.minecraftforge.client.render.vulkan.shader.GlslCompiler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Writes the shader corpus: every shader the pack's mods ship, with what compiling it does.
 *
 * <p>Run it through the Gradle task {@code shaderCorpus}, which passes the jars' directory and the file to
 * write. The tool's job is only to gather and to record; what a shader does is decided by
 * {@link ShaderCorpus#compile}, the same call the test makes.</p>
 */
public final class ShaderCorpusTool {

    private ShaderCorpusTool() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("usage: ShaderCorpusTool <the directory of jars> <the corpus file to write>");
            System.exit(2);
            return;
        }
        Path jars = Path.of(args[0]);
        Path out = Path.of(args[1]);
        List<ShaderCorpus.Entry> entries = new ArrayList<>();
        try (var files = Files.list(jars)) {
            List<Path> jarFiles = files.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
            for (Path jar : jarFiles) {
                entries.addAll(read(jar));
            }
        }
        entries.sort(Comparator.comparing(entry -> entry.name()));
        Files.createDirectories(out.getParent());
        Files.writeString(out, ShaderCorpus.write(entries), StandardCharsets.UTF_8);
        System.out.println("wrote " + entries.size() + " shaders to " + out);
        GlslCompiler.release();
    }

    private static List<ShaderCorpus.Entry> read(Path jar) throws IOException {
        List<ShaderCorpus.Entry> entries = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            List<? extends ZipEntry> shaders = zip.stream()
                    .filter(entry -> !entry.isDirectory())
                    .filter(entry -> stage(entry.getName()) != null)
                    .toList();
            for (ZipEntry entry : shaders) {
                String source = new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8);
                GlslCompiler.Stage stage = stage(entry.getName());
                String name = jar.getFileName() + "!" + entry.getName();
                entries.add(ShaderCorpus.compile(name, stage, source));
            }
        }
        return entries;
    }

    /** The stage a shader file is for, or null when the file is not a shader. */
    private static GlslCompiler.Stage stage(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".vsh") || lower.endsWith(".vsh.txt")) {
            return GlslCompiler.Stage.VERTEX;
        }
        if (lower.endsWith(".fsh") || lower.endsWith(".fsh.txt")) {
            return GlslCompiler.Stage.FRAGMENT;
        }
        return null;
    }
}
