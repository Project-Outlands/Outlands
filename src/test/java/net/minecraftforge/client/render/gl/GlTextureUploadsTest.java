package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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
        assertEquals(1, GlTextureUploads.glY(desc, region), "API y=1 is uploaded at GL y=1");
        assertEquals(0, GlTextureUploads.glY(desc, GlTextureUploads.region(desc, 0, 0, 0, 1, 1)),
                "the API's top row is the GL texture's top row");
        assertEquals(8, GlTextureUploads.expectedBytes(desc, region));
    }

    @Test
    void wholeUploadsUseTheAddressedMipLevelDimensions() {
        TextureDesc desc = TextureDesc.of(8, 4, TextureFormat.RGBA8_UNORM);

        assertEquals(8, GlTextureUploads.whole(desc, 0).width());
        assertEquals(4, GlTextureUploads.whole(desc, 0).height());
        assertEquals(4, GlTextureUploads.whole(desc, 1).width());
        assertEquals(2, GlTextureUploads.whole(desc, 1).height());
        assertEquals(2, GlTextureUploads.whole(desc, 2).width());
        assertEquals(1, GlTextureUploads.whole(desc, 2).height());
        assertEquals(1, GlTextureUploads.whole(desc, 3).width());
        assertEquals(1, GlTextureUploads.whole(desc, 3).height());
        assertEquals(32, GlTextureUploads.expectedBytes(desc, GlTextureUploads.whole(desc, 1)));
    }

    @Test
    void regionValidationUsesTheAddressedMipLevelDimensions() {
        TextureDesc desc = TextureDesc.of(8, 4, TextureFormat.RGBA8_UNORM);
        GlTextureUploads.Region region = GlTextureUploads.region(desc, 1, 1, 0, 2, 1);

        assertEquals(0, GlTextureUploads.glY(desc, region), "level one is two rows high and API y=0 stays y=0");
        assertEquals(0, GlTextureUploads.glY(desc, GlTextureUploads.region(desc, 2, 0, 0, 1, 1)),
                "level two is one row high");
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 1, 3, 0, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 2, 0, 1, 1, 1));
    }

    @Test
    void invalidLevelsAreRejectedBeforeAnyGlCall() {
        TextureDesc desc = TextureDesc.of(4, 3, TextureFormat.R8_UNORM);

        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, -1, 0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 0, -1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 3, 0, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 0, 2, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, 0, 0, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.region(desc, -1, 0, 0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.whole(desc, 3));
    }

    @Test
    void physicalMipChainsStopAtOneTexel() {
        assertEquals(0, GlTextureUploads.physicalMaxLevel(1, 1));
        assertEquals(1, GlTextureUploads.physicalMaxLevel(2, 2));
        assertEquals(2, GlTextureUploads.physicalMaxLevel(3, 5));
        assertEquals(3, GlTextureUploads.physicalMaxLevel(8, 4));
    }

    @Test
    void samplerRangesSelectFiltersAndClampToThePhysicalChain() {
        SamplerDesc nearestMipped = new SamplerDesc(SamplerDesc.Filter.NEAREST, SamplerDesc.Filter.NEAREST,
                SamplerDesc.Wrap.CLAMP, SamplerDesc.Wrap.CLAMP, new SamplerDesc.MipRange(0, 2));
        TextureDesc nearestDesc = TextureDesc.of(8, 4, TextureFormat.RGBA8_UNORM).withSampler(nearestMipped);

        assertDoesNotThrow(() -> GlTextureUploads.validateSampler(nearestDesc));
        assertEquals(GL11.GL_NEAREST_MIPMAP_NEAREST, GlTextureUploads.glMinFilter(nearestMipped));
        assertEquals(0, GlTextureUploads.sampledBaseLevel(nearestDesc));
        assertEquals(2, GlTextureUploads.sampledMaxLevel(nearestDesc));

        SamplerDesc linearMipped = new SamplerDesc(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.LINEAR,
                SamplerDesc.Wrap.CLAMP, SamplerDesc.Wrap.CLAMP, new SamplerDesc.MipRange(1, Integer.MAX_VALUE));
        TextureDesc linearDesc = TextureDesc.of(8, 4, TextureFormat.RGBA8_UNORM).withSampler(linearMipped);

        assertEquals(GL11.GL_LINEAR_MIPMAP_LINEAR, GlTextureUploads.glMinFilter(linearMipped));
        assertEquals(1, GlTextureUploads.sampledBaseLevel(linearDesc));
        assertEquals(3, GlTextureUploads.sampledMaxLevel(linearDesc));

        TextureDesc tooSmall = TextureDesc.of(2, 2, TextureFormat.RGBA8_UNORM).withSampler(
                new SamplerDesc(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.LINEAR,
                        SamplerDesc.Wrap.CLAMP, SamplerDesc.Wrap.CLAMP, new SamplerDesc.MipRange(2, 2)));
        assertThrows(IllegalArgumentException.class, () -> GlTextureUploads.validateSampler(tooSmall));
    }

    @Test
    void clampUsesEdgeClampForNonPowerOfTwoTextures() {
        assertEquals(GL12.GL_CLAMP_TO_EDGE, GlTextureUploads.glWrap(SamplerDesc.Wrap.CLAMP));
        assertEquals(GL11.GL_REPEAT, GlTextureUploads.glWrap(SamplerDesc.Wrap.REPEAT));
        assertEquals(GL14.GL_MIRRORED_REPEAT, GlTextureUploads.glWrap(SamplerDesc.Wrap.MIRRORED_REPEAT));
    }

    @Test
    void nonMipmappedSamplersKeepTheirOriginalFilters() {
        assertEquals(GL11.GL_NEAREST, GlTextureUploads.glMinFilter(SamplerDesc.NEAREST));
        SamplerDesc linear = new SamplerDesc(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.NEAREST,
                SamplerDesc.Wrap.CLAMP, SamplerDesc.Wrap.CLAMP, null);
        TextureDesc desc = TextureDesc.of(4, 4, TextureFormat.RGBA8_UNORM).withSampler(linear);

        assertEquals(GL11.GL_LINEAR, GlTextureUploads.glMinFilter(linear));
        assertEquals(0, GlTextureUploads.sampledBaseLevel(desc));
        assertEquals(0, GlTextureUploads.sampledMaxLevel(desc));
    }

    @Test
    void rowsStayTopFirstWithoutChangingTheCallerBuffer() {
        TextureDesc desc = TextureDesc.of(2, 2, TextureFormat.R8_UNORM);
        GlTextureUploads.Region region = GlTextureUploads.whole(desc, 0);
        ByteBuffer source = ByteBuffer.wrap(new byte[] {1, 2, 3, 4});

        ByteBuffer rows = GlTextureUploads.validatedRows(source, region, desc);
        byte[] bytes = new byte[4];
        rows.get(bytes);

        assertArrayEquals(new byte[] {1, 2, 3, 4}, bytes);
        assertEquals(0, source.position(), "the upload buffer belongs to the caller");
    }

    @Test
    void rowsStayTopFirstWithinEachMipLevel() {
        TextureDesc desc = TextureDesc.of(8, 4, TextureFormat.R8_UNORM);
        GlTextureUploads.Region region = GlTextureUploads.whole(desc, 1);
        ByteBuffer source = ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5, 6, 7, 8});

        ByteBuffer rows = GlTextureUploads.validatedRows(source, region, desc);
        byte[] bytes = new byte[8];
        rows.get(bytes);

        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, bytes);
        assertEquals(0, source.position(), "the upload buffer belongs to the caller");
    }

    @Test
    void aShortRegionUploadIsRejected() {
        TextureDesc desc = TextureDesc.of(2, 2, TextureFormat.RGBA8_UNORM);
        GlTextureUploads.Region region = GlTextureUploads.region(desc, 0, 0, 0, 1, 1);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> GlTextureUploads.validatedRows(ByteBuffer.allocate(3), region, desc));

        assertTrue(failure.getMessage().contains("expected 4"));
    }
}
