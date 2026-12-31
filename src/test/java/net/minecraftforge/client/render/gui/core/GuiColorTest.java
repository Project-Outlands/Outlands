package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class GuiColorTest {
    @Test
    void packsArgbChannels() {
        assertEquals(0x12345678, GuiColor.argb(0x12, 0x34, 0x56, 0x78));
        assertEquals(0x12, GuiColor.alpha(0x12345678));
        assertEquals(0x34, GuiColor.red(0x12345678));
        assertEquals(0x56, GuiColor.green(0x12345678));
        assertEquals(0x78, GuiColor.blue(0x12345678));
    }

    @Test
    void writesRgbaByteOrder() {
        byte[] bytes = new byte[4];
        GuiColor.writeRGBA(bytes, 0, 0x12345678);
        assertArrayEquals(new byte[]{0x34, 0x56, 0x78, 0x12}, bytes);

        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(4);
        GuiColor.writeRGBA(buffer, 0x12345678);
        buffer.flip();
        assertArrayEquals(new byte[]{0x34, 0x56, 0x78, 0x12}, buffer.array());
    }

    @Test
    void replacesAlphaAndConvertsLegacyBgr() {
        assertEquals(0xAB345678, GuiColor.withAlpha(0x12345678, 0xAB));
        assertEquals(0x332211, GuiColor.fromBgr(0x00112233));
    }

    @Test
    void rgbOnlyValuesAreTransparentUntilMadeOpaque() {
        // The failure this guards against: an 0xRRGGBB literal is a fully transparent color, not an opaque one.
        assertEquals(0, GuiColor.alpha(0xFFFFFF));
        assertEquals(0xFFFFFFFF, GuiColor.opaque(0xFFFFFF));
        assertEquals(0xFF123456, GuiColor.opaque(0x123456));
        assertEquals(0xFF123456, GuiColor.opaque(0x00123456));
        assertEquals(0xFF, GuiColor.alpha(GuiColor.opaque(0x123456)));
    }
}
