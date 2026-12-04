package net.minecraftforge.client.render.vulkan;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;

import net.minecraftforge.client.render.texture.TextureBackend;
import net.minecraftforge.client.render.texture.TextureImage;
import net.minecraftforge.client.render.vertex.FrameDraws;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_BORDER_COLOR_INT_OPAQUE_BLACK;
import static org.lwjgl.vulkan.VK10.VK_FILTER_LINEAR;
import static org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_LINEAR;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST;
import static org.lwjgl.vulkan.VK10.vkCreateSampler;
import static org.lwjgl.vulkan.VK10.vkDestroySampler;

/**
 * Turns the game's textures into images, samplers and descriptor sets, once each.
 *
 * <p><b>First use is the right time.</b> A texture is created here the first time a draw samples it, which is the
 * first frame that has a command buffer to record the upload into. Doing it at {@code glTexImage2D} time would mean
 * creating images while the game is still loading resource packs, with no recording context and no ordering against
 * the first draw.</p>
 *
 * <p><b>A {@code version} per texture, not a "seen" flag.</b> Vanilla animates water and lava by writing a
 * sub-rectangle of the atlas every few ticks and the fire animation the same way; a cache that uploads once would
 * freeze them on their first frame. The version the texture backend bumps on every write is the cheap way to tell
 * "the same texture" from "the same pixels".</p>
 *
 * <p><b>A white 1x1 image for "nothing bound".</b> A draw with no texture is not an error - vanilla draws solid colour
 * quads that way - and the shader multiplies the sample, so binding white leaves the vertex colour untouched. That is
 * the same thing GL did with texture 0 on fixed-function hardware, expressed as data rather than as a mode.</p>
 *
 * <p><b>Staging buffers are this class's problem, not the caller's.</b> A copy is recorded, not executed, so the
 * source bytes are still being read when the recording's fence is waited on. Keeping that rule in one place - one
 * list per frame in flight, released by {@link #releaseSlot} - means a caller that only wants "give me a set for this
 * texture" cannot get the lifetime wrong.</p>
 */
final class VulkanTextures implements AutoCloseable {

    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger("Outlands|render");

    private final VulkanContext context;
    private final VulkanDescriptors descriptors;
    private final TextureBackend source;

    private final Int2ObjectMap<Entry> entries = new Int2ObjectOpenHashMap<>();

    /**
     * Textures whose image is owned elsewhere, by a render target.
     *
     * <p>A render target's colour attachment is written by drawing into it, not by uploading pixels, so it has no
     * {@code TextureImage} to stage from - and copying it into a texture of our own would double the memory and add a
     * copy per frame. It is registered here by view instead, and resolved like any other texture: the handle the game
     * binds is the key.</p>
     *
     * <p>The descriptor set is allocated once per image and reused, because a target's view does not change unless it
     * is resized.</p>
     */
    private final Int2ObjectMap<External> externals = new Int2ObjectOpenHashMap<>();

    /**
     * Images the render API owns: this class binds them and never creates or frees them.
     *
     * <p>A separate map from {@link #entries} because the two differ in who owns the pixels. An entry here is created
     * from a {@code TextureDesc} by the mod and uploaded by the mod, so there is no {@code TextureImage} to consult and
     * no version to compare - the upload happened before the frame, and the image is current by construction.</p>
     */
    private final Int2ObjectMap<Entry> adopted = new Int2ObjectOpenHashMap<>();
    /** Samplers, keyed by the GL parameters that produced them. Vanilla uses a handful of combinations. */
    private final java.util.Map<SamplerKey, Long> samplers = new java.util.HashMap<>();

    /**
     * Whether the mip chains are reported, off unless asked for with {@code -Doutlands.probe.texture=true}.
     *
     * <p>The question it answers is "which textures have a chain at all": vanilla builds one for the block atlas and
     * for nothing else it loads through {@code TextureUtil}, mods vary, and a wrong answer here is invisible - the
     * picture is only blurrier or sharper at distance than GL's.</p>
     */
    private static final boolean TEXTURE_PROBE = Boolean.getBoolean("outlands.probe.texture");
    private int chainedTextures;
    private long chainedBytes;
    /** Staging buffers for uploads recorded in this frame, per slot, freed after that frame's fence. */
    private final List<VulkanBuffer>[] pendingStaging;
    /**
     * The buffers the framebuffer copies record into, per slot.
     *
     * <p><b>A pool of their own.</b> A copy's buffer is the destination of a device-side copy, so it needs
     * {@code TRANSFER_DST}, which the upload staging does not have - and a copy every frame with a fresh buffer is a
     * leak: the frame's buffers go back to a pool, and a pool nothing takes from only grows. Measured: a depth capture
     * every ten frames left 284 MB of staging in 371 buffers, and the machine ran out of memory.</p>
     */
    private final List<VulkanBuffer>[] pendingTransfers;
    private final List<VulkanBuffer> transferPool = new ArrayList<>();
    /**
     * Read-backs recorded in this frame, per slot: the caller's buffer and the staging buffer its pixels land in.
     *
     * <p>Kept apart from {@code pendingStaging} because those buffers go back to a pool the moment the fence signals,
     * while these are still being copied out at that point - freeing one first would hand its contents to the next
     * upload.</p>
     */
    private final List<Readback>[] pendingReads;
    private final List<VulkanBuffer> stagingPool = new ArrayList<>();

    private final VulkanImage white;
    private final long whiteSampler;
    private final long whiteSet;

    /**
     * One copy of a target's colour, per frame slot, for draws that sample the image they are drawing into.
     *
     * <p><b>Why this exists.</b> A GL driver lets a shader sample the colour attachment it renders to - the value is
     * whatever was last written - and Betweenlands' rift does exactly that: it renders the overworld sky into a
     * framebuffer, then draws the rift dome into that same framebuffer while sampling it. In Vulkan that is a layout
     * conflict rather than a slow path: the descriptor says {@code SHADER_READ_ONLY} while the image is
     * {@code ATTACHMENT_OPTIMAL}, and the reads are undefined. Measured: ten validation errors a frame, and a rift that
     * never appears.</p>
     *
     * <p>The semantics given here instead: the first draw that samples the target it draws into gets a copy of the
     * target as it stood at that moment, and later such draws in the same frame reuse it. That is the GL behaviour,
     * made a snapshot.</p>
     */
    private final VulkanImage[] snapshots = new VulkanImage[VulkanSwapchain.FRAMES_IN_FLIGHT];
    private final long[] snapshotSets = new long[VulkanSwapchain.FRAMES_IN_FLIGHT];
    private final int[] snapshotTarget = new int[VulkanSwapchain.FRAMES_IN_FLIGHT];
    /** Whether the white stand-in image has been filled; it cannot be written before a command buffer exists. */
    private boolean whiteUploaded;

