package net.minecraftforge.client.render.shim;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.DoubleBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The double-precision upload Betweenlands makes, and the rule that routes it.
 *
 * <p>A mod calling an unrouted GL entry point does not get an exception: the call lands in {@code liblwjgl_opengl},
 * where a Vulkan window has no context behind it. So "the rule exists" is the first half of the test and "the shim
 * implementation exists" is the second, and neither is visible from the picture when it is missing.</p>
 */
class DoubleVertexBufferTest {

    @Test
    void theDoubleUploadIsRoutedAndAnswered() throws Exception {
        boolean routed = false;
        for (net.minecraftforge.lwjgl.shim.RetargetEntry entry :
                net.minecraftforge.lwjgl.shim.FrameShimRules.INSTANCE.entries()) {
            if (entry.name().equals("glBufferData") && entry.desc().contains("DoubleBuffer")) {
                routed = true;
            }
        }
        assertTrue(routed, "glBufferData(int, DoubleBuffer, int) is not routed, so the call reaches real GL");

        Method implementation = net.minecraftforge.client.render.shim.FrameShim.class
                .getMethod("glBufferData", int.class, DoubleBuffer.class, int.class);
        assertEquals(void.class, implementation.getReturnType());
    }
}
