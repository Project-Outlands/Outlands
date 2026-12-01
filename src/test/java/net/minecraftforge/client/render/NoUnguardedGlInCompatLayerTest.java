package net.minecraftforge.client.render;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Nothing in this project's own LWJGL compatibility layer reaches the native GL library unguarded.
 *
 * <p><b>How this failed.</b> Betweenlands draws a sphere through {@code org.lwjgl.util.glu.Sphere}, which ships with
 * LWJGL and calls {@code GL11.glBegin} itself. The rewrite that retargets a mod's calls never saw the library's own
 * calls, so the mod was routed and the library inside it was not - and the process died with a SIGSEGV in
 * {@code Java_org_lwjgl_opengl_GL11_glBegin}, with no exception and no log line naming the call.</p>
 *
 * <p><b>Why a source scan.</b> These classes are ours, so the question "does anything here call GL directly" is
 * answerable before the crash rather than after it. Two places legitimately do, and both are guarded by asking the
 * backend selection first; everything else goes through {@link net.minecraftforge.client.render.shim.ShimGl}, which
 * forwards to real GL when that is the active backend. An entry appearing in the list below is either a new call to
 * route or a new guard to justify - and saying which is the point of the test.</p>
 */
class NoUnguardedGlInCompatLayerTest {

    /** Direct GL calls that are known, with the guard that makes each safe. */
    private static final Set<String> GUARDED = Set.of(
            // Display: asks RenderBackendSelection.get().isOpenGl() first, because a Vulkan window reports isCreated().
            "opengl/Display.java GL11.glGetString",
            // The GLU utilities' query helper: asks RenderBackendSelection.glPath() first and answers
            // GL_MAX_TEXTURE_SIZE from the backend, which is the only thing the GLU code ever asks.
            "util/glu/Util.java GL11.glGetIntegerv");

    /** A call on a GL class: {@code GL11.glGetString(}. */
    private static final Pattern CALL = Pattern.compile("\\bGL(?:11|12|13|14|15|20|21|30|31|32|33)\\.[a-zA-Z][a-zA-Z0-9_]*\\s*\\(");

    /**
     * The sources, wherever the test's working directory happens to be.
     *
     * <p>Gradle runs a project's tests from that project's directory - which is {@code projects/outlands} here, with the
     * sources beside it at {@code projects/outlands/src} - while an IDE may run them from anywhere above. Walking up
     * until {@code src/main/java/org/lwjgl} appears is the version that works in both without a property.</p>
     */
    private static Path sourceRoot() {
        Path at = Path.of("").toAbsolutePath();
        for (int up = 0; up < 6 && at != null; up++, at = at.getParent()) {
            Path candidate = at.resolve("src/main/java/org/lwjgl");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("could not find src/main/java/org/lwjgl above " + Path.of("").toAbsolutePath());
    }

    @Test
    void everyDirectCallIsKnownAndGuarded() throws IOException {
        Path root = sourceRoot();
        Set<String> found = new TreeSet<>();
        List<Path> files = new ArrayList<>();
        try (var walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".java")).forEach(files::add);
        }
        for (Path file : files) {
            String source = Files.readString(file);
            Matcher matcher = CALL.matcher(source);
            while (matcher.find()) {
                String call = matcher.group().replaceAll("\\s+\\(", "(").replace("(", "");
                found.add(root.relativize(file).toString().replace('\\', '/') + " " + call);
            }
        }
        assertEquals(new TreeSet<>(GUARDED), found,
                "a GL call in the compatibility layer is not on the guarded list: route it through ShimGl, or add it"
                        + " here with the guard that makes it safe - an unguarded one is a SIGSEGV, not an exception");
    }

    /** And the GLU shapes mods draw really do go through the facade. */
    @Test
    void theGluShapesRouteThroughTheFacade() throws IOException {
        for (String name : List.of("Sphere", "Cylinder", "Disk", "PartialDisk", "Quadric")) {
            String source = Files.readString(sourceRoot().resolve("util/glu/" + name + ".java"));
            Matcher matcher = CALL.matcher(source);
            assertEquals(false, matcher.find(),
                    name + " calls GL directly; Betweenlands' sphere is drawn through this class and took the process"
                            + " down inside the native glBegin");
        }
    }
}
