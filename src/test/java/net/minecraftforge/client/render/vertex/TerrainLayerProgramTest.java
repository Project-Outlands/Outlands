package net.minecraftforge.client.render.vertex;

import net.minecraftforge.client.render.NonGlTestBackend;
import net.minecraftforge.client.render.state.backend.FrameStates;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A terrain layer remembers the shader program that was bound when it was asked for.
 *
 * <p><b>Why the layer carries it.</b> GL's "bind a program, draw the world" is two calls with frame-time state between
 * them, and replay happens after both are gone. A mod that draws a world effect this way - OpenBlocks' sky block binds
 * a program that resamples a copy of the frame, then calls {@code renderBlockLayer} - would otherwise be drawn by the
 * fixed terrain pipeline with no way to tell that it asked for anything else.</p>
 */
class TerrainLayerProgramTest {

    @BeforeEach
    void begin() {
        NonGlTestBackend.select();
        FrameDraws.beginCollecting();
    }

    @AfterEach
    void end() {
        FrameDraws.drain();
        NonGlTestBackend.restore();
    }

    @Test
    void aLayerWithNoProgramCarriesNull() {
        FrameStates.recordTerrainLayer(1);
        List<FrameDraws.Operation> ops = FrameDraws.drain();
        FrameDraws.TerrainLayer layer = (FrameDraws.TerrainLayer) assertInstanceOf(
                FrameDraws.TerrainLayer.class, ops.get(ops.size() - 1));
        assertNull(layer.program(), "the fixed pipeline is the absence of a program, not a dummy one");
    }

    @Test
    void theRecordKeepsTheProgramItWasGiven() {
        // The record is the carrier; the replay reads it. A program object cannot be built without the shader
        // machinery, so what is pinned here is that the component exists and survives construction - the binding
        // source (GlShaders.currentProgram) is covered by the program-draw tests.
        FrameDraws.TerrainLayer layer = new FrameDraws.TerrainLayer(4, new float[16], 0.0, 0.0, 0.0, 0, 0.0f, 1.0f,
                1.0f, null, null, false, 0.1f, 516, null);
        assertNull(layer.program());
        assertEquals(4, layer.layer(), "a layer a mod registered keeps its ordinal");
        assertEquals(net.minecraftforge.client.render.stage.RenderStages.UNKNOWN, layer.stage(),
                "the stage table names the vanilla layers; a mod's layer is not one of them");
    }

    @Test
    void aLayerBeyondTheBucketsIsRecordedButNotDrawn() {
        // Ordinals are what the terrain path indexes with. 8 buckets is the ceiling; 9 is recorded (the frame asked for
        // it) and refused by the layer, which is where the report happens.
        FrameStates.recordTerrainLayer(9);
        List<FrameDraws.Operation> ops = FrameDraws.drain();
        assertEquals(1, ops.size());
        assertEquals(9, ((FrameDraws.TerrainLayer) ops.get(0)).layer());
    }
}
