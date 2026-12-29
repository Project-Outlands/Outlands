package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiClipTest {
    @Test
    void emptyClipContainsNothing() {
        GuiClip clip = new GuiClip();
        assertTrue(clip.isEmpty());
        assertFalse(clip.contains(0.0f, 0.0f));
    }

    @Test
    void nestedClipsIntersect() {
        GuiClip clip = new GuiClip();
        clip.push(0.0f, 0.0f, 100.0f, 100.0f);
        clip.push(50.0f, 50.0f, 100.0f, 100.0f);
        assertEquals(50.0f, clip.left());
        assertEquals(50.0f, clip.top());
        assertEquals(50.0f, clip.width());
        assertEquals(50.0f, clip.height());
        assertTrue(clip.contains(75.0f, 75.0f));
        assertFalse(clip.contains(25.0f, 75.0f));
    }

    @Test
    void disjointClipBecomesEmptyAndPopRestoresParent() {
        GuiClip clip = new GuiClip();
        clip.push(0.0f, 0.0f, 100.0f, 100.0f);
        clip.push(200.0f, 200.0f, 10.0f, 10.0f);
        assertTrue(clip.isEmpty());
        clip.pop();
        assertFalse(clip.isEmpty());
        assertEquals(100.0f, clip.width());
    }

    @Test
    void convertsCurrentClipToPhysicalPixels() {
        GuiClip clip = new GuiClip();
        clip.push(50.0f, 50.0f, 50.0f, 50.0f);
        assertEquals(new GuiScale.PixelRect(100, 100, 100, 100),
                clip.toPixels(200, 200, 100, 100));
    }

    @Test
    void underflowAndNegativeSizesFailByName() {
        GuiClip clip = new GuiClip();
        assertThrows(IllegalStateException.class, clip::pop);
        assertThrows(IllegalArgumentException.class, () -> clip.push(0.0f, 0.0f, -1.0f, 1.0f));
    }
}
