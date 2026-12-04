package net.minecraftforge.client.render.stage;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two stages that were declared and never produced.
 *
 * <p><b>What broke.</b> {@code RenderStages} names thirteen classes of thing, and the taxonomy's own javadoc says a
 * stage with no producer is a missing picture that a frame dump shows as zero operations. Two of the thirteen were
 * never entered by any call site: tile entities are drawn inside {@code RenderGlobal.renderEntities}, so they were
 * labelled {@code entities}, and particles are drawn in {@code EntityRenderer} with no stage at all, so they were
 * {@code unknown}. An anchored pass asking for {@code after:block_entities} or {@code after:particles} therefore named
 * a position that did not exist.</p>
 *
 * <p><b>Why this test reads the patch rather than the class.</b> The call sites are in patched vanilla classes, which
 * no unit test can run without the game. What can be checked offline is that the patch still says what it said: the
 * enter, the {@code finally}, the exit, and the calls in between. A regenerated patch that lost a hunk is exactly how
 * this drifted before.</p>
 *
 * <p><b>Whole file, not one hunk.</b> A diff splits a region wherever three unchanged lines happen to fall, so the
 * enter and its exit can land in different hunks. The assertions therefore read the patch's body in order and look at
 * the window between an enter and the next exit.</p>
 */
class StageProducersTest {

    @Test
    void theTileEntitySectionEntersAndLeavesItsOwnStage() throws IOException {
        List<String> body = body("RenderGlobal.java.patch");
        assertBalanced(body, "RenderGlobal");

        List<String> window = window(body, "RenderStages.BLOCK_ENTITIES");
        // The section starts at the batch's pre-draw and ends after the damaged blocks: a tile entity drawn with a
        // destroy progress is still a tile entity, and both go through the same dispatcher.
        assertTrue(contains(window, "preDrawBatch()"), "the stage covers the tile entities' batch: " + window);
        assertTrue(contains(window, "postRenderDamagedBlocks()"), "and the damaged blocks: " + window);
        assertTrue(contains(window, "finally"), "the exit runs from a finally: " + window);
    }

    @Test
    void bothParticleCallsBelongToTheSameStage() throws IOException {
        List<String> body = body("EntityRenderer.java.patch");
        assertBalanced(body, "EntityRenderer");

        List<String> window = window(body, "RenderStages.PARTICLES");
        // Lit particles and the rest are two calls in one place; a stage around only the second would leave the
        // first unknown, which is the state this replaced.
        assertTrue(contains(window, "renderLitParticles"), "the stage covers the lit particles: " + window);
        assertTrue(contains(window, "renderParticles"), "and the rest of them: " + window);
        assertTrue(contains(window, "finally"), "the exit runs from a finally: " + window);
    }

    /** The patch's body lines in order, with the diff marker stripped: context and added lines alike. */
    private static List<String> body(String patch) throws IOException {
        List<String> body = new ArrayList<>();
        boolean inHunk = false;
        for (String line : Files.readAllLines(patchFile(patch), StandardCharsets.UTF_8)) {
            if (line.startsWith("@@")) {
                inHunk = true;
                continue;
            }
            if (!inHunk || line.startsWith("---") || line.startsWith("+++")) {
                continue;
            }
            body.add(line.isEmpty() ? line : line.substring(1));
        }
        return body;
    }

    /** Every enter in the patch has an exit, so no call site can leave a stage entered for the rest of the frame. */
    private static void assertBalanced(List<String> body, String what) {
        int enters = 0;
        int exits = 0;
        for (String line : body) {
            if (line.contains("RenderStages.enter(")) {
                enters++;
            }
            if (line.contains("RenderStages.exit()")) {
                exits++;
            }
        }
        assertTrue(enters > 0, what + " enters no stage at all");
        assertEquals(enters, exits, what + " enters " + enters + " stages and leaves " + exits);
    }

    /** The lines from the enter that names {@code stage} up to the next exit. */
    private static List<String> window(List<String> body, String stage) {
        int at = -1;
        for (int i = 0; i < body.size(); i++) {
            if (body.get(i).contains(stage)) {
                at = i;
                break;
            }
        }
        assertTrue(at >= 0, "nothing enters " + stage);
        List<String> window = new ArrayList<>();
        for (int i = at; i < body.size(); i++) {
            window.add(body.get(i));
            if (i > at && body.get(i).contains("RenderStages.exit()")) {
                return window;
            }
        }
        throw new AssertionError(stage + " is entered and never left");
    }

    private static boolean contains(List<String> lines, String needle) {
        for (String line : lines) {
            if (line.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /** The repository root, found by walking up from wherever the test was started. */
    private static Path patchFile(String name) {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) {
            dir = dir.getParent();
        }
        assertTrue(dir != null, "the repository root was not found from " + System.getProperty("user.dir"));
        Path patch = dir.resolve("patches/minecraft/net/minecraft/client/renderer").resolve(name);
        assertTrue(Files.exists(patch), "the patch is missing: " + patch);
        return patch;
    }
}
