package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.vertex.FrameDraws;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.vkAllocateMemory;
import static org.lwjgl.vulkan.VK10.vkBindImageMemory;
import static org.lwjgl.vulkan.VK10.vkCreateImage;
import static org.lwjgl.vulkan.VK10.vkCreateImageView;
import static org.lwjgl.vulkan.VK10.vkDestroyImage;
import static org.lwjgl.vulkan.VK10.vkDestroyImageView;
import static org.lwjgl.vulkan.VK10.vkFreeMemory;
import static org.lwjgl.vulkan.VK10.vkGetImageMemoryRequirements;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceMemoryProperties;
import static org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2;

/**
 * One sampled 2D image: device-local, optimally tiled, with the mip chain the game uploaded.
 *
 * <p><b>Format {@code B8G8R8A8_UNORM} is the pixel contract, not a choice.</b> The texture backend holds
 * {@code 0xAARRGGBB} ints, which on a little-endian machine is the byte order B, G, R, A - the same bytes a GL
 * {@code GL_BGRA} upload describes. Naming that byte order in the image format means the staging copy is a
 * {@code memcpy} with no channel swizzle, and neither side has to remember which order the other meant.</p>
 *
 * <p><b>Rows are flipped at upload, not at sample.</b> GL's texture origin is the bottom-left and Vulkan's is the
 * top-left, so the same vertex coordinates would sample a mirrored image. Flipping here keeps every sampler
 * coordinate in the game's own convention - the one vanilla computed and the one a mod passes to
 * {@code glTexCoord2f} - instead of making the shader the only place that knows the image is upside down.</p>
 *
 * <p><b>Uploads are recorded into the caller's command buffer.</b> There is no separate submit: a texture is created
 * in the frame that first samples it, and that frame is already recording. The consequence is that the staging
 * buffer has to outlive the recording, so its owner keeps it until the frame's fence has been waited on - the same
 * rule the stream's vertex buffer follows.</p>
 */
final class VulkanImage implements AutoCloseable {

    private final VkDevice device;
    private final long image;
    private final long memory;
    private final long view;
    /**
     * A second view over the same image, for one that is both attached and sampled: {@code 0} when the image has only
     * the one. A sampled depth view may not claim the stencil aspect and a stencil attachment may not leave it out,
     * so an image that is both needs two views - see {@link #createSampleableDepth}.
     */
    private final long attachmentView;
    private final int width;
    private final int height;
    private final int format;
    /** How many levels the image holds; 1 for everything that is not an uploaded texture with a chain. */
    private final int mipLevels;
    /** The device allocation this image holds, so {@link #liveBytes()} can be kept honest on release. */
    private final long memorySize;
    /** Whether this image has been in a layout it can be copied into and sampled from. */
    private boolean initialised;

    /**
     * Every image created and destroyed through this class, so a shutdown can say whether they balanced.
     *
     * <p>The validation layers already report a leaked image at {@code vkDestroyDevice}, but they report it once per
     * run, at the very end, and only while the layers are loaded. A counter that is always maintained answers the same
     * question at every shutdown, and it is what makes "a ShaderGroup's targets are released when the group goes" a
     * measurement rather than an assumption.</p>
     */
    private static int created;
    private static int destroyed;

    /** Copies of an image into host or scissor memory; counted so a frame can prove it did not add any.</p> */
    private static int copies;

    static void recordCopy() {
        copies++;
    }

    static int createdCount() {
        return created;
    }

    /** Device bytes held by live images of this class, so growth shows up in the periodic report. */
    private static long bytesLive;

    static long liveBytes() {
        return bytesLive;
    }

    static int destroyedCount() {
        return destroyed;
    }

    static int copyCount() {
        return copies;
    }

    private VulkanImage(VkDevice device, long image, long memory, long view, long attachmentView, int width,
                        int height, int format, int mipLevels, long memorySize) {
        this.device = device;
        this.image = image;
        this.memory = memory;
        this.view = view;
        this.attachmentView = attachmentView;
        this.width = width;
        this.height = height;
        this.format = format;
        this.mipLevels = mipLevels;
        this.memorySize = memorySize;
    }

