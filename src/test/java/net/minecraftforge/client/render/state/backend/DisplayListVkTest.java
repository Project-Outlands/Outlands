package net.minecraftforge.client.render.state.backend;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraftforge.client.render.NonGlTestBackend;
import net.minecraftforge.client.render.vertex.FrameDraws;
import net.minecraftforge.client.render.vertex.VertexLayout;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Recording a display list without drawing it.
 *
 * <p>This is the property that lets the sky and cloud lists be built during startup: recording must not need a
 * frame. The replay is the part that does, and it says so.</p>
 */
class DisplayListVkTest {

    private static final int GL_COMPILE = 4864;
    private static final int GL_QUADS = 7;

    private static ByteBuffer vertices(int quadCount) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(quadCount * 4 * DefaultVertexFormats.BLOCK.getSize());
        for (int i = 0; i < buffer.capacity(); i++) {
            buffer.put((byte) i);
        }
        buffer.position(0);
        return buffer;
    }

    @Test
    void recordingKeepsTheDrawsAndDoesNotNeedAFrame() {
        DisplayListVk lists = new DisplayListVk();
        int id = lists.generate(1);

        lists.begin(id, GL_COMPILE);
        assertTrue(lists.capture(VertexLayout.of(DefaultVertexFormats.BLOCK), GL_QUADS, 8, vertices(2)),
                "a draw while recording is consumed");
        lists.end();

        assertEquals(1, lists.drawCount(id));
        assertNull(lists.recording(), "end() closes the recording");
    }

    @Test
    void replaySaysWhatIsMissingInsteadOfDrawingNothing() {
        DisplayListVk lists = new DisplayListVk();
        int id = lists.generate(1);
        lists.begin(id, GL_COMPILE);
        lists.capture(VertexLayout.of(DefaultVertexFormats.BLOCK), GL_QUADS, 4, vertices(1));
        lists.capture(VertexLayout.of(DefaultVertexFormats.BLOCK), GL_QUADS, 4, vertices(1));
        lists.end();

        UnsupportedOperationException thrown =
                assertThrows(UnsupportedOperationException.class, () -> lists.call(id));
        // Consecutive quads are consolidated into a single draw of 8 vertices
        assertTrue(thrown.getMessage().contains("1 draws"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("8 vertices"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("frame"), thrown.getMessage());
    }

    @Test
    void consolidationMergesMultipleQuadsIntoSingleDraw() {
        DisplayListVk lists = new DisplayListVk();
        int id = lists.generate(1);
        lists.begin(id, GL_COMPILE);
        // 6 quads like a ModelBox cube
        for (int i = 0; i < 6; i++) {
            lists.capture(VertexLayout.of(DefaultVertexFormats.BLOCK), GL_QUADS, 4, vertices(1));
        }
        lists.end();

        assertEquals(1, lists.drawCount(id), "6 quads of same layout must be consolidated into 1 draw");
    }

    @Test
    void aRangeOfListsGetsConsecutiveNames() {
        DisplayListVk lists = new DisplayListVk();
        int first = lists.generate(3);
        int next = lists.generate(1);

        assertEquals(first + 3, next, "names are handed out without reuse");
        for (int i = 0; i < 3; i++) {
            assertEquals(0, lists.drawCount(first + i));
        }
    }

    @Test
    void nestingAndUnbalancedCallsAreLoud() {
        DisplayListVk lists = new DisplayListVk();
        int id = lists.generate(1);

        assertThrows(IllegalStateException.class, lists::end, "end without begin");
        lists.begin(id, GL_COMPILE);
        assertThrows(IllegalStateException.class, () -> lists.begin(id, GL_COMPILE), "GL forbids nesting");
        lists.end();
        assertDoesNotThrow(() -> lists.call(id + 99), "calling a list never generated is a no-op");
    }

    @Test
    void captureOutsideRecordingIsDeclined() {
        DisplayListVk lists = new DisplayListVk();
        // Returning false rather than throwing is what lets the stream backend fall through to its normal path.
        assertTrue(!lists.capture(VertexLayout.of(DefaultVertexFormats.BLOCK), GL_QUADS, 4, vertices(1)));
    }

    @Test
    void replayRecordsTheDrawsAgainWhenAFrameIsCollecting() {
        // The replay takes its state from the frame at call time, which is GL's rule: the list bakes the vertices
        // and not the matrix. So this needs a backend that has a frame state at all.
        net.minecraftforge.client.render.NonGlTestBackend.select();
        DisplayListVk lists = new DisplayListVk();
        int id = lists.generate(1);
        lists.begin(id, GL_COMPILE);
        lists.capture(VertexLayout.of(DefaultVertexFormats.BLOCK), GL_QUADS, 4, vertices(1));
        lists.end();

        FrameDraws.beginCollecting();
        try {
            lists.call(id);
            var recorded = FrameDraws.drain();
            assertEquals(1, recorded.size(), "the replay put one draw into the frame");
            FrameDraws.Draw draw = (FrameDraws.Draw) recorded.get(0);
            assertEquals(4, draw.vertexCount(), "with the vertex count the list was compiled with");
            assertEquals(GL_QUADS, draw.mode());
            assertEquals(VertexLayout.of(DefaultVertexFormats.BLOCK), draw.layout());
        } finally {
            if (FrameDraws.isCollecting()) {
                FrameDraws.drain();
            }
            net.minecraftforge.client.render.NonGlTestBackend.restore();
        }
    }

    @Test
    void aGeneratedButNeverCompiledListIsEmptyRatherThanMissing() {
        DisplayListVk lists = new DisplayListVk();
        int id = lists.generate(1);

        // GL treats an uncompiled name as an empty list. Reporting it as "holds 0 draws, needs a frame" would
        // send whoever reads the log looking for a frame that is not the problem.
        assertDoesNotThrow(() -> lists.call(id));
    }

    @Test
    void deletingRemovesTheList() {
        DisplayListVk lists = new DisplayListVk();
        int id = lists.generate(2);
        lists.begin(id, GL_COMPILE);
        lists.capture(VertexLayout.of(DefaultVertexFormats.BLOCK), GL_QUADS, 4, vertices(1));
        lists.end();

        lists.delete(id, 2);
        assertEquals(0, lists.drawCount(id));
        assertDoesNotThrow(() -> lists.call(id));
    }

    /** The colour attribute's offset in the canonical layout, which is what a replay rewrites. */
    private static int colorOffset(VertexLayout layout) {
        for (VertexLayout.Attribute attribute : layout.attributes()) {
            if (attribute.usage() == VertexFormatElement.EnumUsage.COLOR) {
                return attribute.offset();
            }
        }
        throw new IllegalStateException("the canonical layout has no colour attribute");
    }

    private static int[] coloursOf(FrameDraws.Draw draw) {
        VertexLayout layout = draw.layout();
        int at = colorOffset(layout);
        int stride = layout.stride();
        int[] out = new int[draw.vertexCount() * 4];
        for (int vertex = 0; vertex < draw.vertexCount(); vertex++) {
            for (int channel = 0; channel < 4; channel++) {
                out[vertex * 4 + channel] = draw.vertices()[vertex * stride + at + channel] & 0xFF;
            }
        }
        return out;
    }

    /**
     * A list replayed under another colour takes that colour, which is what GL does.
     *
     * <p>GL replays a list's commands, so a vertex inside it takes the colour that is current when the list is
     * called. Recording the bytes bakes in the colour that was current while it was compiled, and Betweenlands' sky
     * shows the difference: it sets a translucent black and calls its sky dome, and the three fog layers over the
     * rift came out four to six times too opaque - enough to erase the rift's content.</p>
     */
    @Test
    void aReplayTakesTheColourThatIsCurrentWhenItIsCalled() {
        NonGlTestBackend.select();
        FrameDraws.beginCollecting();
        try {
            DisplayListVk lists = (DisplayListVk) DisplayLists.instance();
            int id = lists.generate(1);
            lists.begin(id, GL_COMPILE);
            lists.capture(layout(), GL_QUADS, 4, vertices(1));
            lists.end();

            FrameState state = FrameStates.forNonGl();
            assertNotNull(state, "the test selected a non-GL backend");
            state.color(0.0F, 0.0F, 0.0F, 0.25F);
            lists.call(id);

            List<FrameDraws.Operation> ops = FrameDraws.drain();
            assertEquals(1, ops.size(), "expected one replayed draw, got " + ops);
            int[] colours = coloursOf((FrameDraws.Draw) ops.get(0));
            for (int vertex = 0; vertex < 4; vertex++) {
                assertEquals(0, colours[vertex * 4], "red");
                assertEquals(0, colours[vertex * 4 + 1], "green");
                assertEquals(0, colours[vertex * 4 + 2], "blue");
                assertEquals(64, colours[vertex * 4 + 3], "alpha, 0.25 as a byte");
            }
        } finally {
            NonGlTestBackend.restore();
        }
    }

    /** The one case that must not be recoloured: a list that called {@code glColor} itself chose those colours. */
    @Test
    void aListThatSetsItsOwnColourKeepsIt() {
        NonGlTestBackend.select();
        FrameDraws.beginCollecting();
        try {
            DisplayListVk lists = (DisplayListVk) DisplayLists.instance();
            FrameState state = FrameStates.forNonGl();
            assertNotNull(state, "the test selected a non-GL backend");
            int id = lists.generate(1);
            lists.begin(id, GL_COMPILE);
            state.color(1.0F, 0.0F, 0.0F, 1.0F);
            lists.capture(layout(), GL_QUADS, 4, vertices(1));
            lists.end();

            // The colour the list chose is now behind us; the replay must not overwrite it with this one.
            state.color(0.0F, 0.0F, 0.0F, 0.25F);
            lists.call(id);

            List<FrameDraws.Operation> ops = FrameDraws.drain();
            assertEquals(1, ops.size(), "expected one replayed draw, got " + ops);
            int[] colours = coloursOf((FrameDraws.Draw) ops.get(0));
            // The stored bytes are 0, 1, 2, ... so vertex n's colour is (12 + 28n, 13 + 28n, 14 + 28n, 15 + 28n).
            for (int vertex = 0; vertex < 4; vertex++) {
                assertEquals(12 + 28 * vertex, colours[vertex * 4],
                        "the recorded red survives; colours=" + java.util.Arrays.toString(colours));
                assertEquals(15 + 28 * vertex, colours[vertex * 4 + 3],
                        "the recorded alpha survives; colours=" + java.util.Arrays.toString(colours));
            }
        } finally {
            NonGlTestBackend.restore();
        }
    }

    private static VertexLayout layout() {
        return VertexLayout.of(DefaultVertexFormats.BLOCK);
    }
}
