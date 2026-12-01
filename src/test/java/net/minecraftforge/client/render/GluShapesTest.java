package net.minecraftforge.client.render;

import net.minecraftforge.client.render.shim.ShimGl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.glu.Cylinder;
import org.lwjgl.util.glu.Disk;
import org.lwjgl.util.glu.Sphere;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * The GLU shapes a mod draws reach this renderer, not the native library.
 *
 * <p><b>How this was found.</b> Betweenlands draws a sphere in {@code RenderWorldLastEvent} through
 * {@code org.lwjgl.util.glu.Sphere}, and the process died with a SIGSEGV inside
 * {@code Java_org_lwjgl_opengl_GL11_glBegin}. The GLU classes ship with LWJGL and call {@code GL11} themselves, so the
 * rewrite that retargets a mod's own call sites never saw them: the mod's call was routed, the library's call inside it
 * was not. Every class in {@code org.lwjgl.util.glu} is ours, so the fix is to have them talk to the facade - and this
 * test is what keeps them doing it, because a test JVM has no GL context either. A regression here does not fail an
 * assertion, it takes the process down.</p>
 */
class GluShapesTest {

    @BeforeEach
    void selectANonGlBackend() {
        NonGlTestBackend.select();
        net.minecraftforge.client.render.vertex.FrameDraws.beginCollecting();
        ShimGl.setImpl(new net.minecraftforge.client.render.shim.FrameShim());
    }

    @AfterEach
    void restoreTheRealGlPath() {
        List<net.minecraftforge.client.render.vertex.FrameDraws.Operation> left =
                net.minecraftforge.client.render.vertex.FrameDraws.drain();
        ShimGl.setImpl(null);
        NonGlTestBackend.restore();
    }

    @Test
    void aSphereDrawsWithoutANativeCall() {
        // The shape Betweenlands draws, at the detail its world handler uses.
        assertDoesNotThrow(() -> new Sphere().draw(0.6F, 12, 8));
    }

    @Test
    void theOtherQuadricsToo() {
        assertDoesNotThrow(() -> new Cylinder().draw(0.5F, 0.5F, 1.0F, 8, 4));
        assertDoesNotThrow(() -> new Disk().draw(0.2F, 0.7F, 10, 3));
        assertDoesNotThrow(() -> new org.lwjgl.util.glu.PartialDisk().draw(0.2F, 0.7F, 10, 3, 15.0F, 90.0F));
    }
}
