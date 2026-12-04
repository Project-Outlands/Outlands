package net.minecraftforge.client.render.shader;

import net.minecraftforge.client.render.vulkan.shader.GlslCompiler;
import net.minecraftforge.client.render.vulkan.shader.GlslPreprocessor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The shader corpus: the shaders the pack's mods ship, and what compiling each of them does.
 *
 * <p><b>Why a corpus and not a test over the pack.</b> The pack is a directory of jars that changes when the pack
 * changes, and the test cannot depend on it: it would fail on a machine that does not have the pack and pass on a
 * machine whose pack is older than the code. So the corpus is a file - the shaders and what they do, written down -
 * and the test reads that.</p>
 *
 * <p><b>What the file is for.</b> A preprocessor change moves every shader at once, and the interesting failure is
 * the one nobody looked at: a shader that used to compile and now does not, or the other way round. Written down,
 * that is a diff.</p>
 *
 * <p><b>What "compiles" means here.</b> The same two steps the game takes - the preprocessor rewrites the source for
 * Vulkan, the compiler turns it into a module - and a failure is recorded with the reason the compiler gave. The
 * promise is not that every shader compiles; it is that every shader either compiles or fails with a name attached,
 * and that a change in that is visible.</p>
 */
public final class ShaderCorpus {

    /** The line that ends an entry's source. A shader containing this exact line is not a thing that happens. */
    public static final String END = "--- end of entry";

    /** One shader, and what compiling it did. */
    public record Entry(String name, GlslCompiler.Stage stage, String source, boolean ok, String reason) {}

    private ShaderCorpus() {
    }

    /**
     * Compiles one shader the way the game would, and says what happened.
     *
     * <p>A failure is a result, not an exception: the corpus is a list of what happened, and a shader that does not
     * compile is one of the things it records.</p>
     */
    public static Entry compile(String name, GlslCompiler.Stage stage, String source) {
        try {
            String forward = GlslPreprocessor.forVulkan(source, stage);
            GlslCompiler.compile(forward, stage, name, true);
            return new Entry(name, stage, source, true, "");
        } catch (GlslCompiler.GlslCompileException e) {
            return new Entry(name, stage, source, false, reason(e.log()));
        } catch (RuntimeException | LinkageError e) {
            // The compiler missing is not the shader's fault, and the corpus records what happened rather than
            // pretending the shader is fine. The message is the reason; the exception's class is not.
            return new Entry(name, stage, source, false, reason(e.getMessage() == null ? String.valueOf(e)
                    : e.getMessage()));
        }
    }

    /**
     * The first line that says something.
     *
     * <p>The compiler's format is "&lt;file&gt;:&lt;line&gt;:&lt;column&gt;: &lt;message&gt;", and the file name moves
     * whenever the pack does - so what is kept is the message, which is the part that names the problem.</p>
     */
    public static String reason(String log) {
        for (String line : log.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String message = trimmed;
            if (message.contains("!") && message.indexOf(':') > 0) {
                int first = message.indexOf(':');
                int second = message.indexOf(':', first + 1);
                int third = second > 0 ? message.indexOf(':', second + 1) : -1;
                if (third > 0) {
                    message = message.substring(third + 1).trim();
                }
            }
            return message;
        }
        return "the compiler gave no reason";
    }

    /** The corpus, as the file that holds it. */
    public static String write(List<Entry> entries) {
        StringBuilder out = new StringBuilder();
        out.append("# The outlands shader corpus.\n");
        out.append("#\n");
        out.append("# Every shader the pack's mods ship, with what compiling it does: \"ok\", or the reason it does\n");
        out.append("# not. The test that reads this file is ShaderCorpusTest; the tool that writes it is\n");
        out.append("# ShaderCorpusTool, through the Gradle task \"shaderCorpus\".\n");
        out.append("#\n");
        out.append("# Rebuild it with:\n");
        out.append("#   ./gradlew :outlands:shaderCorpus -PshaderCorpusJars=<the instance's mods directory>\n");
        out.append('\n');
        for (Entry entry : entries) {
            out.append("--- entry\n");
            out.append("name: ").append(entry.name()).append('\n');
            out.append("stage: ").append(entry.stage().name().toLowerCase(Locale.ROOT)).append('\n');
            out.append("result: ").append(entry.ok() ? "ok" : "fail").append('\n');
            if (!entry.ok()) {
                out.append("reason: ").append(entry.reason()).append('\n');
            }
            out.append("--- source\n");
            out.append(entry.source());
            if (!entry.source().endsWith("\n")) {
                out.append('\n');
            }
            out.append(END).append('\n');
            out.append('\n');
        }
        return out.toString();
    }

    /** The corpus, read back from the file that holds it. */
    public static List<Entry> parse(String text) {
        List<Entry> entries = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        int index = 0;
        while (index < lines.length) {
            if (!lines[index].startsWith("--- entry")) {
                index++;
                continue;
            }
            index++;
            String name = "";
            GlslCompiler.Stage stage = GlslCompiler.Stage.FRAGMENT;
            boolean ok = false;
            String reason = "";
            while (index < lines.length && !lines[index].startsWith("--- source")) {
                String line = lines[index];
                if (line.startsWith("name: ")) {
                    name = line.substring("name: ".length());
                } else if (line.startsWith("stage: ")) {
                    stage = GlslCompiler.Stage.valueOf(line.substring("stage: ".length()).trim().toUpperCase(Locale.ROOT));
                } else if (line.startsWith("result: ")) {
                    ok = line.substring("result: ".length()).trim().equals("ok");
                } else if (line.startsWith("reason: ")) {
                    reason = line.substring("reason: ".length());
                }
                index++;
            }
            index++;
            StringBuilder source = new StringBuilder();
            while (index < lines.length && !lines[index].equals(END)) {
                source.append(lines[index]).append('\n');
                index++;
            }
            index++;
            entries.add(new Entry(name, stage, source.toString(), ok, reason));
        }
        return entries;
    }
}
