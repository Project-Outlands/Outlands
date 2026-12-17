package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlTextureUploadsTest {

    @Test
    void regionValidationUsesTopLeftApiCoordinates() {
        TextureDesc desc = TextureDesc.of(4, 3, TextureFormat.RGBA8_UNORM);
        GlTextureUploads.Region region = GlTextureUploads.region(desc, 0, 1, 1, 2, 1);

        assertEquals(1, region.x());
        assertEquals(1, region.y());
        assertEquals(2, region.width());
        assertEquals(1, region.height());
        assertEquals(1, GlTextureUploads.glY(desc, region), "API y=1 in a three-row texture is GL y=1");
        assertEquals(2, GlTextureUploads.glY(desc, GlTextureUploads.region(desc, 0, 0, 0, 1, 1)),
                "the API's top row is the GL texture's top row");
        assertEquals(8, GlTextureUploads.expectedBytes(desc, region));
    }

    @Test
    void invalidRegionsAreRejectedBeforeAnyGlCall() {
        TextureDesc desc = TextureDesc.of(4, 3, TextureFormat.R8_UNORM);

        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, -1, 0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 0, -1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 3, 0, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 0, 2, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 0, 0, 0, 1));
        assertThrows(UnsupportedOperationException.class, () -> GlTextureUploads.region(desc, 1, 0, 0, 1, 1));
    }

    @Test
    void rowsAreFlippedWithoutChangingTheCallerBuffer() {
        TextureDesc desc = TextureDesc.of(2, 2, TextureFormat.R8_UNORM);
        GlTextureUploads.Region region = GlTextureUploads.whole(desc, 0);
        ByteBuffer source = ByteBuffer.wrap(new byte[] {1, 2, 3, 4});

        ByteBuffer flipped = GlTextureUploads.flipRows(source, region, desc);
        byte[] bytes = new byte[4];
        flipped.get(bytes);

        assertArrayEquals(new byte[] {3, 4, 1, 2}, bytes);
        assertEquals(0, source.position(), "the upload buffer belongs to the caller");
    }

    @Test
    void aShortRegionUploadIsRejected() {
        TextureDesc desc = TextureDesc.of(2, 2, TextureFormat.RGBA8_UNORM);
        GlTextureUploads.Region region = GlTextureUploads.region(desc, 0, 0, 0, 1, 1);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> GlTextureUploads.flipRows(ByteBuffer.allocate(3), region, desc));

        assertTrue(failure.getMessage().contains("expected 4"));
    }
}
