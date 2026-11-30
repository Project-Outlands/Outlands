package net.minecraftforge.client.render.vertex;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.render.NonGlTestBackend;
import net.minecraftforge.client.render.stage.RenderStages;
import net.minecraftforge.client.render.state.backend.FrameState;
import net.minecraftforge.client.render.state.backend.FrameStates;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A recorded draw remembers which class of thing it draws.
 *
 * <p><b>Why record it instead of deriving it.</b> The stage is a property of the call site - the game was inside
 * {@code RenderGlobal.renderEntities}, or inside the translucent layer's loop - and that is gone by the time the frame
 * is replayed. Two draws with byte-identical state can be an entity and a block; only who issued them says which.</p>
 */
class DrawStageTest {

    private static final int GL_QUADS = 7;

    @BeforeEach
    void selectANonGlBackend() {
        NonGlTestBackend.select();
        FrameDraws.beginCollecting();
    }

    @AfterEach
    void restore() {
        FrameDraws.drain();
        while (RenderStages.current() != RenderStages.UNKNOWN) {
            RenderStages.exit();
        }
        NonGlTestBackend.restore();
    }

    private static FrameState state() {
        FrameState current = FrameStates.forNonGl();
        assertNotNull(current, "the test selected a non-GL backend");
        return current;
    }

    private static ByteBuffer quad(float x, float y, int stride) {
        ByteBuffer data = ByteBuffer.allocateDirect(4 * stride).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 4; i++) {
            int base = i * stride;
            data.putFloat(base, x + (i & 1));
            data.putFloat(base + 4, y + ((i >> 1) & 1));
            data.putFloat(base + 8, 0.0F);
        }
        return data;
    }

    private static void record(float x) {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.BLOCK);
        FrameDraws.record(layout, GL_QUADS, 4, quad(x, 0.0F, layout.stride()), DrawState.current());
    }

    @Test
    void aDrawOutsideEveryStageIsUnknown() {
        record(0.0F);

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(1, ops.size());
        assertEquals(RenderStages.UNKNOWN, ops.get(0).stage(),
                "a draw from a mod's own code path belongs to no vanilla stage, and says so");
    }

    @Test
    void aDrawTakesTheStageItsCallSiteEntered() {
        RenderStages.enter(RenderStages.ENTITIES);
        try {
            record(0.0F);
        } finally {
            RenderStages.exit();
        }

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(1, ops.size());
        assertEquals(RenderStages.ENTITIES, ops.get(0).stage());
    }

    @Test
    void foldingDoesNotCrossAStageBoundary() {
        // Identical state, identical geometry, two different stages: one entity and one GUI quad. Folding them would
        // erase the only record of which was which, so the fold has to be refused.
        RenderStages.enter(RenderStages.ENTITIES);
        try {
            record(0.0F);
        } finally {
            RenderStages.exit();
        }
        RenderStages.enter(RenderStages.GUI);
        try {
            record(0.0F);
        } finally {
            RenderStages.exit();
        }

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(2, ops.size(), "the boundary is part of the operation's identity: " + ops);
        assertEquals(RenderStages.ENTITIES, ops.get(0).stage());
        assertEquals(RenderStages.GUI, ops.get(1).stage());
    }

    @Test
    void aTerrainLayerNamesItsStageFromTheLayer() {
        // BlockRenderLayer ordinals, in the order the game draws them.
        assertEquals(RenderStages.TERRAIN_SOLID, new FrameDraws.TerrainLayer(0, new float[16]).stage());
        assertEquals(RenderStages.TERRAIN_CUTOUT_MIPPED, new FrameDraws.TerrainLayer(1, new float[16]).stage());
        assertEquals(RenderStages.TERRAIN_CUTOUT, new FrameDraws.TerrainLayer(2, new float[16]).stage());
        assertEquals(RenderStages.TERRAIN_TRANSLUCENT, new FrameDraws.TerrainLayer(3, new float[16]).stage());
        assertEquals(RenderStages.UNKNOWN, new FrameDraws.TerrainLayer(9, new float[16]).stage(),
                "a layer this renderer has no name for is not invented as one");
    }

    @Test
    void theOperationsThatAreNotDrawsHaveNoStage() {
        // A target bind, a copy and a clear are not visual classes; they are what the frame does around them.
        float[] color = {0.0F, 0.0F, 0.0F, 1.0F};
        int[] scissor = {0, 0, 1, 1};
        assertTrue(FrameDraws.recordClear(0x4000, color, 1.0, 0, false, scissor));
        assertTrue(FrameDraws.recordTargetBind(0, 320, 240, true));

        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(2, ops.size());
        assertEquals(RenderStages.UNKNOWN, ops.get(0).stage());
        assertEquals(RenderStages.UNKNOWN, ops.get(1).stage());
    }
}
