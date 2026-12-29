package net.minecraftforge.client.render.vertex;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VertexLayoutTest {

    @Test
    void namesAndLocationsAreStableAcrossBackends() {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION_TEX_COLOR);

        assertEquals("position", VertexLayout.attributeName(layout.attributes().get(0)));
        assertEquals(0, VertexLayout.glAttributeLocation(layout.attributes().get(0)));
        assertEquals("uv0", VertexLayout.attributeName(layout.attributes().get(1)));
        assertEquals(3, VertexLayout.glAttributeLocation(layout.attributes().get(1)));
        assertEquals("color", VertexLayout.attributeName(layout.attributes().get(2)));
        assertEquals(1, VertexLayout.glAttributeLocation(layout.attributes().get(2)));

        VertexLayout.Attribute color = layout.attributes().get(2);
        assertEquals(20, color.offset(), "POSITION_TEX_COLOR stores colour after three floats and two floats");
        assertEquals(4, color.count());
        assertEquals(VertexFormatElement.EnumType.UBYTE, color.type());
        assertTrue(color.normalized(), "COLOR_4UB is normalised");
        assertEquals("R8G8B8A8_UNORM", color.vulkanFormat(), "colour memory is RGBA, not BGRA");
        assertEquals((1L << 0) | (1L << 1) | (1L << 3), layout.glAttributeMask());
        assertEquals((1L << 0) | (1L << 3),
                VertexLayout.of(DefaultVertexFormats.POSITION_TEX).glAttributeMask(),
                "a layout without colour must not leave the previous colour array enabled");
    }

    @Test
    void aFormatThatDeclaresOneAttributeTwiceIsRefused() {
        VertexFormat twice = new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.TEX_2F)
                .addElement(DefaultVertexFormats.TEX_2F);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> VertexLayout.of(twice));

        assertTrue(failure.getMessage().contains("uv0"), failure.getMessage());
    }

    @Test
    void paddingIsNotAnAttributeAndMayRepeat() {
        VertexFormat padded = new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.PADDING_1B)
                .addElement(DefaultVertexFormats.PADDING_1B);

        VertexLayout layout = VertexLayout.of(padded);

        assertEquals(1, layout.shaderAttributes().size());
    }
}
