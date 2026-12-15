package net.minecraftforge.client.render.vulkan;

/**
 * The on-disk form of the pipeline cache: a header that says which device the bytes came from, then the bytes.
 *
 * <p><b>Why a header rather than trusting the file.</b> A {@code VkPipelineCache} blob is driver-private: the same
 * bytes mean something to the driver that wrote them and nothing to any other. Handing a cache written by one driver to
 * another is not an error the driver reports - it validates what it can and can still produce a pipeline that behaves
 * wrongly, which is the kind of fault nobody traces back to a cache file. So the vendor, the device, the driver version
 * and the Vulkan version are written next to the bytes, and a file that does not match is discarded: the cost of
 * discarding is one run of pipeline compilation, and the cost of keeping it is a picture that is subtly wrong forever.</p>
 *
 * <p><b>Pure, so the decision can be asserted.</b> Parsing and the match are a function of bytes, with no device and no
 * file system involved; {@code PipelineCacheFileTest} drives every rejection. The alternative - parse it in the
 * backend - would make "we discard a cache from another driver" a claim nobody ever tests.</p>
 *
 * <p>Layout, little-endian throughout: {@code "OLPC"}, the format version, the four device properties, the payload
 * length, the payload.</p>
 */
final class PipelineCacheFile {

    private static final int MAGIC = 0x43504C4F;      // "OLPC" read as a little-endian int
    private static final int FORMAT_VERSION = 1;
    /** magic + version + four properties + payload length. */
    private static final int HEADER_BYTES = 4 + 4 + 4 * 4 + 4;

    /**
     * The properties a cache blob is only valid for.
     *
     * @param vendorId      {@code VkPhysicalDeviceProperties.vendorID}
     * @param deviceId      {@code deviceID}
     * @param driverVersion {@code driverVersion}, which a driver update changes
     * @param apiVersion    the Vulkan version the device reports, which changes with a driver too
     */
    record Key(int vendorId, int deviceId, int driverVersion, int apiVersion) {

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT, "vendor=0x%04X device=0x%04X driver=%d.%d.%d api=%d.%d.%d",
                    vendorId, deviceId, driverVersion >>> 22, (driverVersion >>> 12) & 0x3FF,
                    driverVersion & 0xFFF, apiVersion >>> 22, (apiVersion >>> 12) & 0x3FF, apiVersion & 0xFFF);
        }

        /** Filesystem-safe identity for the per-device directory under the user's Vulkan cache. */
        String directory() {
            return String.format(java.util.Locale.ROOT, "%04x-%04x-%08x-%08x",
                    vendorId, deviceId, driverVersion, apiVersion);
        }
    }

    /**
     * What was read from a file.
     *
     * @param payload  the {@code VkPipelineCache} bytes, or {@code null} when the file was refused
     * @param refused  why it was refused, or {@code null} when it was accepted
     */
    record Loaded(byte[] payload, String refused) {

        static Loaded ok(byte[] payload) {
            return new Loaded(payload, null);
        }

        static Loaded refused(String why) {
            return new Loaded(null, why);
        }

        boolean accepted() {
            return payload != null;
        }
    }

    private PipelineCacheFile() {
    }

    /** One cache file for one device. */
    static byte[] encode(Key key, byte[] payload) {
        java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(HEADER_BYTES + payload.length)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        out.putInt(MAGIC);
        out.putInt(FORMAT_VERSION);
        out.putInt(key.vendorId());
        out.putInt(key.deviceId());
        out.putInt(key.driverVersion());
        out.putInt(key.apiVersion());
        out.putInt(payload.length);
        out.put(payload);
        return out.array();
    }

    /**
     * The payload of a cache file, if it belongs to this device.
     *
     * <p>Every refusal names its reason, because the only other outcome is a silent one: a cache that is quietly not
     * used looks exactly like a cache that works, and the first-run compile would be blamed on something else.</p>
     */
    static Loaded decode(byte[] file, Key expected) {
        if (file == null || file.length == 0) {
            return Loaded.refused("the file is empty");
        }
        if (file.length < HEADER_BYTES) {
            return Loaded.refused("the file is shorter than its header (" + file.length + " bytes)");
        }
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(file).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        if (in.getInt() != MAGIC) {
            return Loaded.refused("not a pipeline cache file (magic does not match)");
        }
        int version = in.getInt();
        if (version != FORMAT_VERSION) {
            return Loaded.refused("written by format version " + version + ", this build reads " + FORMAT_VERSION);
        }
        int vendorId = in.getInt();
        int deviceId = in.getInt();
        int driverVersion = in.getInt();
        int apiVersion = in.getInt();
        int length = in.getInt();
        Key written = new Key(vendorId, deviceId, driverVersion, apiVersion);
        if (!written.equals(expected)) {
            return Loaded.refused("written for " + written + ", this device is " + expected);
        }
        if (length < 0 || length != file.length - HEADER_BYTES) {
            return Loaded.refused("the header claims " + length + " bytes of payload and the file holds "
                    + (file.length - HEADER_BYTES));
        }
        byte[] payload = new byte[length];
        in.get(payload);
        return Loaded.ok(payload);
    }
}