    /**
     * Whether this cache has been shut down.
     *
     * <p>Render targets outlive the renderer: the game deletes its framebuffers after the display is gone. Their
     * handles and images are gone at that point, so releasing one is a no-op rather than a use-after-free.</p>
     */
    private boolean closed;

    /**
     * A texture that is on the device and up to date.
     *
     * @param uploadedVersion the texture version the image currently holds
     * @param descriptorSet   the set that binds it, reused for every draw that samples this texture
     */
    private record Entry(VulkanImage image, SamplerKey sampler, Long2LongMap setsBySampler, long descriptorSet,
                         long uploadedVersion) {}

    /**
     * The sampler parameters a texture asks for, with GL's defaults resolved and the mip range decided by the filter.
     *
     * <p>One function decides this, so the key a set is cached under and the key {@link #sampler} creates are the same
     * thing by construction. Vanilla leaves {@code GL_TEXTURE_MIN_FILTER}/{@code MAG_FILTER} at their defaults for
     * textures it never touches - {@code GL_NEAREST_MIPMAP_LINEAR} and {@code GL_LINEAR} - and those defaults are part
     * of the identity, not a fallback applied later.</p>
     */
    static SamplerKey samplerKeyFor(TextureImage image) {
        if (image.depth()) {
            // A depth image is sampled with NEAREST whichever filter the game set: linear filtering of a depth format
            // is an optional feature (and needs a comparison sampler on some drivers), while the values a shader
            // reconstructs depth from have to be the texel's own, not an average of two surfaces.
            return new SamplerKey(9728, 9728, image.wrapS(), image.wrapT(), 0);
        }
        int min = image.minFilter() == TextureImage.UNSET ? 9986 : image.minFilter();
        int mag = image.magFilter() == TextureImage.UNSET ? 9729 : image.magFilter();
        int maxLevel = image.levelCount() - 1;
        boolean mipmapped = mipmapped(min) && maxLevel > 0;
        return new SamplerKey(min, mag, image.wrapS(), image.wrapT(), mipmapped ? maxLevel : 0);
    }

    /**
     * A texture backed by an image this class does not own.
     *
     * @param view     the colour attachment's view
     * @param sampler  the sampler the game's filter settings produced
     * @param set      the descriptor set that binds view and sampler together
     */
    private record External(long view, long sampler, long set, int width, int height) {}

    /**
     * What a sampler is a function of.
     *
     * <p>{@code maxLevel} is here because Vulkan has no per-texture maximum level: a sampler with a LOD range wider
     * than its view's chain is a validation error on some drivers and silently clamped on others, so the range is
     * part of the sampler. GL's {@code GL_TEXTURE_MAX_LEVEL} - which vanilla sets to the level count it allocated -
     * becomes this field.</p>
     */
    record SamplerKey(int minFilter, int magFilter, int wrapS, int wrapT, int maxLevel) {}

    @SuppressWarnings("unchecked")
    /**
     * Whether uploaded textures are created as sRGB images.
     *
     * <p>Decided by the render target, not by preference. The surface is an sRGB format, so the hardware encodes
     * every fragment it stores from linear to sRGB; a texture holding sRGB-encoded bytes has to say so, or sampling
     * hands those bytes over as if they were linear and the next encode brightens them a second time. That double
     * encode is what made the whole game look washed out - the same texture drawn through a UNORM image comes out
     * pale, and no amount of shader work fixes it because the error is in the format.</p>
     */
    private final boolean srgbTextures;

    /** The format a depth capture's destination is created with: the one every attachment in this frame uses. */
    private final int depthFormat;

    VulkanTextures(VulkanContext context, VulkanDescriptors descriptors, TextureBackend source,
                   boolean srgbRenderTarget, int depthFormat) {
        this.context = context;
        this.descriptors = descriptors;
        this.source = source;
        this.srgbTextures = srgbRenderTarget;
        this.depthFormat = depthFormat;
        this.pendingStaging = new List[VulkanSwapchain.FRAMES_IN_FLIGHT];
        this.pendingTransfers = new List[VulkanSwapchain.FRAMES_IN_FLIGHT];
        this.pendingReads = new List[VulkanSwapchain.FRAMES_IN_FLIGHT];
        for (int slot = 0; slot < this.pendingStaging.length; slot++) {
            this.pendingStaging[slot] = new ArrayList<>();
            this.pendingTransfers[slot] = new ArrayList<>();
            this.pendingReads[slot] = new ArrayList<>();
        }

        // The stand-in is white in either encoding, so its format only has to match for consistency.
        this.white = VulkanImage.create(context.device(), context, 1, 1, textureFormat());
        // The stand-in's own sampler: GL's defaults for the filters, and no chain to range over.
        this.whiteSampler = sampler(new SamplerKey(9986, 9729, TextureImage.UNSET, TextureImage.UNSET, 0));
        this.whiteSet = descriptors.allocate(white.view(), whiteSampler);
        for (int i = 0; i < VulkanSwapchain.FRAMES_IN_FLIGHT; i++) {
            this.descriptors.writeLightmap(i, white.view(), whiteSampler);
        }
    }

    /**
     * Ensures the white stand-in image has been filled with opaque white data.
     */
    void ensureWhiteUploaded(VkCommandBuffer commandBuffer, int slot) {
        if (!whiteUploaded) {
            // Opaque white, in the image's own byte order. Done here rather than in the constructor because filling
            // an image needs a recording command buffer, and this is the first moment one exists.
            stagingFull(commandBuffer, slot, white,
                    new TextureImage(0, 1, 1, new int[][] {{0xFFFFFFFF}},
                            TextureImage.UNSET, TextureImage.UNSET, TextureImage.UNSET, TextureImage.UNSET, 1L));
            whiteUploaded = true;
        }
    }

    long whiteImageView() {
        return white.view();
    }

    long whiteSampler() {
        return whiteSampler;
    }

    /**
     * The descriptor set for a texture, uploading it first if this is its first use or its contents changed.
     *
     * @param textureId     the game's texture handle
     * @param commandBuffer where the upload's copy is recorded; must be recording
     * @param slot          the frame in flight, which is what decides when the staging buffer is released
     * @return the set to bind, or the white set when the handle holds no data yet
     */
    long descriptorSet(int textureId, VkCommandBuffer commandBuffer, int slot) {
        Entry entry = ensure(textureId, commandBuffer, slot);
        if (entry == null) {
            External external = externals.get(textureId);
            return external != null ? external.set() : whiteSet;
        }
        return entry.descriptorSet();
    }