    /** How many mip levels this image has. */
    int mipLevels() {
        return mipLevels;
    }

    /** The driver's handle, so a validation message that names an image can be read against the probe's log. */
    long handle() {
        return image;
    }

    int format() {
        return format;
    }

    /** The image itself, for a barrier. Drawing goes through the view; layouts are a property of the image. */
    long image() {
        return image;
    }

    long view() {
        return view;
    }

    /**
     * The view to attach to a rendering instance: the image's second view when it has one, its only view otherwise.
     *
     * <p>Sampling goes through {@link #view()}, which for a depth image this backend both attaches and samples is the
     * one that leaves the stencil half out.</p>
     */
    long attachmentView() {
        return attachmentView != 0L ? attachmentView : view;
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    static VulkanImage create(VkDevice device, VulkanContext context, int width, int height) {
        return create(device, context, width, height, VK_FORMAT_B8G8R8A8_UNORM);
    }

    /**
     * An image that is drawn into: the colour attachment of a render target.
     *
     * <p>Same lighting-up path as an uploaded texture - one image, one allocation, one view - but with
     * {@code COLOR_ATTACHMENT} in its usage, which is the one thing a texture image cannot be given retroactively.
     * {@code TRANSFER_SRC} is kept so a target can still be read back (a screenshot of an offscreen pass), and
     * {@code SAMPLED} is the point: a render target is sampled by the next pass.</p>
     */
    static VulkanImage createColorAttachment(VkDevice device, VulkanContext context, int width, int height,
                                             int format) {
        return create(device, context, width, height, format,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT, "colour attachment");
    }

    /**
     * An image that is depth-tested against: the depth attachment of a render target.
     *
     * <p>Its aspect is DEPTH|STENCIL, and that difference is the whole reason this exists next to the colour one: a
     * view of a depth image that claims COLOR is rejected by the validation layers, a depth attachment without
     * {@code DEPTH_STENCIL_ATTACHMENT} in its usage cannot be rendered to at all, and a view that leaves out the
     * stencil aspect cannot be attached as a stencil target - which is what a mod's {@code glStencilFunc} needs.</p>
     */
    static VulkanImage createDepth(VkDevice device, VulkanContext context, int width, int height, int format) {
        // DEPTH|STENCIL, not DEPTH: every depth format this backend picks carries 8 stencil bits, and a view whose
        // aspect leaves them out cannot be used as a stencil attachment at all. The stencil aspect costs nothing when
        // nothing writes to it, and asking for it later would mean recreating every target and every image view.
        return create(device, context, width, height, format,
                org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT
                        | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                        | org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT, "depth attachment");
    }

    /**
     * A depth image that is both rendered into and sampled, as the render API's depth attachment.
     *
     * <p>It is the one image here with two views, because the two uses want opposite aspects: the sampled view is
     * DEPTH alone, since a view that also claims the stencil half cannot be sampled at all, and the view attached to
     * a rendering instance is DEPTH|STENCIL, since a depth attachment whose view leaves the stencil out cannot be a
     * stencil attachment - which is what a mod's mask effect needs.</p>
     */
    static VulkanImage createSampleableDepth(VkDevice device, VulkanContext context, int width, int height,
                                             int format) {
        return create(device, context, width, height, format,
                org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT
                        | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                        // TRANSFER_DST as well: a scene capture copies the frame's depth into an image like this one,
                        // and a copy into an image without that usage bit is rejected at record time.
                        | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT, "sampled depth attachment", 1,
                org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                        | org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT);
    }

    /**
     * An image that holds a copy of a depth attachment, for a shader to sample.
     *
     * <p>Not a depth <i>attachment</i>: no pipeline renders into this one. The aspect is DEPTH alone because a view
     * used as a sampled image may not claim the stencil half, which is the one thing an attachment view can do that a
     * sampling view cannot. Usage carries both transfer directions - one to receive the copy and one so a copy of this
     * image would still be legal - and {@code SAMPLED}, which is the point of it.</p>
     */
    static VulkanImage createDepthTexture(VkDevice device, VulkanContext context, int width, int height, int format) {
        return create(device, context, width, height, format,
                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT, "sampled depth");
    }

    /**
     * Creates an image with an explicit format.
     *
     * <p>Used for textures that receive a framebuffer copy: the framebuffer holds sRGB-encoded values, so the image
     * has to say so for sampling to decode them. Uploaded file data stays on the plain UNORM format, because that is
     * the convention every other uploaded texture already follows.</p>
     */
    static VulkanImage create(VkDevice device, VulkanContext context, int width, int height, int format) {
        return create(device, context, width, height, format, 1);
    }

    /**
     * An uploaded texture, with {@code mipLevels} levels.
     *
     * <p>The level size rule is Vulkan's: each level is {@code max(1, level 0 >> level)}, which is exactly how
     * vanilla builds its chain, so the sizes are derived rather than passed in.</p>
     */
    static VulkanImage create(VkDevice device, VulkanContext context, int width, int height, int format,
                              int mipLevels) {
        // TRANSFER_SRC as well, so the upload verification can read the image back. Without it the copy is invalid -
        // the validation layers named it as VUID-vkCmdCopyImageToBuffer-srcImage-00186 - and an invalid copy that
        // happens to work is not a verification.
        return create(device, context, width, height, format,
                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                        | VK_IMAGE_USAGE_SAMPLED_BIT,
                org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT, "texture", mipLevels);
    }

    private static VulkanImage create(VkDevice device, VulkanContext context, int width, int height, int format,
                                      int usage, int aspect, String what) {
        return create(device, context, width, height, format, usage, aspect, what, 1);
    }

    private static VulkanImage create(VkDevice device, VulkanContext context, int width, int height, int format,
                                      int usage, int aspect, String what, int mipLevels) {
        return create(device, context, width, height, format, usage, aspect, what, mipLevels, 0);
    }

    private static VulkanImage create(VkDevice device, VulkanContext context, int width, int height, int format,
                                      int usage, int aspect, String what, int mipLevels, int attachmentAspect) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("an " + what + " needs a positive size, got " + width + "x" + height);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo createInfo = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(mipLevels)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    // Left UNDEFINED so the first upload's barrier does not have to claim contents it never had.
                    .initialLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            createInfo.extent().width(width).height(height).depth(1);
            LongBuffer imageOut = stack.mallocLong(1);
            VkCheck.check(vkCreateImage(device, createInfo, null, imageOut), "vkCreateImage");
            long image = imageOut.get(0);

            long memory = 0L;
            long view = 0L;
            long attachmentView = 0L;
            try {
                VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
                vkGetImageMemoryRequirements(device, image, requirements);
                VkMemoryAllocateInfo allocateInfo = VkMemoryAllocateInfo.calloc(stack)
                        .sType$Default()
                        .allocationSize(requirements.size())
                        .memoryTypeIndex(deviceLocal(context, requirements.memoryTypeBits(), stack));
                LongBuffer memoryOut = stack.mallocLong(1);
                VkCheck.check(vkAllocateMemory(device, allocateInfo, null, memoryOut), "vkAllocateMemory");
                memory = memoryOut.get(0);
                VulkanMemoryProbe.allocated();
                VkCheck.check(vkBindImageMemory(device, image, memory, 0L), "vkBindImageMemory");

                view = createView(device, image, stack, format, aspect, mipLevels);
                if (attachmentAspect != 0) {
                    attachmentView = createView(device, image, stack, format, attachmentAspect, mipLevels);
                }
                created++;
                bytesLive += requirements.size();
                return new VulkanImage(device, image, memory, view, attachmentView, width, height, format, mipLevels,
                        requirements.size());
            } catch (RuntimeException e) {
                if (attachmentView != 0L) {
                    vkDestroyImageView(device, attachmentView, null);
                }
                if (view != 0L) {
                    vkDestroyImageView(device, view, null);
                }
                if (memory != 0L) {
                    vkFreeMemory(device, memory, null);
                    VulkanMemoryProbe.freed();
                }
                vkDestroyImage(device, image, null);
                destroyed++;
                throw e;
            }
        }
    }

    private static long createView(VkDevice device, long image, MemoryStack stack, int format, int aspect,
                                   int mipLevels) {
        org.lwjgl.vulkan.VkImageViewCreateInfo viewInfo = org.lwjgl.vulkan.VkImageViewCreateInfo.calloc(stack)
                .sType$Default()
                .image(image)
                .viewType(VK_IMAGE_VIEW_TYPE_2D)
                .format(format);
        VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
                .aspectMask(aspect)
                .baseMipLevel(0)
                .levelCount(mipLevels)
                .baseArrayLayer(0)
                .layerCount(1);
        viewInfo.subresourceRange(range);
        LongBuffer viewOut = stack.mallocLong(1);
        VkCheck.check(vkCreateImageView(device, viewInfo, null, viewOut), "vkCreateImageView");
        return viewOut.get(0);
    }

    /**
     * Copies {@code staging} (already flipped into Vulkan's top-down order) into this image and leaves it sampleable.
     *
     * <p>One copy command with a region per level: the levels are the game's own data, already in host memory, and
     * {@code VkBufferImageCopy} carries its own buffer offset, so the whole chain costs one call rather than one per
     * level.</p>
     *
     * @param staging a buffer holding every level back to back, {@code B8G8R8A8}, level 0 first
     */
    void upload(VkCommandBuffer commandBuffer, long staging) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transition(commandBuffer, stack,
                    initialised ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                            : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(mipLevels, stack);
            long offset = 0L;
            for (int level = 0; level < mipLevels; level++) {
                int levelWidth = Math.max(1, width >> level);
                int levelHeight = Math.max(1, height >> level);
                region.get(level)
                        .bufferOffset(offset)
                        // Zero means "tightly packed at the image's width", which is how the staging data is built.
                        .bufferRowLength(0)
                        .bufferImageHeight(0);
                region.get(level).imageOffset().x(0).y(0).z(0);
                region.get(level).imageExtent().width(levelWidth).height(levelHeight).depth(1);
                region.get(level).imageSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(level).baseArrayLayer(0).layerCount(1);
                offset += (long) levelWidth * levelHeight * 4L;
            }
            org.lwjgl.vulkan.VK10.vkCmdCopyBufferToImage(commandBuffer, staging, image,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);

            transition(commandBuffer, stack,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT);
            initialised = true;
        }
    }

    /**
     * Copies one or more sub-regions from {@code staging} into this image and leaves it sampleable.
     */
    void subUpload(VkCommandBuffer commandBuffer, long staging, org.lwjgl.vulkan.VkBufferImageCopy.Buffer regions) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transition(commandBuffer, stack,
                    initialised ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                            : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

            org.lwjgl.vulkan.VK10.vkCmdCopyBufferToImage(commandBuffer, staging, image,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);

            transition(commandBuffer, stack,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT);
            initialised = true;
        }
    }



    /**
     * Records a copy of this image into {@code destination}, leaving the image sampleable again.
     *
     * <p>For the upload verification, and deliberately part of the same command buffer as the upload: it reads
     * exactly what the upload wrote, with no second submission to reason about.</p>
     *
     * @param destination a host-visible buffer of at least {@code width * height * 4} bytes
     */
    void copyTo(VkCommandBuffer commandBuffer, long destination) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transition(commandBuffer, stack,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            region.get(0).imageOffset().x(0).y(0).z(0);
            region.get(0).imageExtent().width(width).height(height).depth(1);
            region.get(0).imageSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer(commandBuffer, image,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, destination, region);
            recordCopy();

            transition(commandBuffer, stack,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT);
        }
    }

    /**
     * Copies a rectangle of the frame's framebuffer into this image, through {@code staging}.
     *
     * @param staging host-visible memory of at least {@code copy.width() * copy.height() * 4} bytes
     */
    /**
     * Where source row {@code row} of a framebuffer copy lands in the destination image.
     *
     * <p>GL maps the source rectangle's lower-left corner to texel row {@code yOffset}, and the staging buffer holds
     * the rectangle top row first, so the mapping reverses. Split out because a sign error here is a picture that is
     * upside down and nothing else - the turret camera showed exactly that.</p>
     */
    static int destinationRow(int row, int height, int yOffset) {
        return yOffset + height - 1 - row;
    }

    /**
     * Copies a rectangle of the frame's colour into this image by blitting it.
     *
     * <p>For a destination whose format is not the frame's, which is every capture the render API takes: the frame is
     * {@code B8G8R8A8} and a mod's texture is {@code R8G8B8A8}, so a byte-for-byte copy swaps red and blue - measured,
     * a captured corner came back with its colours transposed. A blit converts between the two by the formats' own
     * channel definitions, and its flipped destination offsets give the same row order the buffer path produces.</p>
     */
    void blitFromFramebuffer(VkCommandBuffer commandBuffer, FrameDraws.FramebufferCopy copy, FrameRenderTarget target) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transitionExternal(commandBuffer, stack, target.colorImage(),
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT,
                    target.width(), target.height());
            transition(commandBuffer, stack,
                    initialised ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                            : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT);

            int topDownY = target.height() - copy.y() - copy.height();
            org.lwjgl.vulkan.VkImageBlit.Buffer region = org.lwjgl.vulkan.VkImageBlit.calloc(1, stack);
            region.get(0).srcSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            region.get(0).dstSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            // Source rows top-down, destination rows inverted: the same orientation the buffer path produces.
            region.get(0).srcOffsets(0).set(copy.x(), topDownY, 0);
            region.get(0).srcOffsets(1).set(copy.x() + copy.width(), topDownY + copy.height(), 1);
            region.get(0).dstOffsets(0).set(copy.xOffset(), copy.yOffset() + copy.height(), 0);
            region.get(0).dstOffsets(1).set(copy.xOffset() + copy.width(), copy.yOffset(), 1);
            org.lwjgl.vulkan.VK10.vkCmdBlitImage(commandBuffer, target.colorImage(),
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region,
                    org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST);
            recordCopy();

            transition(commandBuffer, stack,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT);
            initialised = true;
            transitionExternal(commandBuffer, stack, target.colorImage(),
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT,
                    target.width(), target.height());
        }
    }

    void copyFromFramebuffer(VkCommandBuffer commandBuffer, FrameDraws.FramebufferCopy copy,
                             FrameRenderTarget target, long staging) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int frameWidth = target.width();
            int frameHeight = target.height();

            // The instance has just been ended, so the source is free to leave its attachment layout.
            transitionExternal(commandBuffer, stack, target.colorImage(),
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT, frameWidth, frameHeight);

            // GL's framebuffer origin is the bottom-left; Vulkan's is the top-left. Converting here keeps the caller
            // speaking the game's coordinates, which is what the patch that calls this already does.
            int topDownY = frameHeight - copy.y() - copy.height();
            VkBufferImageCopy.Buffer toBuffer = VkBufferImageCopy.calloc(1, stack);
            toBuffer.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            toBuffer.get(0).imageOffset().x(copy.x()).y(topDownY).z(0);
            toBuffer.get(0).imageExtent().width(copy.width()).height(copy.height()).depth(1);
            toBuffer.get(0).imageSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer(commandBuffer, target.colorImage(),
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, staging, toBuffer);
            recordCopy();

            transitionExternal(commandBuffer, stack, target.colorImage(),
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT, frameWidth, frameHeight);

            // The staging buffer has just been written by the copy above and is read by the copy below. Two transfer
            // operations on one buffer are a write-then-read hazard, and without this barrier the second copy is
            // free to read what the buffer held before the first one ran - which is zeros. Measured: the staging
            // buffer held the correct panorama while the texture stayed empty, so the draws sampling it blended
            // nothing and the background looked like it was never drawn.
            org.lwjgl.vulkan.VkMemoryBarrier2.Buffer bufferBarrier = org.lwjgl.vulkan.VkMemoryBarrier2.calloc(1, stack);
            bufferBarrier.get(0)
                    .sType$Default()
                    .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT)
                    .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT)
                    .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT);
            org.lwjgl.vulkan.VkDependencyInfo bufferDependency = org.lwjgl.vulkan.VkDependencyInfo.calloc(stack)
                    .sType$Default()
                    .pMemoryBarriers(bufferBarrier);
            vkCmdPipelineBarrier2(commandBuffer, bufferDependency);

            // This image is where the copy lands, so it goes to TRANSFER_DST and back.
            //
            // The old layout is only SHADER_READ_ONLY once the image has been written at least once. A texture that
            // is never uploaded and only ever filled by this copy - the main menu's backdrop is exactly that - is
            // still in UNDEFINED on its first pass, and declaring a layout it is not in leaves the contents
            // undefined: the copy landed in the staging buffer and the texture stayed empty, so every draw that
            // sampled it blended nothing. upload() already had this distinction; the two copy paths did not.
            transition(commandBuffer, stack,
                    initialised ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                            : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

            // Rows reversed, which is what the GL call means.
            //
            // glCopyTexImage2D and glCopyTexSubImage2D map the *lower* left corner of the source rectangle to texel
            // row yOffset, so the framebuffer's bottom row lands on the destination's row 0. This framebuffer's row 0
            // is the top of the screen and this image's row 0 is the row a sampler reads at v = 0, so a straight copy
            // puts the picture in upside down: measured on TurretMod's turret camera, whose own draw rotates the
            // texture 180 degrees (it compensates for GL's flip) and therefore showed the ground above the sky.
            //
            // The straight copy this replaces was decided on the main menu's blur, which draws the copy back with a
            // rotated quad - and those draws are skipped by the stream (see VulkanStream's twelve-vertex rule), so the
            // evidence for it was gone and what remained was the wrong orientation for every other caller.
            //
            // Reversing costs one copy command per row, because neither vkCmdCopyBufferToImage nor a blit can turn
            // rows around. The turret camera copies 48 of them once a second; the main menu copies 256 three times a
            // frame, which is the price of a correct orientation and is bounded by that screen.
            int rowBytes = copy.width() * 4;
            VkBufferImageCopy.Buffer toImage = VkBufferImageCopy.calloc(1, stack);
            toImage.get(0).bufferRowLength(0).bufferImageHeight(0);
            toImage.get(0).imageExtent().width(copy.width()).height(1).depth(1);
            toImage.get(0).imageSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(copy.level()).baseArrayLayer(0).layerCount(1);
            for (int row = 0; row < copy.height(); row++)
            {
                // Source row 0 is the rectangle's top, so it has to land on the destination's last row.
                toImage.get(0).bufferOffset((long) row * rowBytes);
                toImage.get(0).imageOffset().x(copy.xOffset())
                        .y(destinationRow(row, copy.height(), copy.yOffset())).z(0);
                org.lwjgl.vulkan.VK10.vkCmdCopyBufferToImage(commandBuffer, staging, image,
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, toImage);
            }

            transition(commandBuffer, stack,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT);
            initialised = true;
        }
    }



    /** A layout transition for an image this object does not own, such as the frame's colour attachment. */
    /**
     * Moves an image this class does not own into a transfer layout, or back out of one.
     *
     * <p>For the blit, whose two ends can both be bare handles - the window's image, a render target's - and neither is
     * a {@code VulkanImage}. The stages and access masks are the copy stages on both sides, which is what a transfer
     * is.</p>
     */
    static void transitionForTransfer(VkCommandBuffer commandBuffer, MemoryStack stack, long image, int oldLayout,
                                      int newLayout) {
        transitionExternal(commandBuffer, stack, image, oldLayout, newLayout,
                org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT, 0, 0);
    }

    private static void transitionAspect(VkCommandBuffer commandBuffer, MemoryStack stack, long image, int aspect,
                                         int oldLayout, int newLayout) {
        VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT)
                .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_MEMORY_WRITE_BIT)
                .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT
                        | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT)
                .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .image(image);
        barrier.get(0).subresourceRange()
                .aspectMask(aspect).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
        vkCmdPipelineBarrier2(commandBuffer, org.lwjgl.vulkan.VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pImageMemoryBarriers(barrier));
    }

    private static void transitionExternal(VkCommandBuffer commandBuffer, MemoryStack stack, long image,
                                           int oldLayout, int newLayout, long sourceStage, long sourceAccess,
                                           int width, int height) {
        VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcStageMask(sourceStage)
                .srcAccessMask(sourceAccess)
                .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT
                        | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .image(image);
        barrier.get(0).subresourceRange()
                .aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
        vkCmdPipelineBarrier2(commandBuffer, org.lwjgl.vulkan.VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pImageMemoryBarriers(barrier));
    }

    private void transition(VkCommandBuffer commandBuffer, MemoryStack stack, int oldLayout, int newLayout,
                           long sourceStage, long sourceAccess) {
        transition(commandBuffer, stack, oldLayout, newLayout, sourceStage, sourceAccess,
                org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT);
    }

    /** The same, over a chosen aspect: a depth texture's barriers must not claim the colour aspect. */
    private void transition(VkCommandBuffer commandBuffer, MemoryStack stack, int oldLayout, int newLayout,
                           long sourceStage, long sourceAccess, int aspect) {
        VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcStageMask(sourceStage)
                .srcAccessMask(sourceAccess)
                .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT
                        | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT)
                .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .image(image);
        barrier.get(0).subresourceRange()
                .aspectMask(aspect)
                .baseMipLevel(0).levelCount(mipLevels).baseArrayLayer(0).layerCount(1);
        vkCmdPipelineBarrier2(commandBuffer, org.lwjgl.vulkan.VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pImageMemoryBarriers(barrier));
    }

    /**
     * Copies a region of a depth attachment into this image, flipped the way a GL framebuffer copy leaves it.
     *
     * <p><b>Why a blit and not a copy.</b> GL's {@code glCopyTexImage2D} maps the framebuffer's lower left corner to the
     * destination's row 0, and this renderer keeps every sampled texture in that orientation - the colour copy above
     * reverses its rows for exactly that reason. {@code vkCmdCopyImage} cannot turn rows around, so a blit with the
     * destination rectangle inverted does it in one command. Depth blits require both formats to be identical, which
     * they are: the destination is created with the attachment's own format, and the filter must be NEAREST.</p>
     */
    void copyDepthFrom(VkCommandBuffer commandBuffer, FrameDraws.FramebufferCopy copy, long sourceDepthImage,
                       int sourceWidth, int sourceHeight, long staging) {
        // The DEPTH aspect alone, for the copies: the image is a combined format, but a buffer copy addresses one
        // aspect at a time and the two planes are stored one after the other - naming both and stepping a combined
        // texel size reads the stencil plane as if it were depth, which is a copy that "works" and produces nothing
        // usable.
        int aspects = org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
        // The barriers, on the other hand, have to name every aspect the image has. This device does not enable
        // separateDepthStencilLayouts, and the rule for that case is explicit: a barrier over a depth/stencil image
        // must name both aspects, or the transition does not happen - and the validation layer says so, every time
        // (VUID-VkImageMemoryBarrier2-image-03320). Measured: the depth capture's barriers were DEPTH-only and the
        // layer reported them twice a capture.
        int barrierAspects = org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                | org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT;
        int bytesPerTexel = depthBytesPerTexel();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transitionAspect(commandBuffer, stack, sourceDepthImage, barrierAspects,
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            transition(commandBuffer, stack,
                    initialised ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                            : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT,
                    barrierAspects);

            // Through a buffer, not with a blit. Blitting a depth format is an *optional* device feature -
            // VK_FORMAT_FEATURE_BLIT_SRC_BIT is routinely absent for depth/stencil - and an unsupported blit is not an
            // error anybody sees: it is a copy that does not happen. Measured: the captured depth came back as the
            // clear value everywhere, and once the aspect mask was fixed, as the image's initial zeros. A copy is
            // core, needs only TRANSFER usage, and is what the colour path already does.
            int topDownY = sourceHeight - copy.y() - copy.height();
            VkBufferImageCopy.Buffer toBuffer = VkBufferImageCopy.calloc(1, stack);
            toBuffer.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            toBuffer.get(0).imageOffset().x(copy.x()).y(topDownY).z(0);
            toBuffer.get(0).imageExtent().width(copy.width()).height(copy.height()).depth(1);
            toBuffer.get(0).imageSubresource().aspectMask(aspects).mipLevel(0).baseArrayLayer(0).layerCount(1);
            org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer(commandBuffer, sourceDepthImage,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, staging, toBuffer);

            // The buffer was just written and is read by the copies below: a write-then-read on one buffer is a
            // hazard, and without this barrier the second copy is free to read what the buffer held before - zeros.
            // The colour path learned that the hard way, on the main menu's backdrop.
            org.lwjgl.vulkan.VkMemoryBarrier2.Buffer bufferBarrier = org.lwjgl.vulkan.VkMemoryBarrier2.calloc(1, stack);
            bufferBarrier.get(0)
                    .sType$Default()
                    .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT)
                    .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT)
                    .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT);
            org.lwjgl.vulkan.VkDependencyInfo bufferDependency = org.lwjgl.vulkan.VkDependencyInfo.calloc(stack)
                    .sType$Default()
                    .pMemoryBarriers(bufferBarrier);
            org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(commandBuffer, bufferDependency);

            // Rows reversed, which is what the GL call means and what puts a depth capture's v = 0 at the bottom -
            // the same convention the colour capture has, so the two can be sampled with one set of uvs.
            VkBufferImageCopy.Buffer oneRow = VkBufferImageCopy.calloc(1, stack);
            oneRow.get(0).bufferRowLength(0).bufferImageHeight(0);
            oneRow.get(0).imageOffset().x(copy.xOffset()).z(0);
            oneRow.get(0).imageExtent().width(copy.width()).height(1).depth(1);
            oneRow.get(0).imageSubresource().aspectMask(aspects).mipLevel(0).baseArrayLayer(0).layerCount(1);
            for (int row = 0; row < copy.height(); row++) {
                oneRow.get(0).bufferOffset((long) row * copy.width() * bytesPerTexel);
                oneRow.get(0).imageOffset().y(copy.yOffset() + copy.height() - 1 - row);
                org.lwjgl.vulkan.VK10.vkCmdCopyBufferToImage(commandBuffer, staging, image,
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, oneRow);
            }
            recordCopy();

            transition(commandBuffer, stack,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COPY_BIT,
                    org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    barrierAspects);
            initialised = true;
            transitionAspect(commandBuffer, stack, sourceDepthImage, barrierAspects,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL);
        }
    }

    /** Bytes one depth value occupies in a buffer, which is the format's depth plane and not the whole texel. */
    private int depthBytesPerTexel() {
        return switch (format) {
            case org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM,
                 org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM_S8_UINT -> 2;
            default -> 4;
        };
    }

    /**
     * Picks device-local memory.
     *
     * <p>Unlike the vertex buffers, this must <i>not</i> prefer host-visible: an optimally tiled image cannot be
     * written from the host at all, so asking for host-visible memory would either fail or silently get a type the
     * copy engine cannot read efficiently. The staging buffer is the host-visible half.</p>
     */
    private static int deviceLocal(VulkanContext context, int allowedBits, MemoryStack stack) {
        VkPhysicalDeviceMemoryProperties properties = VkPhysicalDeviceMemoryProperties.malloc(stack);
        vkGetPhysicalDeviceMemoryProperties(context.physicalDevice(), properties);
        for (int i = 0; i < properties.memoryTypeCount(); i++) {
            if ((allowedBits & (1 << i)) == 0) {
                continue;
            }
            if ((properties.memoryTypes(i).propertyFlags()
                    & org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) != 0) {
                return i;
            }
        }
        throw new VkCheck.VulkanException("no device-local memory type for a sampled image");
    }

    @Override
    public void close() {
        if (attachmentView != 0L) {
            vkDestroyImageView(device, attachmentView, null);
        }
        vkDestroyImageView(device, view, null);
        vkDestroyImage(device, image, null);
        vkFreeMemory(device, memory, null);
        VulkanMemoryProbe.freed();
        bytesLive -= memorySize;
        destroyed++;
    }
}
