package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.Blend;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlBlendStateTest {
    @Test
    void namedModesMapToTheirDocumentedFactors() {
        assertMode(Blend.REPLACE, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE, GL11.GL_ZERO, GL14.GL_FUNC_ADD);
        assertMode(Blend.ALPHA, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL14.GL_FUNC_ADD);
        assertMode(Blend.PREMULTIPLIED, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL14.GL_FUNC_ADD);
        assertMode(Blend.ADDITIVE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL14.GL_FUNC_ADD);
        assertMode(Blend.ADDITIVE_ALPHA, GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                GL11.GL_ONE, GL11.GL_ONE, GL14.GL_FUNC_ADD);
        assertMode(Blend.SUBTRACT, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE,
                GL14.GL_FUNC_REVERSE_SUBTRACT);
    }

    private static void assertMode(Blend blend, int srcColor, int dstColor, int srcAlpha, int dstAlpha,
                                    int equation) {
        GlBlendState state = GlBlendState.of(blend);
        assertEquals(srcColor, state.srcColor());
        assertEquals(dstColor, state.dstColor());
        assertEquals(srcAlpha, state.srcAlpha());
        assertEquals(dstAlpha, state.dstAlpha());
        assertEquals(equation, state.equation());
    }
}