    /**
     * The image view and sampler {@code textureId} resolves to, uploading it first if this is its first use.
     *
     * <p>This is what a shader program's own sampler bindings need: a program's descriptor set is built from its
     * reflected (set, binding) pairs, so the backend has to be able to write one binding at a time. The single-image
     * set {@link #descriptorSet} returns cannot serve two samplers at once, which is exactly what a post-processing
     * pass has.</p>
     *
     * @return the stand-in's view and sampler when the handle holds no data yet, which is what GL sampling an
     *         unwritten texture looks like
     */
    ImageBinding binding(int textureId, VkCommandBuffer commandBuffer, int slot) {
        Entry entry = ensure(textureId, commandBuffer, slot);
        if (entry == null) {
            External external = externals.get(textureId);
            return external != null ? new ImageBinding(external.view(), external.sampler())
                    : new ImageBinding(white.view(), whiteSampler);
        }
        return new ImageBinding(entry.image().view(), sampler(entry.sampler()));
    }

    /** One sampler binding: the image it reads and the sampler that filters it. */
    record ImageBinding(long view, long sampler) {}

    /**
     * Brings a texture's image up to date and returns its entry.
     *
     * <p>Null means "nothing of its own to sample": either a render target, which the caller resolves through
     * {@link #externals}, or a texture that was created but never written. Both cases used to return the white set
     * directly, and only the resolution differs between the two callers, so the upload work lives here.</p>
     */
    private Entry ensure(int textureId, VkCommandBuffer commandBuffer, int slot) {
        ensureWhiteUploaded(commandBuffer, slot);
        Entry adoptedEntry = adopted.get(textureId);
        if (adoptedEntry != null) {
            return adoptedEntry;
        }
        if (textureId == 0 || externals.containsKey(textureId)) {
            return null;
        }
        TextureImage image = source.image(textureId);
        if (image == null) {
            // Created but never written: vanilla does this for render targets and for textures it fills later.
            return null;
        }

        Entry entry = entries.get(textureId);
        SamplerKey wanted = samplerKeyFor(image);
        boolean sameImage = entry != null && entry.uploadedVersion() == image.version()
                && entry.image().width() == image.width() && entry.image().height() == image.height()
                && entry.image().mipLevels() == image.levelCount();
        if (sameImage && entry.sampler().equals(wanted)) {
            return entry;
        }
        if (sameImage) {
            // Only the sampler moved, and nothing was re-uploaded.
            return resample(textureId, entry, wanted);
        }

        // Both uploaded files and framebuffer copies hold sRGB-encoded bytes - PNGs because that is what a PNG is,
        // and copies because they come from an sRGB attachment. One format answers both.
        int format = textureFormat();
        if (entry == null) {
            VulkanImage created = creationFor(image);
            long sampler = sampler(wanted);
            long set = descriptors.allocate(created.view(), sampler);
            Long2LongMap sets = new Long2LongOpenHashMap();
            sets.put(sampler, set);
            entry = new Entry(created, wanted, sets, set, -1L);
            if (TEXTURE_PROBE) {
                reportChain(textureId, image, created);
            }
            entries.put(textureId, entry);
            source.drainSubUpdates(textureId);
            if (!image.depth()) {
                stagingFull(commandBuffer, slot, entry.image(), image);
            }
        } else if (entry.image().width() != image.width() || entry.image().height() != image.height()
                || entry.image().mipLevels() != image.levelCount()) {
            // The chain length is part of what has to match: the video setting's mipmap levels arrive as "how many
            // levels the game allocated and uploaded", and changing that setting reloads the textures at the same
            // size. Without this the image kept its old chain and the setting only took effect after a restart.
            // A texture cannot be resized in place, and GL did allow it: glTexImage2D on an existing name replaces
            // the level at a possibly different size. The chain can change length with it - it does whenever the
            // video setting's mipmap levels change - and a sampler built for the old length would offer levels the
            // new image does not have, so it is re-derived (and cached: a resize that keeps the chain lands on the
            // same sampler).
            entry.image().close();
            VulkanImage created = creationFor(image);
            long sampler = sampler(wanted);
            // Every set named an image that no longer exists, so they all go back to the pool rather than being
            // retired with it: a resized texture happens on every window resize for every GUI texture.
            for (Long2LongMap.Entry named : entry.setsBySampler().long2LongEntrySet()) {
                descriptors.free(named.getLongValue());
            }
            long set = descriptors.allocate(created.view(), sampler);
            Long2LongMap sets = new Long2LongOpenHashMap();
            sets.put(sampler, set);
            entry = new Entry(created, wanted, sets, set, -1L);
            entries.put(textureId, entry);
            source.drainSubUpdates(textureId);
            if (!image.depth()) {
                stagingFull(commandBuffer, slot, entry.image(), image);
            }
        } else {
            java.util.List<TextureBackend.SubUpdate> subUpdates = source.drainSubUpdates(textureId);
            if (!subUpdates.isEmpty()) {
                stagingSub(commandBuffer, slot, entry.image(), image, subUpdates);
            } else {
                stagingFull(commandBuffer, slot, entry.image(), image);
            }
        }

        if (!entry.sampler().equals(wanted)) {
            // The pixels moved *and* the filter did. The upload above was staged for the old sampler, which is still
            // valid - same chain, so the same LOD range - but this frame should already read with the new one.
            entry = resample(textureId, entry, wanted);
        }
        entries.put(textureId, new Entry(entry.image(), entry.sampler(), entry.setsBySampler(), entry.descriptorSet(),
                image.version()));
        return entry;
    }

    /**
     * The same image under a different sampler.
     *
     * <p><b>Vanilla changes the atlas's filter in the middle of every frame</b>: {@code EntityRenderer} draws
     * {@code CUTOUT_MIPPED} with mipmaps and {@code CUTOUT} without them, switching {@code GL_TEXTURE_MIN_FILTER}
     * around each layer. That is a sampler change with the pixels untouched, and the set cannot simply be pointed at
     * the new sampler - a frame still in flight has it bound - so each sampler keeps its own set, allocated the first
     * time that filter is asked for.</p>
     */
    private Entry resample(int textureId, Entry entry, SamplerKey wanted) {
        long handle = sampler(wanted);
        Long2LongMap sets = entry.setsBySampler();
        long set = sets.get(handle);
        if (set == 0L) {
            set = descriptors.allocate(entry.image().view(), handle);
            sets.put(handle, set);
        }
        Entry updated = new Entry(entry.image(), wanted, sets, set, entry.uploadedVersion());
        entries.put(textureId, updated);
        return updated;
    }

