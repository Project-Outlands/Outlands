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
    void coreVertexInputsAreImmutableAndHavePortableNames() {
        VertexFormat source = new VertexFormat(DefaultVertexFormats.POSITION_TEX_COLOR);
        VertexLayout layout = VertexLayout.of(source);
        source.clear();

        assertEquals(24, layout.stride());
        assertEquals(3, layout.shaderAttributes().size());
        assertEquals(layout.attributes(), layout.shaderAttributes());
        assertThrows(UnsupportedOperationException.class, () -> layout.attributes().clear());
        assertThrows(UnsupportedOperationException.class, () -> layout.shaderAttributes().clear());
        assertInput(layout, 0, "position", 0, 3, VertexFormatElement.EnumType.FLOAT, false);
        assertInput(layout, 1, "uv0", 12, 2, VertexFormatElement.EnumType.FLOAT, false);
        assertInput(layout, 2, "color", 20, 4, VertexFormatElement.EnumType.UBYTE, true);
    }

    private static void assertInput(VertexLayout layout, int index, String name, int offset, int count,
                                    VertexFormatElement.EnumType type, boolean normalized) {
        VertexLayout.Attribute attribute = layout.shaderAttributes().get(index);
        assertEquals(name, VertexLayout.attributeName(attribute));
        assertEquals(offset, attribute.offset());
        assertEquals(count, attribute.count());
        assertEquals(type, attribute.type());
        assertEquals(normalized, attribute.normalized());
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
