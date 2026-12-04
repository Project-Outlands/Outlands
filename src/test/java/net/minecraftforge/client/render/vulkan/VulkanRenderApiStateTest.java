package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DepthBias;
import net.minecraftforge.client.render.api.Stencil;
import net.minecraftforge.client.render.api.Topology;
import org.junit.jupiter.api.Test;

import static net.minecraftforge.client.render.vulkan.VulkanPipeline.VK10Topology;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the API's own state values become in the only object that decides how a triangle is rasterised.
 *
 * <p><b>Why this is worth pinning rather than reviewing.</b> The mapping is a table of GL numbers, and a wrong entry in
 * it does not throw: {@code GL_ONE_MINUS_SRC_ALPHA} written as {@code GL_ONE_MINUS_SRC_COLOR} is a valid blend factor
 * that produces a picture where opaque geometry looks almost right, and a depth compare of {@code LESS} in place of
 * {@code LESS_OR_EQUAL} is a one-pixel seam nobody would find. These are exactly the values that have to be asserted
 * once and then left alone.</p>
 *
 * <p>The other thing asserted here is the direction the API's vocabulary is <em>not</em> mapped: a disabled test still
 * needs a comparison, and it is {@code ALWAYS}, not whichever enum value happened to be first.</p>
 */
class VulkanRenderApiStateTest {

    // The GL numbers the pipeline builder takes, spelled out here so a test that passes cannot pass by sharing a
    // mistyped constant with the code under test.
    private static final int GL_ZERO = 0;
    private static final int GL_ONE = 1;
    private static final int GL_SRC_ALPHA = 770;
    private static final int GL_ONE_MINUS_SRC_ALPHA = 771;
    private static final int GL_LEQUAL = 515;
    private static final int GL_NOTEQUAL = 517;
    private static final int GL_ALWAYS = 519;
    private static final int GL_KEEP = 7680;
    private static final int GL_REPLACE = 7681;
    private static final int GL_INCR = 7682;
    private static final int GL_DECR = 7683;
    private static final int GL_INVERT = 5386;
    private static final int GL_INCR_WRAP = 34055;
    private static final int GL_DECR_WRAP = 34056;
    private static final int GL_FUNC_ADD = 32774;
    private static final int GL_FUNC_REVERSE_SUBTRACT = 32779;

    @Test
    void topologyMapsToTheSamePrimitive() {
        assertEquals(VK10Topology.TRIANGLE_LIST, VulkanRenderApi.topology(Topology.TRIANGLES));
        assertEquals(VK10Topology.TRIANGLE_STRIP, VulkanRenderApi.topology(Topology.TRIANGLE_STRIP));
        assertEquals(VK10Topology.LINE_LIST, VulkanRenderApi.topology(Topology.LINES));
        assertEquals(VK10Topology.LINE_STRIP, VulkanRenderApi.topology(Topology.LINE_STRIP));
        assertEquals(VK10Topology.POINT_LIST, VulkanRenderApi.topology(Topology.POINTS));
    }

    @Test
    void anOpaqueDrawLeavesBlendingOffAndKeepsTheFactorsLegal() {
        VulkanPipeline.PipelineState state = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ_WRITE,
                Cull.BACK, false, 1);

