package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.Blend;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

/** The GL factors and equation that implement one portable blend mode. */
record GlBlendState(int srcColor, int dstColor, int srcAlpha, int dstAlpha, int equation) {
    static GlBlendState of(Blend blend) {
        return switch (blend) {
            case REPLACE -> new GlBlendState(GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE, GL11.GL_ZERO, GL14.GL_FUNC_ADD);
            case ALPHA -> new GlBlendState(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL14.GL_FUNC_ADD);
            case PREMULTIPLIED -> new GlBlendState(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL14.GL_FUNC_ADD);
            case ADDITIVE -> new GlBlendState(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL14.GL_FUNC_ADD);
            case ADDITIVE_ALPHA -> new GlBlendState(GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                    GL11.GL_ONE, GL11.GL_ONE, GL14.GL_FUNC_ADD);
            case SUBTRACT -> new GlBlendState(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE,
                    GL14.GL_FUNC_REVERSE_SUBTRACT);
        };
    }
}
