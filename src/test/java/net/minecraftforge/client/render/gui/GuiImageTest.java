package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.render.api.UnsupportedCapability;
import net.minecraftforge.client.render.testing.RecordingRenderApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GuiImageTest {

    @AfterEach
    void uninstall() {
        RenderApis.uninstall();
    }

    @Test
    void fromImageUploadsRgbaTopRowFirst() {
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE);
        RenderApis.install(api);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xFF102030);
        image.setRGB(1, 0, 0x80405060);
        image.setRGB(0, 1, 0x00FFFFFF);
        image.setRGB(1, 1, 0xFF000000);

        GuiImage result = GuiImage.fromImage(image);

        assertEquals(1, api.textures.size());
        RecordingRenderApi.RecordingTexture texture = api.textures.get(0);
        assertEquals(2, texture.desc.width());
        assertEquals(2, texture.desc.height());
        assertEquals(TextureFormat.RGBA8_UNORM, texture.desc.format());
        assertEquals(SamplerDesc.NEAREST, texture.desc.sampler());
        assertEquals(1, texture.uploads.size());
        assertEquals(0, texture.uploads.get(0).level());
        assertArrayEquals(new byte[] {
                0x10, 0x20, 0x30, (byte) 0xFF, 0x40, 0x50, 0x60, (byte) 0x80,
                (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x00, 0x00, 0x00, 0x00, (byte) 0xFF,
        }, texture.uploads.get(0).bytes());
        assertSame(texture, result.texture());
        assertEquals(2, result.width());
        assertEquals(2, result.height());
    }

    @Test
    void anImageFromAFileIsOwnedByItsWrapper() {
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE);
        RenderApis.install(api);
        GuiImage image = GuiImage.fromImage(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB));

        image.close();
        image.close();

        assertEquals(1, api.textures.get(0).closes);
    }

    @Test
    void theSamplerIsCarriedIntoTheTexture() {
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE);
        RenderApis.install(api);

        GuiImage.fromImage(new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), SamplerDesc.LINEAR_MIPPED);

        assertEquals(SamplerDesc.LINEAR_MIPPED, api.textures.get(0).desc.sampler());
    }

    @Test
    void aMipmappedSamplerGetsTheLevelsItCanRead() {
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE);
        RenderApis.install(api);

        GuiImage.fromImage(new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), SamplerDesc.LINEAR_MIPPED);

        RecordingRenderApi.RecordingTexture texture = api.textures.get(0);
        assertEquals(List.of(0, 1, 2), texture.levels());
        assertEquals(4 * 4 * 4, texture.uploads.get(0).bytes().length);
        assertEquals(2 * 2 * 4, texture.uploads.get(1).bytes().length);
        assertEquals(1 * 1 * 4, texture.uploads.get(2).bytes().length);
    }

    @Test
    void theSamplerDecidesHowManyLevelsAnImageGets() {
        RecordingRenderApi api = new RecordingRenderApi(CapabilityGroup.CORE);
        RenderApis.install(api);
        SamplerDesc twoLevels = new SamplerDesc(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.LINEAR,
                SamplerDesc.Wrap.CLAMP, SamplerDesc.Wrap.CLAMP, new SamplerDesc.MipRange(0, 1));

        GuiImage.fromImage(new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), twoLevels);
        GuiImage.fromImage(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), SamplerDesc.LINEAR_MIPPED);
        GuiImage.fromImage(new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), SamplerDesc.NEAREST);

        assertEquals(List.of(0, 1), api.textures.get(0).levels());
        assertEquals(List.of(0), api.textures.get(1).levels());
        assertEquals(List.of(0), api.textures.get(2).levels());
    }

    @Test
    void withoutABackendTheRefusalNamesTheTexture() {
        RenderApis.uninstall();
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);

        assertThrows(UnsupportedCapability.class, () -> GuiImage.fromImage(image));
        assertThrows(NullPointerException.class, () -> GuiImage.fromImage(null));
        assertThrows(NullPointerException.class, () -> GuiImage.fromImage(image, null));
    }
}
