package net.minecraftforge.client.render;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The optional hooks a non-GL backend may implement, and the defaults it inherits. */
class RenderBackendContractTest {

    private static RenderBackend nonGlBackend() {
        return new RenderBackend() {
            @Override
            public String id() {
                return "contract-test";
            }

            @Override
            public long sdlWindowFlags() {
                return 0x0010_0000L;
            }
        };
    }

    @Test
    void queriesDefaultToNoAnswerRatherThanAnInventedOne() {
        RenderBackend backend = nonGlBackend();

        assertNull(backend.glCapabilities());
        assertEquals(0, backend.maxTextureSize());
        assertEquals(0, backend.glLimit(GL11.GL_MAX_TEXTURE_SIZE));
        assertNull(backend.glString(GL11.GL_VENDOR));
    }

    @Test
    void presentationHooksAreOptionalAndDefaultToNoOp() {
        assertDoesNotThrow(nonGlBackend()::beforePresent);
        assertDoesNotThrow(nonGlBackend()::present);
    }

    @Test
    void swapIntervalMustBeImplementedExplicitly() {
        RenderBackend backend = nonGlBackend();

        UnsupportedOperationException failure = assertThrows(
                UnsupportedOperationException.class,
                () -> backend.setSwapInterval(1));

        assertTrue(failure.getMessage().contains("cannot change its swap interval to 1"));
    }

    @Test
    void vanillaKeepsTheOpenGlPath() {
        assertTrue(RenderBackend.VANILLA.isOpenGl());
    }
}
