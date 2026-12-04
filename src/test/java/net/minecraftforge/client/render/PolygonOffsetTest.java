package net.minecraftforge.client.render;

import net.minecraftforge.client.render.shim.ShimGl;
import net.minecraftforge.client.render.state.backend.FrameState;
import net.minecraftforge.client.render.state.backend.FrameStates;
import net.minecraftforge.client.render.vertex.DrawState;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The depth bias and the blend equation reach the draw that carries them.
 *
 * <p><b>Why the bias matters.</b> {@code glPolygonOffset} is how a mod says "these polygons lie on that surface, do
 * not let them fight with it". ArsMagica2 offsets the polygons it draws, and the call used to reach real GL - where a
 * Vulkan window has no context behind it - and the state that would carry the bias was never read by anything.</p>
 *
 * <p>GL's offset is {@code factor * depth slope + units * r}, and Vulkan's is the same pair of numbers read the other
 * way round: the slope factor multiplies the depth slope, and the constant factor is added in units of the smallest
 * resolvable depth difference.</p>
 */
class PolygonOffsetTest {

    @BeforeEach
    void selectANonGlBackend() {
        NonGlTestBackend.select();
    }

    @AfterEach
    void restoreTheRealGlPath() {
        NonGlTestBackend.restore();
    }

    private static FrameState state() {
        FrameState state = FrameStates.forNonGl();
        assertNotNull(state, "the test selected a non-GL backend");
        return state;
    }

    @Test
    void theOffsetReachesTheState() {
        ShimGl.glPolygonOffset(1.5F, 2.5F);

        assertEquals(1.5F, state().polygonOffsetFactor(), 1e-6F);
        assertEquals(2.5F, state().polygonOffsetUnits(), 1e-6F);
    }

    @Test
    void theOffsetTravelsWithTheDraw() {
        ShimGl.glPolygonOffset(3.0F, 4.0F);

        DrawState draw = new DrawState();
        draw.captureFrom(state());

        assertEquals(3.0F, draw.polygonOffsetFactor(), 1e-6F, "the draw carries the bias");
        assertEquals(4.0F, draw.polygonOffsetUnits(), 1e-6F);
    }

    @Test
    void aDrawWithNoOffsetHasNone() {
        DrawState draw = new DrawState();
        draw.captureFrom(state());

        assertEquals(0.0F, draw.polygonOffsetFactor(), 1e-6F, "GL's initial offset is zero");
        assertEquals(0.0F, draw.polygonOffsetUnits(), 1e-6F);
    }

    @Test
    void theBlendEquationReachesTheState() {
        // GL_FUNC_SUBTRACT is 32778; SlashBlade names GL14's spelling of the call.
        ShimGl.glBlendEquation(32778);

        assertEquals(32778, state().blendEquation());
    }
}