    /**
     * Reports a texture's device image, keyed by the driver handle.
     *
     * <p>The handle is the only thing a validation message names, so a run that reports an image in the wrong layout
     * can be read back against this line - which texture it is, how large, and how many levels it was given.</p>
     */
    private void reportChain(int textureId, TextureImage image, VulkanImage created) {
        if (image.levelCount() > 1) {
            chainedTextures++;
            long bytes = 0L;
            for (int level = 0; level < image.levelCount(); level++) {
                bytes += (long) image.levelWidth(level) * image.levelHeight(level) * 4L;
            }
            chainedBytes += bytes;
            LOGGER.info("probe: image 0x{} texture {} {}x{} has {} mip levels ({} MB), filter {}/{}",
                    Long.toHexString(created.handle()), textureId, image.width(), image.height(),
                    image.levelCount(), bytes >> 20, image.minFilter(), image.magFilter());
        } else {
            LOGGER.info("probe: image 0x{} texture {} {}x{} has 1 level, filter {}/{}",
                    Long.toHexString(created.handle()), textureId, image.width(), image.height(),
                    image.minFilter(), image.magFilter());
        }
    }

    /**
     * How much host-visible staging memory is being held, and in how many buffers.
     *
     * <p>Reported because it is the one allocation in this class the JVM's own accounting cannot see: a staging
     * buffer is a native mapping, so a pool that grows shows up as nothing in a heap histogram and as a memory
     * failure from somewhere else entirely.</p>
     */
    String stagingStats() {
        long bytes = 0L;
        int count = stagingPool.size();
        for (VulkanBuffer buffer : stagingPool) {
            bytes += buffer.size();
        }
        for (List<VulkanBuffer> pending : pendingStaging) {
            count += pending.size();
            for (VulkanBuffer buffer : pending) {
                bytes += buffer.size();
            }
        }
        // The copies' buffers are counted too: they are the ones that grew, and a report that left them out would
        // have said "284 MB in 371 buffers" without saying which buffers those were.
        for (VulkanBuffer buffer : transferPool) {
            bytes += buffer.size();
        }
        for (List<VulkanBuffer> pending : pendingTransfers) {
            count += pending.size();
            for (VulkanBuffer buffer : pending) {
                bytes += buffer.size();
            }
        }
        return (bytes >> 20) + " MB staging in " + count + " buffers";
    }

    private VulkanBuffer acquireStaging(long byteSize) {
        for (int i = 0; i < stagingPool.size(); i++) {
            VulkanBuffer candidate = stagingPool.get(i);
            if (candidate.size() >= byteSize) {
                return stagingPool.remove(i);
            }
        }
        return VulkanBuffer.createStaging(context.device(), context, byteSize);
    }

    /**
     * A buffer a framebuffer copy can write into: host-visible, and the GPU's copy destination.
     *
     * <p>Taken from the pool when one is big enough, so a copy every frame reuses the buffer the last one freed.</p>
     */
    private VulkanBuffer acquireTransfer(int byteSize) {
        for (int i = 0; i < transferPool.size(); i++) {
            VulkanBuffer candidate = transferPool.get(i);
            if (candidate.size() >= byteSize) {
                return transferPool.remove(i);
            }
        }
        return VulkanBuffer.createTransfer(context.device(), context, byteSize);
    }

    /**
     * Stages the whole mip chain and copies it into {@code target}.
     *
     * <p>Levels go back to back, level 0 first, and the copy takes its offsets from the same sizes - so the layout in
     * the buffer and the layout the copy expects are one calculation, not two that have to agree.</p>
     */
    private void stagingFull(VkCommandBuffer commandBuffer, int slot, VulkanImage target, TextureImage image) {
        int ints = 0;
        for (int level = 0; level < image.levelCount(); level++) {
            ints += image.levelWidth(level) * image.levelHeight(level);
        }
        VulkanBuffer buffer = acquireStaging((long) ints * 4L);
        java.nio.IntBuffer mapped = org.lwjgl.system.MemoryUtil.memIntBuffer(buffer.mappedAddress(), ints);
        for (int level = 0; level < image.levelCount(); level++) {
            mapped.put(image.level(level));
        }
        pendingStaging[slot].add(buffer);
        target.upload(commandBuffer, buffer.handle());
    }

    private void stagingSub(VkCommandBuffer commandBuffer, int slot, VulkanImage target, TextureImage image,
                            java.util.List<TextureBackend.SubUpdate> subUpdates) {
        // An update can name a level this image does not have: the chain stops at the first level that is missing
        // or does not halve, and the game may still be writing into the levels past it.
        int usable = 0;
        long totalBytes = 0L;
        for (TextureBackend.SubUpdate sub : subUpdates) {
            if (sub.level() < image.levelCount()) {
                usable++;
                totalBytes += (long) sub.width() * sub.height() * 4L;
            }
        }
        if (usable == 0) {
            return;
        }
        VulkanBuffer buffer = acquireStaging(totalBytes);

        // Heap-allocated, not stack-allocated: the count is however many rectangles the game wrote, and a
        // MemoryStack frame of that size is refused outright once it is large - which is how a long animation tick
        // during a world load became "Out of stack space" instead of an upload.
        try (org.lwjgl.vulkan.VkBufferImageCopy.Buffer regions = org.lwjgl.vulkan.VkBufferImageCopy.malloc(usable)) {

            long currentByteOffset = 0L;
            int written = 0;
            for (TextureBackend.SubUpdate sub : subUpdates) {
                if (sub.level() >= image.levelCount()) {
                    continue;
                }
                int subPixels = sub.width() * sub.height();
                int[] levelPixels = image.level(sub.level());
                int levelWidth = image.levelWidth(sub.level());

                java.nio.IntBuffer mapped = org.lwjgl.system.MemoryUtil.memIntBuffer(
                        buffer.mappedAddress() + currentByteOffset, subPixels);
                for (int row = 0; row < sub.height(); row++) {
                    mapped.position(row * sub.width());
                    mapped.put(levelPixels, (sub.yOffset() + row) * levelWidth + sub.xOffset(), sub.width());
                }

                regions.get(written)
                        .bufferOffset(currentByteOffset)
                        .bufferRowLength(0)
                        .bufferImageHeight(0);
                regions.get(written).imageOffset().x(sub.xOffset()).y(sub.yOffset()).z(0);
                regions.get(written).imageExtent().width(sub.width()).height(sub.height()).depth(1);
                regions.get(written).imageSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(sub.level()).baseArrayLayer(0).layerCount(1);

                currentByteOffset += (long) subPixels * 4L;
                written++;
            }

            pendingStaging[slot].add(buffer);
            target.subUpload(commandBuffer, buffer.handle(), regions);
        }
    }

