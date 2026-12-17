package net.minecraftforge.client.render.vertex;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
    }
}
