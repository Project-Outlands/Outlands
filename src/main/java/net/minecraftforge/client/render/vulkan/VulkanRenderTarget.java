package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.target.RenderTarget;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;

import static org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2;

/**
 * A render target that is not the window: its own colour image, its own depth image, its own texture handle.
 *
 * <p><b>Why both attachments live here.</b> A target is resized as a unit and destroyed as a unit, and the two images
 * must always have the same extent - a depth attachment one pixel short of its colour attachment is a validation
 * error. Keeping them together makes that impossible to get wrong.</p>
 *
 * <p><b>The texture handle is stable across a resize.</b> Vanilla re-creates its framebuffers when the window changes
 * size and keeps the same {@code Framebuffer} object, so the handle the game cached has to keep meaning this target.
 * The images behind it are replaced; the name is not.</p>
 *
 * <p><b>Layout tracking belongs here too, and is not used yet.</b> {@link #currentLayout} is maintained so that a later
 * step can record the two barriers a target needs - into the attachment layout before it is drawn into, into the
 * sampled layout before it is read - without having to guess what state the image was left in. The task this belongs to
 * is the same one that records target switches; see {@code docs/vulkan-backend-plan.md} §11.4.</p>
 */
final class VulkanRenderTarget implements RenderTarget, FrameRenderTarget {

    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger("Outlands|render");

    private final VulkanContext context;
    private final VulkanTextures textures;
    /** Who registers this target by handle, so a released one can be forgotten. */
    private VulkanRenderTargets owner;
    private final int colorFormat;
    private final int depthFormat;

    /** The handle the game binds to sample this target. Allocated once, kept across resizes. */
    private final int textureId;

    private VulkanImage color;
    private VulkanImage depth;
    private int width;
    private int height;
    private boolean useDepth;
    private int glFilter = 9729;
    /** The layout the colour image is in, for the barrier a target switch has to record. */
    private int currentLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
    /** Whether the depth image has been moved into the attachment layout yet. It is never sampled, so once is enough. */
    private boolean depthInAttachmentLayout;

    /**
     * Whether each attachment is this object's to free.
     *
     * <p>False for an attachment that is a mod's own texture: the image belongs to that texture, and a pass ending is
     * not a reason to free an image another draw may have uploaded or sampled. Ownership is per attachment because the
     * two are independent - a mod supplies the colour image and this class supplies the depth one, since every
     * pipeline here declares depth state and a target without a depth attachment cannot be drawn into at all.</p>
     */
    private boolean ownsColor = true;
    private boolean ownsDepth = true;

    /**
     * Colour attachments past the first, for a pass that writes several.
     *
     * <p>Always borrowed: they are the mod's textures, like a borrowed first attachment. A target the game creates has
     * none, and every path that predates multiple attachments - a blit, a screenshot, a depth capture - still names
     * {@link #color}, which is why the first attachment stayed a field of its own.</p>
     */
    private VulkanImage[] extras = new VulkanImage[0];

    /** The layout each extra image is in, tracked the same way {@link #currentLayout} tracks the first. */
    private int[] extraLayouts = new int[0];

    /**
     * Whether this target's depth attachment is sampled, which the render API's depth textures are.
     *
     * <p>A game target's depth is written and tested and never read as a texture, so it moves into the attachment
     * layout once and stays there - one barrier, ever. A sampleable one has to come back out at the end of the pass and
     * go in again at the start of the next, which is the same round trip the colour attachment makes.</p>
     */
    private boolean depthSampled;

    /** The depth image's layout, tracked only when {@link #depthSampled} - otherwise it never leaves the attachment. */
    private int depthLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;

    VulkanRenderTarget(VulkanContext context, VulkanTextures textures, int colorFormat, int depthFormat,
                       int width, int height, boolean useDepth) {
        this.context = context;
        this.textures = textures;
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        this.textureId = textures.createExternal();
        allocate(width, height, useDepth);
    }