    /**
     * Releases this slot's staging buffers back into the pool.
     *
     * <p>Called once the fence for {@code slot} has been waited on, which is the same point the stream frees its
     * vertex buffer. Calling it earlier would free memory a pending copy still reads.</p>
     */
    void releaseSlot(int slot) {
        // A snapshot belongs to the frame that took it: the next frame's target contents are different.
        snapshotTarget[slot] = 0;
        stagingPool.addAll(pendingStaging[slot]);
        pendingStaging[slot].clear();
        // The copies' buffers go back to their own pool, which the next copy takes from: a pool nothing takes from
        // is a leak, and this one grew by a frame's worth of bytes every time a capture ran.
        transferPool.addAll(pendingTransfers[slot]);
        pendingTransfers[slot].clear();
    }

    /**
     * A descriptor set holding this target's colour as it stands now, for a draw that would otherwise sample the image
     * it is rendering into.
     *
     * <p>The caller must have ended its rendering instance: this moves the target out of the attachment layout, blits
     * it, and puts it back.</p>
     *
     * @param targetTexture the target's colour handle, which is the number the draw asked to sample
     * @return the descriptor set to bind for that sampler
     */
    long snapshotOf(VkCommandBuffer commandBuffer, FrameRenderTarget target, int targetTexture, int slot) {
        boolean fresh = snapshots[slot] == null || snapshots[slot].width() != target.width()
                || snapshots[slot].height() != target.height() || snapshots[slot].format() != target.colorFormat();
        if (fresh) {
            if (snapshots[slot] != null) {
                snapshots[slot].close();
                snapshotSets[slot] = 0L;
            }
            snapshots[slot] = VulkanImage.createColorAttachment(context.device(), context, target.width(),
                    target.height(), target.colorFormat());
            snapshotSets[slot] = descriptors.allocate(snapshots[slot].view(),
                    sampler(new SamplerKey(9728, 9728, 33071, 33071, 0)));
        } else if (snapshotTarget[slot] == targetTexture) {
            return snapshotSets[slot];
        }
        // The rectangle rule the framebuffer copies already use: the same full-frame copy, whose vertical flip
        // blitFromFramebuffer handles.
        FrameDraws.FramebufferCopy whole = new FrameDraws.FramebufferCopy(targetTexture, 0, 0, 0,
                0, 0, target.width(), target.height(), false);
        snapshots[slot].blitFromFramebuffer(commandBuffer, whole, target);
        snapshotTarget[slot] = targetTexture;
        return snapshotSets[slot];
    }

    /** One recorded read-back: where the pixels go and what they were copied into. */
    private record Readback(net.minecraftforge.client.render.vertex.FrameDraws.ReadPixels request, VulkanBuffer buffer,
                            int width, int height, boolean rowsTopDown) {}

