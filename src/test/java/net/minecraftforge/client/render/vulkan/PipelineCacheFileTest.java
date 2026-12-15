package net.minecraftforge.client.render.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cache file's header, and every way a cache has to be discarded.
 *
 * <p><b>Why the discarding is the interesting half.</b> A {@code VkPipelineCache} blob is driver-private: the bytes
 * mean something to the driver that wrote them and nothing to any other, and a driver handed someone else's cache has
 * no way to say so - it validates what it can and may still build a pipeline that behaves wrongly. That is a fault with
 * no error message and no stack, arriving only on a machine whose driver was updated, and it would be blamed on the
 * renderer for a long time. So the header is checked before the bytes are used, and each refusal names its reason
 * because the alternative outcome - a cache quietly not used - looks exactly like a cache that works.</p>
 *
 * <p><b>Why this is not a device test.</b> The decision is a function of bytes: which device wrote this file, is it a
 * cache file at all, does the length agree with the file. All of it can be settled at build time, and none of it needs
 * a driver.</p>
 */
class PipelineCacheFileTest {

    /** Mesa 26.2.8 / Vulkan 1.4.354 on a Navi 23, as Vulkan packs them. */
    private static final int DRIVER_26_2_8 = (26 << 22) | (2 << 12) | 8;
    private static final int API_1_4_354 = (1 << 22) | (4 << 12) | 354;
    private static final PipelineCacheFile.Key THIS_DEVICE =
            new PipelineCacheFile.Key(0x1002, 0x73EF, DRIVER_26_2_8, API_1_4_354);
    /** The same vendor and card, one driver patch newer: what a driver update leaves on disk. */
    private static final PipelineCacheFile.Key OTHER_DRIVER =
            new PipelineCacheFile.Key(0x1002, 0x73EF, DRIVER_26_2_8 + 1, API_1_4_354);
    private static final byte[] BLOB = {1, 2, 3, 4, 5, 6, 7, 8};

    @Test
    void aFileWrittenForThisDeviceComesBackWhole() {
        byte[] file = PipelineCacheFile.encode(THIS_DEVICE, BLOB);
        PipelineCacheFile.Loaded loaded = PipelineCacheFile.decode(file, THIS_DEVICE);

        assertTrue(loaded.accepted(), "the file was written for this device");
        assertArrayEquals(BLOB, loaded.payload(), "and the payload is untouched");
        assertNull(loaded.refused());
    }

    @Test
    void aFileFromAnotherDriverIsDiscarded() {
        // The case that matters: same card, one driver update later. Keeping it is how a wrong pipeline survives a
        // reboot and a reinstall, and nothing else in the system would ever point at the cache file.
        byte[] file = PipelineCacheFile.encode(OTHER_DRIVER, BLOB);
        PipelineCacheFile.Loaded loaded = PipelineCacheFile.decode(file, THIS_DEVICE);

        assertFalse(loaded.accepted(), "a blob is only valid for the driver that wrote it");
        assertNull(loaded.payload());
        assertNotNull(loaded.refused());
        assertTrue(loaded.refused().contains("driver"), "and the reason names the driver: " + loaded.refused());
    }

    @Test
    void aFileThatIsNotACacheFileIsDiscarded() {
        // Long enough to have a header, so the refusal is about what the bytes are rather than about their length -
        // a file that survived a copy but is not ours (another mod's binary, say) has to be told apart from a
        // truncated one, because only one of the two suggests something went wrong with the write.
        byte[] notOurs = new byte[28];
        java.util.Arrays.fill(notOurs, (byte) 0x51);
        PipelineCacheFile.Loaded loaded = PipelineCacheFile.decode(notOurs, THIS_DEVICE);
        assertFalse(loaded.accepted());
        assertTrue(loaded.refused().contains("magic"), loaded.refused());
    }

    @Test
    void anEmptyFileIsDiscardedRatherThanTreatedAsAnEmptyCache() {
        // `vkCreatePipelineCache` with initialDataSize 0 would be legal and harmless, so this needs a reason of its
        // own: a zero-byte file is a truncated write, not a cache, and reading it as "empty" hides the fault.
        PipelineCacheFile.Loaded loaded = PipelineCacheFile.decode(new byte[0], THIS_DEVICE);
        assertFalse(loaded.accepted());
        assertTrue(loaded.refused().contains("empty"), loaded.refused());
        assertFalse(PipelineCacheFile.decode(null, THIS_DEVICE).accepted(), "and a missing file is the same thing");
    }

    @Test
    void aTruncatedFileIsDiscarded() {
        byte[] file = PipelineCacheFile.encode(THIS_DEVICE, BLOB);
        for (int cut : new int[] {3, 12, file.length - 1}) {
            byte[] truncated = java.util.Arrays.copyOf(file, cut);
            assertFalse(PipelineCacheFile.decode(truncated, THIS_DEVICE).accepted(),
                    "a file cut to " + cut + " bytes is not a cache");
        }
    }

    @Test
    void aPayloadLengthThatDisagreesWithTheFileIsDiscarded() {
        // A header that claims more than the file holds would read past the array; one that claims less would silently
        // hand the driver a prefix of a blob, which is a truncated cache with a valid-looking header.
        byte[] file = PipelineCacheFile.encode(THIS_DEVICE, BLOB);
        java.nio.ByteBuffer view = java.nio.ByteBuffer.wrap(file).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        view.putInt(24, BLOB.length + 4);
        PipelineCacheFile.Loaded loaded = PipelineCacheFile.decode(file, THIS_DEVICE);
        assertFalse(loaded.accepted(), "the length and the file have to agree");
        assertTrue(loaded.refused().contains("payload"), loaded.refused());
    }

    @Test
    void aFileFromAnotherFormatVersionIsDiscarded() {
        // The layout itself may change; a build that reads a newer file must not guess at its fields.
        byte[] file = PipelineCacheFile.encode(THIS_DEVICE, BLOB);
        java.nio.ByteBuffer.wrap(file).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(4, 99);
        PipelineCacheFile.Loaded loaded = PipelineCacheFile.decode(file, THIS_DEVICE);
        assertFalse(loaded.accepted());
        assertTrue(loaded.refused().contains("version"), loaded.refused());
    }

    @Test
    void theDirectoryNamesOneDeviceWithoutPathSyntax() {
        String directory = THIS_DEVICE.directory();

        assertTrue(directory.matches("[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{8}-[0-9a-f]{8}"), directory);
        assertFalse(directory.equals(OTHER_DRIVER.directory()), "a driver update gets its own file");
    }

    @Test
    void theKeyUnpacksTheFieldsVulkanPacksIntoBitRanges() {
        // The one line the startup log carries is the only place a user can see why their cache was thrown away, so
        // the packed fields have to be unpacked the way the spec packs them - a wrong shift shows a driver version that
        // never existed, which reads as "some other machine wrote this file".
        assertEquals("vendor=0x1002 device=0x73EF driver=26.2.8 api=1.4.354", THIS_DEVICE.toString());
        assertTrue(OTHER_DRIVER.toString().endsWith("driver=26.2.9 api=1.4.354"), OTHER_DRIVER.toString());
    }
}
