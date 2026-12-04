package net.minecraftforge.client.render.shader;

import net.minecraftforge.client.render.vulkan.shader.GlslCompiler;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shaders the pack's mods ship still do what they did.
 *
 * <p><b>What this is for.</b> The preprocessor rewrites every shader the pack ships, so a change to it moves all of
 * them at once. The failure worth catching is the one nobody looked at: a shader that compiled and now does not, or
 * the other way round. The corpus records each shader and what compiling it does, so that failure is a diff rather
 * than a picture of the wrong colours.</p>
 *
 * <p><b>What it does not promise.</b> That every shader compiles. Several of the pack's shaders are written for a
 * later Minecraft and do not compile here; what matters is that they fail with a reason that names the problem, so
 * the failure is a shader's problem and not a hole in the pipeline.</p>
 */
class ShaderCorpusTest {

    private static final String RESOURCE = "/outlands/shader-corpus.txt";

    @AfterAll
    static void releaseCompiler() {
        GlslCompiler.release();
    }

    @Test
    void theCorpusIsNotEmpty() throws IOException {
        // A corpus that lost its contents would pass every other test in this class by having nothing to check.
        List<ShaderCorpus.Entry> entries = read();
        assertFalse(entries.isEmpty(), "the corpus has no shaders in it");
    }

    @Test
    void everyShaderStillDoesWhatTheCorpusSaysItDoes() throws IOException {
        List<ShaderCorpus.Entry> entries = read();
        int ok = 0;
        int failed = 0;
        for (ShaderCorpus.Entry entry : entries) {
            ShaderCorpus.Entry now = ShaderCorpus.compile(entry.name(), entry.stage(), entry.source());
            if (entry.ok()) {
                assertTrue(now.ok(), entry.name() + " used to compile and does not any more:\n" + now.reason());
                ok++;
            } else {
                assertFalse(now.ok(), entry.name() + " used to fail and now compiles: the reason was '"
                        + entry.reason() + "'");
                assertEquals(entry.reason(), now.reason(),
                        entry.name() + " fails, but not for the reason the corpus records");
                failed++;
            }
        }
        assertTrue(ok + failed == entries.size(), "every shader is either ok or failed, and the counts say so");
    }

    @Test
    void aFailureAlwaysNamesTheProblem() throws IOException {
        // The promise the corpus exists to keep: a shader that does not compile says why. A failure with no reason
        // is the one outcome that is not acceptable - it is the silent one.
        for (ShaderCorpus.Entry entry : read()) {
            if (entry.ok()) {
                continue;
            }
            assertNotNull(entry.reason(), entry.name() + " failed without a reason");
            assertFalse(entry.reason().isBlank(), entry.name() + " failed without a reason");
            assertFalse(entry.reason().equals("the compiler gave no reason"),
                    entry.name() + " failed without a reason");
        }
    }

    private static List<ShaderCorpus.Entry> read() throws IOException {
        try (InputStream in = ShaderCorpusTest.class.getResourceAsStream(RESOURCE)) {
            assertNotNull(in, "the corpus is missing: " + RESOURCE
                    + " - build it with ./gradlew :outlands:shaderCorpus -PshaderCorpusJars=<the mods directory>");
            return ShaderCorpus.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
