package net.minecraftforge.client.render.api;

import net.minecraftforge.client.render.testing.RecordingRenderApi.RecordingTexture;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MipChainTest {

    @Test
    void levelSizesFollowTheTextureRule() {
        MipChain chain = MipChain.of(new byte[8 * 4 * 4], 8, 4);

        assertEquals(4, chain.levelCount());
        assertEquals(4, MipChain.maxLevels(8, 4));
        assertEquals(8, chain.width(0));
        assertEquals(4, chain.height(0));
        assertEquals(4, chain.width(1));
        assertEquals(2, chain.height(1));
        assertEquals(2, chain.width(2));
        assertEquals(1, chain.height(2));
        assertEquals(1, chain.width(3));
        assertEquals(1, chain.height(3));
        for (int level = 0; level < chain.levelCount(); level++) {
            assertEquals(chain.width(level) * chain.height(level) * 4, chain.pixels(level).length);
        }
    }

    @Test
    void maxLevelsCountsDownToOnePixel() {
        assertEquals(1, MipChain.maxLevels(1, 1));
        assertEquals(2, MipChain.maxLevels(3, 1));
        assertEquals(2, MipChain.maxLevels(1, 2));
        assertEquals(9, MipChain.maxLevels(256, 256));
        assertEquals(9, MipChain.maxLevels(256, 3));
        assertEquals(10, MipChain.maxLevels(513, 1));
    }

    @Test
    void colourIsWeightedByAlphaSoTransparentTexelsLeaveNoFringe() {
        // One opaque black texel and one transparent white one: the transparent colour must not reach the average.
        byte[] base = {
                0, 0, 0, (byte) 255,
                (byte) 255, (byte) 255, (byte) 255, 0,
        };

        byte[] level = MipChain.of(base, 2, 1).pixels(1);

        assertArrayEquals(new byte[] {0, 0, 0, (byte) 128}, level);
    }

    @Test
    void alphaIsTheBlocksPlainAverage() {
        byte[] base = {
                (byte) 255, 0, 0, (byte) 255,
                0, (byte) 255, 0, 0,
                0, 0, (byte) 255, 0,
                0, 0, 0, 0,
        };

        byte[] level = MipChain.of(base, 2, 2).pixels(1);

        // Only the opaque texel contributes colour; alpha is the plain mean of 1, 0, 0 and 0, which is 63.75.
        assertArrayEquals(new byte[] {(byte) 255, 0, 0, (byte) 64}, level);
    }

    @Test
    void aFullyTransparentBlockStaysTransparentAndBlack() {
        byte[] base = new byte[16];
        for (int texel = 0; texel < 4; texel++) {
            base[texel * 4] = (byte) 255;
            base[texel * 4 + 1] = (byte) 255;
            base[texel * 4 + 2] = (byte) 255;
        }

        assertArrayEquals(new byte[4], MipChain.of(base, 2, 2).pixels(1));
    }

    @Test
    void aBlockThatWouldOverhangTheEdgeIsClamped() {
        // One pixel wide: the block's second column is the edge texel read again, not a texel past the end.
        byte[] base = {10, 0, 0, (byte) 255, 20, 0, 0, (byte) 255};

        MipChain chain = MipChain.of(base, 1, 2);

        assertEquals(2, chain.levelCount());
        assertEquals(1, chain.width(1));
        assertEquals(1, chain.height(1));
        assertEquals(15, chain.pixels(1)[0]);
        assertEquals((byte) 255, chain.pixels(1)[3]);
    }

    @Test
    void anOddEdgeIsSharedByTheBlocksOnBothSidesOfIt() {
        // Five texels in a row, red 10 20 30 40 50, all opaque: the third lies in both blocks, half in each.
        byte[] base = new byte[5 * 4];
        for (int texel = 0; texel < 5; texel++) {
            base[texel * 4] = (byte) (10 * (texel + 1));
            base[texel * 4 + 3] = (byte) 255;
        }

        MipChain chain = MipChain.of(base, 5, 1);

        assertEquals(3, chain.levelCount());
        assertEquals(2, chain.width(1));
        assertEquals(1, chain.width(2));
        assertEquals(18, chain.pixels(1)[0]);
        assertEquals((byte) 255, chain.pixels(1)[3]);
        assertEquals(42, chain.pixels(1)[4]);
        assertEquals((byte) 255, chain.pixels(1)[7]);
        assertEquals(30, chain.pixels(2)[0]);
        assertEquals((byte) 255, chain.pixels(2)[3]);
    }

    @Test
    void theLastTexelOfAnOddLevelIsNeverOutsideTheFilter() {
        // 3x1 and 1x3, two transparent texels and an opaque red one at the far end: nothing may drop it.
        byte[] row = new byte[3 * 4];
        row[8] = (byte) 255;
        row[11] = (byte) 255;
        byte[] column = new byte[3 * 4];
        column[8] = (byte) 255;
        column[11] = (byte) 255;

        assertArrayEquals(new byte[] {(byte) 255, 0, 0, 85}, MipChain.of(row, 3, 1).pixels(1));
        assertArrayEquals(new byte[] {(byte) 255, 0, 0, 85}, MipChain.of(column, 1, 3).pixels(1));
    }

    @Test
    void anOddLevelWeightsColourAndAlphaByArea() {
        // Opaque red, transparent, opaque red: equal thirds, so alpha is 170 and the colour is the opaque one's.
        byte[] base = {
                (byte) 255, 0, 0, (byte) 255,
                0, 0, 0, 0,
                (byte) 255, 0, 0, (byte) 255,
        };

        assertArrayEquals(new byte[] {(byte) 255, 0, 0, (byte) 170}, MipChain.of(base, 3, 1).pixels(1));
    }

    @Test
    void levelZeroIsTheCallersArrayAndTheRestIsComputedNow() {
        byte[] base = {10, 0, 0, (byte) 255, 20, 0, 0, (byte) 255};
        MipChain chain = MipChain.of(base, 2, 1);
        byte[] smaller = chain.pixels(1);

        base[0] = 100;

        assertSame(base, chain.pixels(0));
        assertEquals(15, smaller[0]);
        assertEquals(15, chain.pixels(1)[0]);
    }

    @Test
    void uploadToLeavesTheBaseToTheCallerByDefault() {
        MipChain chain = MipChain.of(new byte[8 * 8 * 4], 8, 8, 3);
        RecordingTexture texture = texture(8);

        chain.uploadTo(texture);

        assertEquals(List.of(1, 2), texture.levels());
        assertEquals(4 * 4 * 4, texture.uploads.get(0).bytes().length);
        assertEquals(2 * 2 * 4, texture.uploads.get(1).bytes().length);
    }

    @Test
    void uploadToFromLevelZeroUploadsTheWholeChain() {
        MipChain chain = MipChain.of(new byte[4 * 4 * 4], 4, 4);
        RecordingTexture texture = texture(4);

        chain.uploadTo(texture, 0);

        assertEquals(List.of(0, 1, 2), texture.levels());
        assertArrayEquals(chain.pixels(0), texture.uploads.get(0).bytes());
        assertArrayEquals(chain.pixels(1), texture.uploads.get(1).bytes());
        assertArrayEquals(chain.pixels(2), texture.uploads.get(2).bytes());
    }

    @Test
    void aChainWithNothingAboveTheBaseUploadsNothing() {
        RecordingTexture texture = texture(2);

        MipChain.of(new byte[4], 1, 1).uploadTo(texture);
        MipChain.of(new byte[2 * 2 * 4], 2, 2, 1).uploadTo(texture);

        assertEquals(List.of(), texture.levels());
    }

    @Test
    void aChainRefusesSizesAndLevelsThatDoNotExist() {
        assertThrows(IllegalArgumentException.class, () -> MipChain.of(new byte[3], 1, 1));
        assertThrows(IllegalArgumentException.class, () -> MipChain.of(new byte[0], 0, 1));
        assertThrows(IllegalArgumentException.class, () -> MipChain.of(new byte[0], 1, 0));
        assertThrows(IllegalArgumentException.class, () -> MipChain.of(new byte[4 * 4 * 4], 4, 4, 0));
        assertThrows(IllegalArgumentException.class, () -> MipChain.of(new byte[4 * 4 * 4], 4, 4, 4));
        assertThrows(NullPointerException.class, () -> MipChain.of(null, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> MipChain.maxLevels(0, 1));

        MipChain chain = MipChain.of(new byte[4 * 4 * 4], 4, 4);
        assertThrows(IndexOutOfBoundsException.class, () -> chain.pixels(3));
        assertThrows(IndexOutOfBoundsException.class, () -> chain.pixels(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> chain.uploadTo(texture(4), 3));
        assertThrows(IndexOutOfBoundsException.class, () -> chain.uploadTo(texture(4), -1));
        assertThrows(NullPointerException.class, () -> chain.uploadTo(null));
    }

    private static RecordingTexture texture(int size) {
        return new RecordingTexture(TextureDesc.of(size, size, TextureFormat.RGBA8_UNORM));
    }
}
