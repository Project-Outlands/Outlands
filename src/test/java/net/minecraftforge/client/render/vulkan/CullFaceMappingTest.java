package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.vertex.DrawState;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code glCullFace}'s three values, and which faces each one takes out of the pipeline.
 *
 * <p><b>Why this is worth a test of its own.</b> {@code GL_FRONT} is 1028 and {@code GL_BACK} is 1029: one apart, in
 * the order that reads backwards, and the first version of this mapping had them swapped. The cost was a main menu with
 * nothing on it - the menu draws with {@code GL_BACK}, so every quad in it was culled - while Betweenlands' rift sphere,
 * which culls the front faces to show the inside of the sky, drew the half it meant to discard. Neither of those says
 * "cull face" out loud; both are just a picture that is wrong. Two assertions here make the swap a build failure
 * instead.</p>
 */
class CullFaceMappingTest {

    @Test
    void theThreeGlValuesReachThePipelineAsTheFacesTheyName() {
        assertEquals(2, facesFor(1029), "GL_BACK (GL's default): the back faces go");
        assertEquals(1, facesFor(1028), "GL_FRONT: the front faces go, which is what a sky dome drawn from inside"
                + " asks for");
        assertEquals(3, facesFor(1032), "GL_FRONT_AND_BACK: both, which draws nothing at all");
    }

    @Test
    void cullingOffIgnoresTheFace() {
        DrawState state = state(false, 1028);
        assertEquals(0, VulkanPipeline.PipelineState.of(VulkanPipeline.VK10Topology.TRIANGLE_LIST, state, false)
                .cullFaces(), "with the capability off there is no face to name");
    }

    private static int facesFor(int glCullFace) {
        return VulkanPipeline.PipelineState.of(VulkanPipeline.VK10Topology.TRIANGLE_LIST, state(true, glCullFace), false)
                .cullFaces();
    }

    /** A draw state whose only interesting fields are culling and the face, through the full constructor. */
    private static DrawState state(boolean cull, int glCullFace) {
        float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        DrawState state = new DrawState(identity,
                false, false, 519,          // depth test off, GL_ALWAYS
                false, cull,                // blending off, culling as asked
                1, 0, 1, 0,
                0, false, new int[] {0, 0, 0, 0},
                new float[] {1, 1, 1, 1},
                true, false, 0.0F, 519,
                new int[] {0, 0, 1, 1},
                new boolean[] {true, true, true, true},
                null, false, null, null, null);
        state.cullFace(glCullFace);
        return state;
    }
}