    /**
     * A target over images the caller owns: the render API's {@code Target}.
     *
     * <p>The handle it is sampled by is the colour texture's own, so the three things that look a target up - a
     * recorded switch, the sampler binding, the layout a draw has to transition from - all find it without a second
     * registry.</p>
     */
    static VulkanRenderTarget borrowing(VulkanContext context, VulkanTextures textures, VulkanImage color,
                                        @org.jspecify.annotations.Nullable VulkanImage depth, int width, int height,
                                        int textureId, int depthFormat,
                                        @org.jspecify.annotations.Nullable VulkanImage[] extraColors,
                                        boolean depthSampled) {
        VulkanImage depthImage = depth;
        boolean ownsDepth = false;
        if (depthImage == null) {
            // The same reason the game's own targets always get one: every pipeline in this renderer declares depth
            // state, and rendering into a target with no depth attachment is a validation error rather than a picture.
            // The depth is cleared on bind, so a target that asked for none behaves the way GL's does.
            depthImage = VulkanImage.createDepth(context.device(), context, width, height, depthFormat);
            ownsDepth = true;
        }
        VulkanRenderTarget target = new VulkanRenderTarget(context, textures, color, depthImage, width, height,
                textureId);
        target.ownsColor = false;
        target.ownsDepth = ownsDepth;
        target.depthSampled = depthSampled && !ownsDepth;
        if (extraColors != null && extraColors.length > 0) {
            target.extras = extraColors.clone();
            target.extraLayouts = new int[extraColors.length];
            java.util.Arrays.fill(target.extraLayouts, org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED);
        }
        return target;
    }

    private VulkanRenderTarget(VulkanContext context, VulkanTextures textures, VulkanImage color,
                               VulkanImage depth, int width, int height, int textureId) {
        this.context = context;
        this.textures = textures;
        this.colorFormat = color.format();
        this.depthFormat = depth.format();
        this.color = color;
        this.depth = depth;
        this.width = width;
        this.height = height;
        this.useDepth = true;
        this.textureId = textureId;
        this.currentLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
    }