    /**
     * Records {@code glReadPixels}: the current target's rectangle into a host-visible buffer.
     *
     * <p>The instance has just been ended by the caller, so the source may leave its attachment layout - the same
     * precondition {@link #copyFromFramebuffer} has.</p>
     */
    void readPixels(VkCommandBuffer commandBuffer, net.minecraftforge.client.render.vertex.FrameDraws.ReadPixels read,
                    FrameRenderTarget target, int slot) {
        int width = Math.max(1, Math.min(read.width(), target.width() - Math.max(0, read.x())));
        int height = Math.max(1, Math.min(read.height(), target.height() - Math.max(0, read.y())));
        // GL's framebuffer origin is the bottom-left and Vulkan's is the top-left, but the two targets do not
        // agree on which of them their rows are stored in. The window's image row 0 is the top of the screen:
        // its viewport is inverted, so GL's top row lands there. A render target's image row 0 is GL's *bottom*
        // row: the stream's matrix is mirrored and the target's viewport mirrors it again, which is also why
        // the sampler flips a target's v when a vanilla shader reads it.
        //
        // So the rectangle sits at a different place in the image for each, and the rows come out the right way
        // up for one and upside down for the other. Reading a render target used to turn its rows over a second
        // time, so a mod that read its own framebuffer got the picture upside down.
        boolean rowsTopDown = !target.flipsVertically();
        int imageY = rowsTopDown
                ? target.height() - Math.max(0, read.y()) - height
                : Math.max(0, read.y());
        imageY = Math.max(0, Math.min(imageY, target.height() - height));
        VulkanBuffer buffer = VulkanBuffer.createReadback(context.device(), context, width * height * 4);
        pendingReads[slot].add(new Readback(read, buffer, width, height, rowsTopDown));

        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageMemoryBarrier2.Buffer toTransfer =
                    org.lwjgl.vulkan.VkImageMemoryBarrier2.calloc(1, stack);
            toTransfer.get(0)
                    .sType$Default()
                    .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT)
                    .oldLayout(org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                    .newLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .image(target.colorImage())
                    .subresourceRange(org.lwjgl.vulkan.VkImageSubresourceRange.calloc(stack)
                            .aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(commandBuffer,
                    org.lwjgl.vulkan.VkDependencyInfo.calloc(stack).sType$Default()
                            .pImageMemoryBarriers(toTransfer));

            // GL's framebuffer origin is the bottom-left and Vulkan's is the top-left, so the rectangle is converted
            // The rectangle's place in the image, and the rows it hands to the caller, are the two halves of
            // the same question: which way up is this target's row 0. The offset is computed above, where the
            // two targets are told apart.
            org.lwjgl.vulkan.VkBufferImageCopy.Buffer region =
                    org.lwjgl.vulkan.VkBufferImageCopy.calloc(1, stack);
            region.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            region.get(0).imageSubresource()
                    .aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            region.get(0).imageOffset().set(Math.max(0, read.x()), imageY, 0);
            region.get(0).imageExtent().set(width, height, 1);
            org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer(commandBuffer, target.colorImage(),
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer.handle(), region);

            // Back to the attachment layout, because the instance is reopened over this image straight afterwards.
            org.lwjgl.vulkan.VkImageMemoryBarrier2.Buffer back =
                    org.lwjgl.vulkan.VkImageMemoryBarrier2.calloc(1, stack);
            back.get(0)
                    .sType$Default()
                    .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT)
                    .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT)
                    .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                    .oldLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                    .image(target.colorImage())
                    .subresourceRange(org.lwjgl.vulkan.VkImageSubresourceRange.calloc(stack)
                            .aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(commandBuffer,
                    org.lwjgl.vulkan.VkDependencyInfo.calloc(stack).sType$Default()
                            .pImageMemoryBarriers(back));
        }
    }

    /**
     * Fills the callers' buffers with the pixels their copies produced.
     *
     * <p>Called once the slot's fence has signalled, which is the first moment the staging buffer holds anything.</p>
     */
    /** Whether this slot has read-backs whose pixels are still to be handed over. */
    boolean hasReads(int slot) {
        return !pendingReads[slot].isEmpty();
    }

    void finishReads(int slot) {
        if (pendingReads[slot].isEmpty()) {
            return;
        }
        for (Readback readback : pendingReads[slot]) {
            try {
                // The window's image is BGRA on every driver measured, and the copy above takes it as it is.
                byte[] bgra = readback.buffer().read(readback.width() * readback.height() * 4);
                net.minecraftforge.client.render.shim.FramebufferPixels.write(bgra, readback.width(),
                        readback.height(), readback.request(), readback.rowsTopDown());
                // The frame dump's own read-back, if this is it: its pixels arrive here, after the frame's fence, so
                // the dump that asked for them cannot contain them and they are written under their own heading.
                FrameDump.onReadback(readback.request().destination(), readback.width(), readback.height());
                // A save's icon is read back at the game's own point in the frame - after the world, before the HUD -
                // so its pixels arrive through this path rather than through the window copy the screenshots use.
                net.minecraftforge.client.render.screenshot.WorldIcon.consume(
                        readback.request().destination(), readback.width(), readback.height());
            } finally {
                readback.buffer().close();
            }
        }
        pendingReads[slot].clear();
    }



    /**
     * Copies part of this frame's framebuffer into a texture.
     *
     * <p><b>Through a buffer, not image to image.</b> {@code vkCmdCopyImage} requires both images to share a format,
     * and they do not have to: the surface is whatever the driver reports and the texture is this renderer's own.
     * A buffer round trip is one extra transfer and no compatibility question, which for a 256x256 blur source once
     * per frame is the right trade.</p>
     *
     * <p>The source rectangle arrives in GL's bottom-up framebuffer coordinates and the destination image is
     * top-down, so the row is flipped here - the same convention the upload path already documents.</p>
     */
    void copyFromFramebuffer(VkCommandBuffer commandBuffer, FrameDraws.FramebufferCopy copy, FrameRenderTarget target,
                             int slot) {
        Entry entry = entries.get(copy.texture());
        boolean adoptedDestination = false;
        if (entry == null) {
            // A texture the render API owns: its image is the mod's, and it receives a scene capture the same way.
            entry = adopted.get(copy.texture());
            adoptedDestination = entry != null;
        }
        if (entry == null) {
            // Resolved by prepareTextures, which runs before the instance opens; landing here means a copy whose
            // destination the frame never declared, so nothing can receive it.
            throw new IllegalStateException("framebuffer copy into texture " + copy.texture()
                    + " that was never resolved for this frame");
        }
        // Clipped, because the caller may name a rectangle larger than the frame - a scene capture is sized by the
        // texture that receives it, and a texture larger than the window is an ordinary thing to want.
        copy = clip(copy, target.width(), target.height());
        if (copy == null) {
            return;
        }
        if (copy.depth()) {
            long sourceDepth = target.depthImage();
            if (sourceDepth == 0L) {
                net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                        "a depth capture from a target with no depth attachment",
                        "the target was created without one, so there is no depth to copy; a mod that reads it gets an"
                                + " empty texture");
                return;
            }
            if (target.depthFormat() != depthFormat) {
                net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                        "a depth capture across two depth formats",
                        "the destination is a " + depthFormat + " image and the source attachment is "
                                + target.depthFormat() + "; a depth copy requires the same format, so this one does not"
                                + " run");
                return;
            }
            VulkanBuffer depthStaging = acquireTransfer(copy.width() * copy.height() * 4);
            pendingTransfers[slot].add(depthStaging);
            entry.image().copyDepthFrom(commandBuffer, copy, sourceDepth, target.width(), target.height(),
                    depthStaging.handle());
            return;
        }
        if (adoptedDestination) {
            // A mod's colour texture need not be the frame's format - its format is the mod's choice - so the copy
            // goes through a blit, which converts between them. The buffer path below is byte-for-byte and would swap
            // that texture's red and blue against a frame that is B8G8R8A8.
            entry.image().blitFromFramebuffer(commandBuffer, copy, target);
            return;
        }
        int copyBytes = copy.width() * copy.height() * 4;
        VulkanBuffer staging = acquireTransfer(copyBytes);
        // Same rule as a texture upload: the copy is recorded, so the bytes are still being read when the frame
        // finishes. Held per slot and released with the rest of that slot's transfers. Keeping it in a single field
        // instead meant releasing the current slot freed the buffer another slot was still reading, which is exactly
        // what the validation layers reported as destroying a buffer in use.
        pendingTransfers[slot].add(staging);
        entry.image().copyFromFramebuffer(commandBuffer, copy, target, staging.handle());
    }

    /** The part of a copy's rectangle that lies inside the frame, or {@code null} when none of it does. */
    static FrameDraws.@org.jspecify.annotations.Nullable FramebufferCopy clip(
            FrameDraws.FramebufferCopy copy, int frameWidth, int frameHeight) {
        if (copy.x() >= 0 && copy.y() >= 0 && copy.x() + copy.width() <= frameWidth
                && copy.y() + copy.height() <= frameHeight) {
            return copy;
        }
        // The rectangle's two corners, clipped independently. Clamping only the origin is the version that looks
        // right and is not: a rectangle starting at -20 with a width of 100 would keep its full width and read 20
        // texels past the far edge.
        int x0 = Math.max(0, copy.x());
        int y0 = Math.max(0, copy.y());
        int x1 = Math.min(frameWidth, copy.x() + copy.width());
        int y1 = Math.min(frameHeight, copy.y() + copy.height());
        if (x1 <= x0 || y1 <= y0) {
            return null;
        }
        // The destination moves with the origin, so a clipped capture lands where the visible part belongs rather than
        // shifted by however much was cut off.
        int dx = x0 - copy.x();
        int dy = y0 - copy.y();
        return new FrameDraws.FramebufferCopy(copy.texture(), copy.level(), copy.xOffset() + dx, copy.yOffset() + dy,
                x0, y0, x1 - x0, y1 - y0, copy.depth());
    }

    /**
     * The byte order this renderer uses, with the encoding the render target requires.
     *
     * <p>{@code B8G8R8A8} because the texture backend holds {@code 0xAARRGGBB} ints, which on a little-endian machine
     * is already the B, G, R, A order a {@code GL_BGRA} upload describes.</p>
     */
    private int textureFormat() {
        return srgbTextures
                ? org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_SRGB
                : org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
    }

    /**
     * The device image a texture needs, which depends on what its contents are.
     *
     * <p>A depth capture is a different kind of image: one depth value per texel, a DEPTH-only view so a shader can
     * sample it, and no mip chain. Everything else is the colour image this renderer has always made, with the chain
     * the game uploaded.</p>
     */
    private VulkanImage creationFor(TextureImage image) {
        return image.depth()
                ? VulkanImage.createDepthTexture(context.device(), context, image.width(), image.height(), depthFormat)
                : VulkanImage.create(context.device(), context, image.width(), image.height(), textureFormat(),
                        image.levelCount());
    }

    /** Whether a texture has been filled by a framebuffer copy, and is therefore sampled u-reversed. */
    boolean isFramebufferTarget(int texture) {
        return source.isFramebufferTarget(texture);
    }

    /**
     * Resolves a texture and reports the image and sampler behind it, for a descriptor set that is not the draw's own.
     *
     * <p>Used for the lightmap, which is one image every draw reads: it goes in set 1 rather than travelling with each
     * draw, so what is wanted is the image view and sampler rather than a ready set.</p>
     */
    long[] resolveForSharedSet(int textureId, VkCommandBuffer commandBuffer, int slot) {
        long set = descriptorSet(textureId, commandBuffer, slot);
        Entry entry = entries.get(textureId);
        if (entry == null) {
            return null;
        }
        return new long[] {entry.image().view(), sampler(entry.sampler()), set};
    }

    /** The stand-in set a draw uses when nothing is bound. */
    long whiteDescriptorSet() {
        return whiteSet;
    }

    /**
     * Reserves a texture handle for a render target, before its image exists.
     *
     * <p>The handle comes from the texture backend's own namespace, so it cannot collide with a texture the game
     * creates later - which a hand-picked number could. Until {@link #attachExternal} is called, sampling it gives the
     * white stand-in, which is also what a GL framebuffer texture with no storage does.</p>
     */
    int createExternal() {
        return source.create();
    }

    /**
     * Points a reserved handle at a render target's colour attachment.
     *
     * <p>Called again on resize (new view, same handle) and when the game changes the filter (new sampler, same view);
     * the set is reallocated in both cases because the old one would still name the old image or sampler. Descriptor
     * sets are not freed individually - the pool owns them - so this leaks one set per resize, which is bounded by how
     * often the game resizes a framebuffer.</p>
     */
    void attachExternal(int textureId, long view, int width, int height, long sampler) {
        if (closed) {
            return;
        }
        long set = descriptors.allocate(view, sampler);
        externals.put(textureId, new External(view, sampler, set, width, height));
    }

    /**
     * Releases a reserved handle.
     *
     * <p>{@code source.delete} is called as well: the id came from that backend's allocator, and leaving it registered
     * would make the game's own {@code deleteTexture} on a resurrected id mean something it does not.</p>
     */
    void releaseExternal(int textureId) {
        if (closed) {
            return;
        }
        externals.remove(textureId);
        source.delete(textureId);
    }

    /** Whether a handle is registered as a render target's colour attachment. */
    boolean hasExternal(int textureId) {
        return externals.containsKey(textureId);
    }

    /**
     * Registers an image the caller owns, and answers the handle it is bound and sampled by.
     *
     * <p>The handle comes from the same allocator the game's texture names do, so a mod's texture and a game texture
     * are the same kind of number everywhere downstream - which is what lets one descriptor-set writer serve both.</p>
     */
    int adopt(VulkanImage image, SamplerKey sampler) {
        int textureId = source.create();
        long handle = sampler(sampler);
        long set = descriptors.allocate(image.view(), handle);
        Long2LongMap sets = new Long2LongOpenHashMap();
        sets.put(handle, set);
        adopted.put(textureId, new Entry(image, sampler, sets, set, -1L));
        return textureId;
    }

    /** Releases a handle {@link #adopt} returned. The image is the caller's to close. */
    void releaseAdopted(int textureId) {
        adopted.remove(textureId);
        source.delete(textureId);
    }

    /**
     * The image and sampler one binding reads, with the sampler this draw named rather than the texture's own.
     *
     * <p><b>This is what decoupling samplers is for.</b> The same image under two filters is two samplers and one set
     * of pixels; the sampler is a cached object, so asking for a different one costs a map lookup and, the first time,
     * a {@code vkCreateSampler}.</p>
     *
     * @param textureId an adopted handle, or {@code 0} for "nothing bound"
     * @param sampler   the sampler this binding uses, or {@code null} for the texture's default
     * @return the binding, or {@code null} when the handle is not an adopted image
     */
    @org.jspecify.annotations.Nullable
    ImageBinding adoptedBinding(int textureId, @org.jspecify.annotations.Nullable SamplerKey sampler) {
        Entry entry = adopted.get(textureId);
        if (entry == null) {
            return null;
        }
        long handle = sampler != null ? sampler(sampler) : sampler(entry.sampler());
        return new ImageBinding(entry.image().view(), handle);
    }

    /**
     * Copies host pixels into an adopted image's level 0 and leaves it sampleable.
     *
     * <p>The bytes go back to back into a staging buffer and the copy takes its extent from the image, so the caller's
     * buffer is exactly {@code width * height * 4} bytes and the row pitch question does not arise.</p>
     */
    void uploadAdopted(VkCommandBuffer commandBuffer, int slot, int textureId, byte[] pixels) {
        Entry entry = adopted.get(textureId);
        if (entry == null) {
            return;
        }
        VulkanBuffer staging = acquireStaging(pixels.length);
        org.lwjgl.system.MemoryUtil.memByteBuffer(staging.mappedAddress(), (int) staging.size()).put(0, pixels);
        pendingStaging[slot].add(staging);
        entry.image().upload(commandBuffer, staging.handle());
    }

    /** What an unbound sampler reads: opaque white, the same stand-in GL's default texture is. */
    ImageBinding whiteBinding() {
        return new ImageBinding(white.view(), whiteSampler);
    }

    /**
     * The sampler a {@code SamplerDesc} names, in the numbers this class already keys samplers by.
     *
     * <p>The filters and wraps are the GL ones because that is what {@link SamplerKey} was built for; an API that
     * named its own enums would need a second key type and a second cache, and the two would disagree about which
     * sampler a pair of descriptions means.</p>
     */
    static SamplerKey samplerKeyFor(net.minecraftforge.client.render.api.SamplerDesc desc) {
        int maxLevel = desc.mips() == null ? 0 : desc.mips().max();
        return new SamplerKey(filter(desc.min()), filter(desc.mag()), wrap(desc.wrapS()), wrap(desc.wrapT()),
                maxLevel);
    }

    private static int filter(net.minecraftforge.client.render.api.SamplerDesc.Filter filter) {
        return switch (filter) {
            case NEAREST -> 9728;
            case LINEAR -> 9729;
        };
    }

    private static int wrap(net.minecraftforge.client.render.api.SamplerDesc.Wrap wrap) {
        return switch (wrap) {
            case REPEAT -> 10497;
            case CLAMP -> 33071;
            case MIRRORED_REPEAT -> 33648;
        };
    }

    /**
     * A sampler for a render target, from the GL filter the game asked for.
     *
     * <p>Only the filter matters here: a framebuffer texture is sampled at its own size with no mip chain, and
     * clamping is what stops a pass reading past the edge of the image it is processing.</p>
     */
    long renderTargetSampler(int glFilter) {
        return sampler(new SamplerKey(glFilter, glFilter, 33071, 33071, 0));
    }

    /**
     * A sampler for the given GL sampler parameters, able to read {@code maxLevel} mip levels.
     *
     * <p>Repeat is the default for the wrapping modes and linear for the filters, because that is what GL's own
     * defaults are - {@code GL_REPEAT}, {@code GL_LINEAR} and {@code GL_NEAREST_MIPMAP_LINEAR}. A texture whose game
     * code never set a parameter has {@link TextureImage#UNSET} here, and answering with the GL default is what makes
     * an unchanged atlas look identical rather than subtly different.</p>
     *
     * <p><b>The four mipmap min filters split into two questions.</b> GL names them as a pair - one filter inside a
     * level and one between levels - and Vulkan asks the same two questions as {@code minFilter} and
     * {@code mipmapMode}. {@code GL_NEAREST_MIPMAP_NEAREST}, {@code GL_LINEAR_MIPMAP_NEAREST},
     * {@code GL_NEAREST_MIPMAP_LINEAR} and {@code GL_LINEAR_MIPMAP_LINEAR} are exactly the four combinations, so the
     * mapping is a decode rather than a choice. When there is no chain to read, the LOD range is pinned to level 0
     * regardless of what the filter asks for: a sampler that offers levels an image does not have is undefined
     * behaviour, and the four filters above are also what a one-level texture wants anyway.</p>
     */
    private long sampler(SamplerKey key) {
        int min = key.minFilter();
        int mag = key.magFilter();
        boolean mipmapped = mipmapped(min) && key.maxLevel() > 0;

        Long existing = samplers.get(key);
        if (existing != null) {
            return existing;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType$Default()
                    .magFilter(vkFilter(mag))
                    .minFilter(vkFilter(min))
                    .mipmapMode(mipmapped && interLevelLinear(min)
                            ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(addressMode(key.wrapS()))
                    .addressModeV(addressMode(key.wrapT()))
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK);
            info.minLod(0.0f).maxLod(mipmapped ? key.maxLevel() : 0.0f);
            LongBuffer out = stack.mallocLong(1);
            VkCheck.check(vkCreateSampler(context.device(), info, null, out), "vkCreateSampler");
            long sampler = out.get(0);
            samplers.put(key, sampler);
            return sampler;
        }
    }

    /** The four GL min filters that read a mip chain; {@code GL_NEAREST} and {@code GL_LINEAR} read level 0 alone. */
    static boolean mipmapped(int glMinFilter) {
        return glMinFilter >= 9984 && glMinFilter <= 9987;
    }

    /** {@code GL_NEAREST_MIPMAP_LINEAR} and {@code GL_LINEAR_MIPMAP_LINEAR} interpolate between levels. */
    static boolean interLevelLinear(int glMinFilter) {
        return glMinFilter == 9986 || glMinFilter == 9987;
    }

    /** GL's filter to Vulkan's: within a level, {@code 9985} and {@code 9987} are the linear halves of their pairs. */
    static int vkFilter(int glFilter) {
        return switch (glFilter) {
            case 9729, 9985, 9987 -> VK_FILTER_LINEAR; // GL_LINEAR, GL_LINEAR_MIPMAP_NEAREST, GL_LINEAR_MIPMAP_LINEAR
            default -> VK_FILTER_NEAREST;
        };
    }

    private static int addressMode(int glWrap) {
        return switch (glWrap) {
            case 10497 -> VK_SAMPLER_ADDRESS_MODE_REPEAT;          // GL_REPEAT
            case 33648 -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT; // GL_MIRRORED_REPEAT
            case 33071 -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;   // GL_CLAMP_TO_EDGE
            // UNSET and GL_CLAMP (which desktop GL removed) both become CLAMP_TO_EDGE: clamping is what a GUI
            // texture wants, and revealing the opposite edge is the failure nobody wants.
            default -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        };
    }

    @Override
    public void close() {
        closed = true;
        if (TEXTURE_PROBE) {
            LOGGER.info("probe: textures with a mip chain: {}, {} MB of levels uploaded, {} images live",
                    chainedTextures, chainedBytes >> 20, entries.size());
        }
        for (int slot = 0; slot < pendingStaging.length; slot++) {
            releaseSlot(slot);
        }
        for (VulkanBuffer buffer : stagingPool) {
            buffer.close();
        }
        stagingPool.clear();
        for (Entry entry : entries.values()) {
            entry.image().close();
            for (Long2LongMap.Entry named : entry.setsBySampler().long2LongEntrySet()) {
                descriptors.free(named.getLongValue());
            }
        }
        entries.clear();
        // The images behind these belong to render targets, which destroy them; only the sets go with the pool.
        externals.clear();
        for (long sampler : samplers.values()) {
            vkDestroySampler(context.device(), sampler, null);
        }
        samplers.clear();
        white.close();
        // whiteSampler is not destroyed separately: it came out of sampler(), so it is already in the map above and
        // destroying it twice is what the validation layers reported as "Couldn't find VkSampler Object".
    }
}
