package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiScaleTest {
    @Test
    void integerScaleMapsExactly() {
        GuiScale.PixelRect rect = GuiScale.toPixels(1920, 1080, 640, 360, 10.0f, 20.0f, 30.0f, 40.0f);
        assertEquals(new GuiScale.PixelRect(30, 60, 90, 120), rect);
    }

    @Test
    void fractionalScaleRoundsOutwards() {
        GuiScale.PixelRect rect = GuiScale.toPixels(1000, 1000, 300, 300, 1.0f, 1.0f, 1.0f, 1.0f);
        assertEquals(new GuiScale.PixelRect(3, 3, 4, 4), rect);
    }

    @Test
    void clipsAgainstTheViewport() {
        GuiScale.PixelRect rect = GuiScale.toPixels(100, 100, 100, 100, -10.0f, -10.0f, 30.0f, 30.0f);
        assertEquals(new GuiScale.PixelRect(0, 0, 20, 20), rect);
    }

    @Test
    void returnsEmptyForZeroOrFullyClippedRectangles() {
        assertTrue(GuiScale.toPixels(100, 100, 100, 100, 10.0f, 10.0f, 0.0f, 5.0f).isEmpty());
        assertTrue(GuiScale.toPixels(100, 100, 100, 100, 200.0f, 0.0f, 10.0f, 10.0f).isEmpty());
    }

    @Test
    void rejectsNegativeLogicalDimensions() {
        assertThrows(IllegalArgumentException.class,
                () -> GuiScale.toPixels(100, 100, 100, 100, 0.0f, 0.0f, -1.0f, 1.0f));
    }

    @Test
    void pixelRectanglesIntersectByValue() {
        GuiScale.PixelRect first = new GuiScale.PixelRect(0, 0, 100, 100);
        GuiScale.PixelRect second = new GuiScale.PixelRect(50, 50, 100, 100);
        assertEquals(new GuiScale.PixelRect(50, 50, 50, 50), first.intersect(second));
        assertTrue(first.intersect(new GuiScale.PixelRect(200, 200, 10, 10)).isEmpty());
    }
}