    private void allocate(int width, int height, boolean useDepth) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("a render target needs a positive size, got " + width + "x" + height);
        }
        VulkanImage newColor = VulkanImage.createColorAttachment(context.device(), context, width, height, colorFormat);
        VulkanImage newDepth;
        try {
            // Allocated even when the game asked for no depth, because every pipeline in this renderer declares depth
            // state: rendering into a target without a depth attachment with such a pipeline is a validation error.
            // The depth is cleared on bind, so a target that asked for none behaves the way GL's does - a depth test
            // against a cleared buffer always passes.
            newDepth = VulkanImage.createDepth(context.device(), context, width, height, depthFormat);
        } catch (RuntimeException e) {
            newColor.close();
            throw e;
        }
        closeImages();
        this.color = newColor;
        this.depth = newDepth;
        this.width = width;
        this.height = height;
        this.useDepth = useDepth;
        this.currentLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
        this.depthInAttachmentLayout = false;
        textures.attachExternal(textureId, color.view(), width, height, textures.renderTargetSampler(glFilter));
        // The image handle is in the line because the validation layers report images, not handles: correlating a
        // "this image is in the wrong layout" message with a target needs both numbers in the same place.
        LOGGER.info("render target {}x{} (depth={}) -> texture {}, image 0x{}, format {}",
                width, height, useDepth, textureId, Long.toHexString(color.image()), colorFormat);
    }

    /**
     * Releases the attachments, after making sure nothing is still reading them.
     *
     * <p><b>Why the wait is here and not somewhere cheaper.</b> The frame's command buffers reference these images,
     * and a target is destroyed from the game's side - {@code deleteFramebuffer}, or a resize - at a moment that has
     * nothing to do with the frames in flight. Measured: without the wait, the validation layers reported
     * {@code vkDestroyImageView ... currently in use by VkCommandBuffer} on shutdown, meaning the images were freed
     * while a recorded frame still named them.</p>
     *
     * <p>The cost is bounded by how often a target appears or disappears: a shader group is built once and rebuilt on
     * a window resize, which is nothing per frame. A retirement queue - hand the images to the frame that follows the
     * one in flight - is the right answer if a path ever destroys targets per frame; the terrain arena already does
     * that and this can borrow it when it matters.</p>
     */
    private void closeImages() {
        if (color == null && depth == null) {
            return;
        }
        if (!ownsColor && !ownsDepth) {
            // Borrowed on both sides: forgetting them is all a target may do.
            color = null;
            depth = null;
            return;
        }
        RenderWatchdog.blockingOn("waiting for the device to go idle before rebuilding a render target");
        org.lwjgl.vulkan.VK10.vkDeviceWaitIdle(context.device());
        if (ownsColor && color != null) {
            color.close();
        }
        if (ownsDepth && depth != null) {
            depth.close();
        }
        color = null;
        depth = null;
    }

    @Override
    public int textureId() {
        return textureId;
    }

    @Override
    public int width() {
        return width;
    }

    @Override
    public int height() {
        return height;
    }

    @Override
    public boolean useDepth() {
        return useDepth;
    }

    @Override
    public void resize(int width, int height, boolean useDepth) {
        if (!ownsColor) {
            throw new IllegalStateException("a target built over a mod's texture cannot be resized: the texture is the"
                    + " mod's to replace, and the pass that draws into it would have to be built again");
        }
        if (width == this.width && height == this.height && useDepth == this.useDepth) {
            return;
        }
        allocate(width, height, useDepth);
    }

    @Override
    public void setFilter(int glFilter) {
        if (glFilter == this.glFilter) {
            return;
        }
        this.glFilter = glFilter;
        if (color != null) {
            textures.attachExternal(textureId, color.view(), width, height, textures.renderTargetSampler(glFilter));
        }
    }

    @Override
    public void prepareForRendering(VkCommandBuffer commandBuffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The first colour attachment, then the extras, then depth when it is not there yet. One barrier call with
            // the whole list rather than one call per image: they all move for the same reasons.
            boolean depthBarrier = depthSampled
                    ? depthLayout != org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL
                    : !depthInAttachmentLayout;
            int count = 1 + extras.length + (depthBarrier ? 1 : 0);
            VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(count, stack);

            // The colour image goes from wherever it was - UNDEFINED when new, SHADER_READ_ONLY once a pass has read it
            // and the frame is drawing into it again - to the attachment layout. The old layout is named rather than
            // UNDEFINED on purpose: claiming UNDEFINED would tell the driver the contents do not matter, and a second
            // pass into the same target does rely on them.
            int at = 0;
            toAttachment(stack, barrier.get(at++), color.image(), currentLayout);
            currentLayout = org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL;
            for (int i = 0; i < extras.length; i++) {
                toAttachment(stack, barrier.get(at++), extras[i].image(), extraLayouts[i]);
                extraLayouts[i] = org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL;
            }

            if (depthBarrier) {
                barrier.get(at++)
                        .sType$Default()
                        .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                                | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT)
                        .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                        .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT)
                        .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                                | org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT)
                        .oldLayout(depthSampled ? depthLayout
                                : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED)
                        .newLayout(org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                        .image(depth.image())
                        // Both aspects, because the depth format carries stencil too and this device does not enable
                        // separateDepthStencilLayouts: naming depth alone is what the validation layers reported as
                        // "has depth/stencil format ... but its aspectMask does not include both".
                        .subresourceRange(range(stack, org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                                | org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT));
                depthInAttachmentLayout = true;
                depthLayout = org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL;
            }
            vkCmdPipelineBarrier2(commandBuffer,
                    org.lwjgl.vulkan.VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(barrier));
        }
    }

    /** One colour image's move into the attachment layout, from wherever it was left. */
    private static void toAttachment(MemoryStack stack, org.lwjgl.vulkan.VkImageMemoryBarrier2 barrier, long image,
                                     int fromLayout) {
        barrier
                .sType$Default()
                .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                        | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                        | org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT)
                .oldLayout(fromLayout)
                .newLayout(org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                .image(image)
                .subresourceRange(range(stack, org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT));
    }

    /** How many extra attachments are still in a layout a shader may not read. */
    private int extrasCountPending() {
        int pending = 0;
        for (int layout : extraLayouts) {
            if (layout != org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                pending++;
            }
        }
        return pending;
    }

    @Override
    public void prepareForSampling(VkCommandBuffer commandBuffer) {
        int readOnly = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        boolean colorNeeds = currentLayout != readOnly;
        int extrasPending = extrasCountPending();
        boolean depthNeeds = depthSampled && depthLayout != readOnly;
        if (!colorNeeds && extrasPending == 0 && !depthNeeds) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int count = Math.max(1, (colorNeeds ? 1 : 0) + extrasPending + (depthNeeds ? 1 : 0));
            VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(count, stack);
            barrier.limit(Math.min(count, (colorNeeds ? 1 : 0) + extrasPending + (depthNeeds ? 1 : 0)));
            int at = 0;
            if (colorNeeds) {
                barrier.get(at++)
                        .sType$Default()
                        .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                        .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                        .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT)
                        .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT)
                        .oldLayout(currentLayout)
                        .newLayout(readOnly)
                        .image(color.image())
                        .subresourceRange(range(stack, org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT));
                currentLayout = readOnly;
            }
            for (int i = 0; i < extras.length; i++) {
                if (extraLayouts[i] == readOnly) {
                    continue;
                }
                barrier.get(at++)
                        .sType$Default()
                        .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                        .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                        .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT)
                        .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT)
                        .oldLayout(extraLayouts[i])
                        .newLayout(readOnly)
                        .image(extras[i].image())
                        .subresourceRange(range(stack, org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT));
                extraLayouts[i] = readOnly;
            }
            if (depthNeeds) {
                barrier.get(at++)
                        .sType$Default()
                        .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                                | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT)
                        .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                        .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT)
                        .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT)
                        .oldLayout(depthLayout)
                        .newLayout(readOnly)
                        // Both aspects, like every other barrier over a depth/stencil image: this device does not
                        // enable separateDepthStencilLayouts, and the rule for that case is explicit - a barrier must
                        // name the depth and the stencil aspect together, or the transition does not happen. The
                        // *view* is the sampled one and asks for depth alone, which is a different question: a view
                        // selects what is sampled, a barrier selects what is transitioned.
                        .image(depth.image())
                        .subresourceRange(range(stack, org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                                | org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT));
                depthLayout = readOnly;
            }
            vkCmdPipelineBarrier2(commandBuffer,
                    org.lwjgl.vulkan.VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(barrier));
        }
    }

    /**
     * Moves this target's colour image into a transfer layout, because a blit is about to read it or write it.
     *
     * <p>The way back is {@link #prepareForRendering}, which names {@link #currentLayout} as the old layout - so the
     * only thing this has to do is leave that field telling the truth.</p>
     */
    void prepareForBlit(VkCommandBuffer commandBuffer, boolean destination) {
        int layout = destination
                ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL
                : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanImage.transitionForTransfer(commandBuffer, stack, color.image(), currentLayout, layout);
        }
        currentLayout = layout;
    }

    /** Yes: this image is sampled by vanilla's post-processing shaders, which assume GL's bottom-up texture origin. */
    @Override
    public boolean flipsVertically() {
        return true;
    }

    @Override
    public void beginRendering(VkCommandBuffer commandBuffer) {
        // LOAD both attachments: the game cleared the target when it wanted it cleared, and a switch into a target
        // that already holds a pass's output is a continuation, not a new image.
        long[] views = new long[1 + extras.length];
        views[0] = color.view();
        for (int i = 0; i < extras.length; i++) {
            views[i + 1] = extras[i].view();
        }
        RenderInstance.begin(commandBuffer, views, depth.attachmentView(), width, height,
                org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_LOAD, null, false,
                org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_LOAD, 1.0F);
    }

    @Override
    public int colorAttachmentCount() {
        return 1 + extras.length;
    }

    @Override
    public long colorImageView() {
        return color == null ? 0L : color.view();
    }

    private static org.lwjgl.vulkan.VkImageSubresourceRange range(MemoryStack stack, int aspect) {
        return org.lwjgl.vulkan.VkImageSubresourceRange.calloc(stack)
                .aspectMask(aspect)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);
    }

    /** The colour image, for the frame recorder that will draw into it. */
    @Override
    public long colorImage() {
        return color == null ? 0L : color.image();
    }

    /** Told who owns the registry entry, so releasing the target removes it. */
    void ownedBy(VulkanRenderTargets owner) {
        this.owner = owner;
    }

    /** The depth image, for a caller that wants to inspect the target's attachments. */
    @Override
    public long depthImage() {
        return depth == null ? 0L : depth.image();
    }

    @Override
    public int depthFormat() {
        return depth == null ? 0 : depth.format();
    }

    @Override
    public int colorFormat() {
        return colorFormat;
    }

    /** The layout the colour image is currently in. Maintained by whoever records a transition. */
    int currentLayout() {
        return currentLayout;
    }

    void currentLayout(int layout) {
        this.currentLayout = layout;
    }

    @Override
    public void close() {
        closeImages();
        if (ownsColor) {
            // The handle is ours to give back only when the image was: a borrowed one is the mod's texture handle, and
            // releasing it here would delete a texture that is still in use.
            textures.releaseExternal(textureId);
        }
        if (owner != null) {
            owner.forget(textureId);
        }
    }
}