        assertFalse(state.blend(), "REPLACE means the fragment replaces the target");
        assertEquals(GL_ONE, state.srcColor(), "a disabled attachment state still declares factors; ONE/ZERO is the"
                + " pair that would change nothing if it were enabled");
        assertEquals(GL_ZERO, state.dstColor());
        assertTrue(state.depthTest());
        assertTrue(state.depthWrite(), "READ_WRITE is the default for opaque geometry");
        assertEquals(GL_LEQUAL, state.depthFunc());
    }

    @Test
    void straightAlphaIsSrcAlphaOverOneMinusSrcAlphaOnBothChannels() {
        VulkanPipeline.PipelineState state = VulkanRenderApi.state(Topology.TRIANGLES, Blend.ALPHA, Depth.READ,
                Cull.NONE, false, 1);

        assertTrue(state.blend());
        assertEquals(GL_SRC_ALPHA, state.srcColor());
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, state.dstColor());
        assertEquals(GL_ONE, state.srcAlpha(), "colour and alpha carry the same blend mode, which is what straight"
                + " alpha means - ONE_MINUS_SRC_ALPHA on alpha would darken it a second time");
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, state.dstAlpha());
        assertEquals(GL_FUNC_ADD, state.blendEquation());
    }

    @Test
    void premultipliedAddsItselfAndSubtractReversesTheEquation() {
        VulkanPipeline.PipelineState premultiplied = VulkanRenderApi.state(Topology.TRIANGLES, Blend.PREMULTIPLIED,
                Depth.READ, Cull.NONE, false, 1);
        assertEquals(GL_ONE, premultiplied.srcColor(), "premultiplied colour is already multiplied");
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, premultiplied.dstColor());

        VulkanPipeline.PipelineState additive = VulkanRenderApi.state(Topology.TRIANGLES, Blend.ADDITIVE, Depth.READ,
                Cull.NONE, false, 1);
        assertEquals(GL_ONE, additive.srcColor());
        assertEquals(GL_ONE, additive.dstColor(), "light adds to light");

        VulkanPipeline.PipelineState subtract = VulkanRenderApi.state(Topology.TRIANGLES, Blend.SUBTRACT, Depth.READ,
                Cull.NONE, false, 1);
        assertEquals(GL_FUNC_REVERSE_SUBTRACT, subtract.blendEquation(), "dst minus src, which is the reverse of the"
                + " additive equation and the only one of the two that subtracts");
    }

    @Test
    void cullingSaysWhichSideAndWhetherAtAll() {
        assertFalse(VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ, Cull.NONE, false, 1).cull());

        VulkanPipeline.PipelineState back = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ,
                Cull.BACK, false, 1);
        assertTrue(back.cull());
        assertEquals(2, back.cullFaces(), "GL_BACK: the faces that go are the back ones");

        VulkanPipeline.PipelineState front = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ,
                Cull.FRONT, false, 1);
        assertTrue(front.cull());
        assertEquals(1, front.cullFaces(), "FRONT has to reach the pipeline as a side, not as 'cull something'");
    }

    @Test
    void aDisabledDepthTestStillNamesAComparison() {
        VulkanPipeline.PipelineState state = VulkanRenderApi.state(Topology.TRIANGLES, Blend.ALPHA, Depth.OFF,
                Cull.NONE, false, 1);

        assertFalse(state.depthTest());
        assertFalse(state.depthWrite());
        assertEquals(GL_ALWAYS, state.depthFunc(), "the comparison is ignored while the test is off, and ALWAYS is the"
                + " value that stays correct if it is ever switched on by the pipeline builder");
    }

    @Test
    void theFrontFaceFollowsTheTargetBecauseTheViewportDoes() {
        assertFalse(VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ, Cull.BACK, false, 1)
                .flippedWinding(), "a target whose image is stored the other way up is drawn through a viewport that"
                + " is not inverted, and the winding is mirrored with it");
        assertTrue(VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ, Cull.BACK, true, 1)
                .flippedWinding(), "and a target stored the other way round about is drawn through a viewport that"
                + " is, so the winding is not mirrored");
    }

    @Test
    void aDrawWithoutStencilStateLeavesTheTestOffAndTheValuesHarmless() {
        VulkanPipeline.PipelineState state = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ,
                Cull.BACK, null, null, false, 1);

        assertFalse(state.stencilTest());
        assertEquals(GL_ALWAYS, state.stencilFunc(), "the same rule as a disabled depth test: the value that stays"
                + " correct if anything ever switches it on");
        assertEquals(GL_KEEP, state.stencilPass());
    }

    @Test
    void stencilStateReachesThePipelineAsTheGlNumbersTheBuilderTranslates() {
        VulkanPipeline.PipelineState marking = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ,
                Cull.BACK, Stencil.write(1), null, false, 1);
        assertTrue(marking.stencilTest());
        assertEquals(GL_ALWAYS, marking.stencilFunc());
        assertEquals(1, marking.stencilReference());
        assertEquals(0xFF, marking.stencilCompareMask());
        assertEquals(0xFF, marking.stencilWriteMask());
        assertEquals(GL_KEEP, marking.stencilFail());
        assertEquals(GL_KEEP, marking.stencilDepthFail());
        assertEquals(GL_REPLACE, marking.stencilPass());

        VulkanPipeline.PipelineState inside = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ,
                Cull.BACK, Stencil.equal(3), null, false, 1);
        assertEquals(514, inside.stencilFunc(), "GL_EQUAL");
        assertEquals(3, inside.stencilReference());
        assertEquals(0, inside.stencilWriteMask(), "a draw that only tests writes no bit");

        assertEquals(GL_NOTEQUAL, VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ, Cull.BACK,
                Stencil.notEqual(3), null, false, 1).stencilFunc());

        // Every operation, one at a time: a mistyped number here is a mask that does not mask, and nothing throws.
        assertEquals(0, operation(Stencil.Op.ZERO), "GL_ZERO");
        assertEquals(GL_KEEP, operation(Stencil.Op.KEEP));
        assertEquals(GL_REPLACE, operation(Stencil.Op.REPLACE));
        assertEquals(GL_INCR, operation(Stencil.Op.INCREASE));
        assertEquals(GL_DECR, operation(Stencil.Op.DECREASE));
        assertEquals(GL_INVERT, operation(Stencil.Op.INVERT));
        assertEquals(GL_INCR_WRAP, operation(Stencil.Op.INCREASE_WRAP));
        assertEquals(GL_DECR_WRAP, operation(Stencil.Op.DECREASE_WRAP));
    }

    private static int operation(Stencil.Op op) {
        return VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ, Cull.BACK,
                new Stencil(Depth.Compare.ALWAYS, 0, 0xFF, 0xFF, op, op, op), null, false, 1).stencilPass();
    }

    @Test
    void depthBiasReachesThePipelineAsFactorAndUnits() {
        VulkanPipeline.PipelineState none = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ,
                Cull.BACK, null, null, false, 1);
        assertEquals(0.0F, none.polygonOffsetFactor(), "zero on both is what the builder reads as 'no bias'");
        assertEquals(0.0F, none.polygonOffsetUnits());

        VulkanPipeline.PipelineState decal = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE, Depth.READ,
                Cull.BACK, null, new DepthBias(-1.0F, -2.0F), false, 1);
        assertEquals(-1.0F, decal.polygonOffsetFactor());
        assertEquals(-2.0F, decal.polygonOffsetUnits());
    }

    @Test
    void notEqualIsGlNotequalForDepthAsWellAsForStencil() {
        VulkanPipeline.PipelineState state = VulkanRenderApi.state(Topology.TRIANGLES, Blend.REPLACE,
                new Depth(true, false, Depth.Compare.NOT_EQUAL), Cull.BACK, null, null, false, 1);

        assertEquals(GL_NOTEQUAL, state.depthFunc());
    }
}
