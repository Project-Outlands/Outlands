package net.minecraftforge.client.render.vulkan;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandBufferSubmitInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkExtent3D;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreSubmitInfo;
import org.lwjgl.vulkan.VkSubmitInfo2;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkViewport;

import org.lwjgl.sdl.SDLVideo;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkAcquireNextImageKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkCreateSwapchainKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkDestroySwapchainKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkGetSwapchainImagesKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkQueuePresentKHR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_CLEAR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_FENCE_CREATE_SIGNALED_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_SRGB;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D24_UNORM_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkAllocateCommandBuffers;
import static org.lwjgl.vulkan.VK10.vkAllocateMemory;
import static org.lwjgl.vulkan.VK10.vkBeginCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkBindImageMemory;
import static org.lwjgl.vulkan.VK10.vkCmdSetScissor;
import static org.lwjgl.vulkan.VK10.vkCmdSetViewport;
import static org.lwjgl.vulkan.VK10.vkCreateCommandPool;
import static org.lwjgl.vulkan.VK10.vkCreateFence;
import static org.lwjgl.vulkan.VK10.vkCreateImage;
import static org.lwjgl.vulkan.VK10.vkCreateImageView;
import static org.lwjgl.vulkan.VK10.vkCreateSemaphore;
import static org.lwjgl.vulkan.VK10.vkDestroyCommandPool;
import static org.lwjgl.vulkan.VK10.vkDestroyFence;
import static org.lwjgl.vulkan.VK10.vkDestroyImage;
import static org.lwjgl.vulkan.VK10.vkDestroyImageView;
import static org.lwjgl.vulkan.VK10.vkDestroySemaphore;
import static org.lwjgl.vulkan.VK10.vkDeviceWaitIdle;
import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkFreeMemory;
import static org.lwjgl.vulkan.VK10.vkGetImageMemoryRequirements;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceFormatProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceMemoryProperties;
import static org.lwjgl.vulkan.VK13.vkQueueSubmit2;
import static org.lwjgl.vulkan.VK10.vkResetCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkResetFences;
import static org.lwjgl.vulkan.VK10.vkWaitForFences;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK13.vkCmdCopyImageToBuffer;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK13.vkCmdBeginRendering;
import static org.lwjgl.vulkan.VK13.vkCmdEndRendering;
import static org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2;

/**
 * The swapchain, its images, the depth attachment, and everything that belongs to one frame in flight.
 *
 * <p>Rebuilt when the window changes size or the surface goes out of date. The {@link VulkanContext} survives that,
 * because the device does not care what size the window is.</p>
 *
 * <p><b>Frame structure.</b> Two frames in flight: one fence and one image-acquired semaphore each, because those
 * are what the CPU waits on and touches. The render-complete semaphore is per <i>swapchain image</i> instead:
 * {@code vkQueuePresentKHR} cannot signal a semaphore without an extension that is not universally available, so
 * their count follows {@code imageCount}, not the frame count. That also means rebuilding the swapchain has to
 * rebuild them.</p>
 *
 * <p><b>Image layouts.</b> Vulkan 1.3 collapsed the per-purpose attachment layouts into
 * {@code VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL}, so every transition here names two states instead of walking a
 * matrix: undefined to attachment to draw, attachment to present to show.</p>
 */
final class VulkanSwapchain {

    private static final Logger LOGGER = LogManager.getLogger("Outlands|render");

    /** Two frames in flight. More adds latency; fewer leaves the CPU waiting on the GPU. */
    static final int FRAMES_IN_FLIGHT = 2;

    private final VulkanContext context;
    private final VkDevice device;

    private long swapchain;
    private int imageFormat;
    /** 1 means vsync, the GL default and what the game asks for initially. */
    private int swapInterval = 1;
    /** Drawn into this frame's rendering instance; emptied as it is replayed. */
    private java.util.List<net.minecraftforge.client.render.vertex.FrameDraws.Operation> pendingDraws = java.util.List.of();
    /** Replays the draws the game issued while the frame was being built. */
    private VulkanStream stream;
    private VulkanTextures textures;
    /** What the game asked of this frame; {@code null} before a backend installs one. */
    private net.minecraftforge.client.render.target.@org.jspecify.annotations.Nullable FrameRecording recording;
    private int depthFormat;
    private int extentWidth;

    /** The screenshot the game asked for, taken at the start of the frame that will satisfy it. */
    private net.minecraftforge.client.render.screenshot.Screenshots.Request pendingScreenshot;
    /** The screenshot the frame being recorded is copying out, until its fence has been waited on. */
    private net.minecraftforge.client.render.screenshot.Screenshots.Request screenshotRequest;
    private VulkanBuffer pictureBuffer;
    private int pictureWidth;
    private int pictureHeight;

    /**
     * What a frame spent, accumulated for the shutdown report.
     *
     * <p>§11.5 asks for two numbers that no picture shows: rendering instances per frame stay within "target switches
     * plus one", and target switches do not add image copies. Both are counted here, every frame, and reported once at
     * shutdown - a frame that broke either leaves a trace even when it looked right on screen.</p>
     */
    private static int framesRecorded;
    private static int maxInstances;
    private static int maxSwitches;
    private static int maxBinds;
    private static int instanceOverBudget;
    private static int copyOverBudget;
    /** When the last periodic report was printed, in {@link System#nanoTime()} units. */
    private static long lastReportAt;

    private int extentHeight;

    private long[] images = new long[0];
    private long[] imageViews = new long[0];
    /**
     * One depth attachment per frame in flight, and this is not decoration.
     *
     * <p><b>Why it cannot be shared.</b> A frame's depth is written by the frame and, since the depth capture exists,
     * read by it too - the Betweenlands rift copies the world's depth into a texture every frame. A single image shared
     * by the frames in flight means frame N's copy can still be executing when frame N+1 transitions the image and
     * clears it: there is no semaphore between two submissions on the queue, and the frame-start barrier only orders
     * against the previous frame's depth <em>writes</em>. The copy is then free to read frame N+1's depth, and worse,
     * the layout changes under an in-flight reader. Measured as terrain that flickers between two states on alternating
     * frames, with the rift's own image wrong in the same frames.</p>
     *
     * <p>1.6 MB per slot on a 854x480 window, which is the whole cost.</p>
     */
    private final long[] depthImages = new long[FRAMES_IN_FLIGHT];
    private final long[] depthImageMemories = new long[FRAMES_IN_FLIGHT];
    private final long[] depthImageViews = new long[FRAMES_IN_FLIGHT];
    /** The slot being recorded, so the window's target answers with the depth its own frame draws into. */
    private int recordingSlot;

    /**
     * The last finished frame's colour, kept for a copy issued at the top of a frame.
     *
     * <p>Allocated only once something asks: the copy that needs it is one mod's effect, and every other pack should
     * not pay a full-screen copy per frame for it. Left in {@code TRANSFER_SRC_OPTIMAL}, which is where
     * {@code VulkanStream.recordBlit} expects to find it.</p>
     */
    private long retainedImage;
    private long retainedMemory;
    private int retainedLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
    private boolean retainFrames;

    private long commandPool;
    private final VkCommandBuffer[] commandBuffers = new VkCommandBuffer[FRAMES_IN_FLIGHT];
    private final long[] fences = new long[FRAMES_IN_FLIGHT];
    private final long[] imageAcquiredSemaphores = new long[FRAMES_IN_FLIGHT];
    private long[] renderCompleteSemaphores = new long[0];

    private int frameIndex;
    private boolean outOfDate;

    /** Reused every frame: the render path must not allocate a context per frame. */
    private final FrameContext frameContext = new FrameContext();

    private final class FrameContext implements FrameRenderTarget {
        int imageIndex;

        @Override
        public void beginRendering(VkCommandBuffer commandBuffer) {
            // LOAD, not CLEAR: this is a second instance over the same attachments, and its whole purpose is to keep
            // what the first one painted.
            beginRenderingInstance(commandBuffer, imageIndex,
                    org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_LOAD);
        }

        /**
         * Nothing to do: the frame's first instance already transitioned these attachments, and nothing moves them
         * out of the attachment layout while the frame is running except a framebuffer copy, which puts them back.
         */
        @Override
        public void prepareForRendering(VkCommandBuffer commandBuffer) {
        }

        /** Nothing to sample: the window's image is presented, not read by a shader. */
        @Override
        public void prepareForSampling(VkCommandBuffer commandBuffer) {
        }

        /** No: the window's row 0 is the top of the screen, which is what the game's projection already produces. */
        @Override
        public boolean flipsVertically() {
            return false;
        }

        @Override
        public long depthImage() {
            return depthImages[recordingSlot];
        }

        @Override
        public int depthFormat() {
            return depthFormat;
        }

        @Override
        public long retainedPreviousImage() {
            return retainedImage;
        }

        @Override
        public void requestFrameRetention() {
            if (!retainFrames) {
                retainFrames = true;
                LOGGER.info("A framebuffer copy was issued before the frame drew anything: the last finished frame's"
                        + " colour will be kept from the next frame on, because a swapchain image does not survive the"
                        + " present the way GL's back buffer does");
            }
        }

        @Override
        public long colorImage() {
            return images[imageIndex];
        }

        @Override
        public long colorImageView() {
            return imageViews[imageIndex];
        }

        @Override
        public int colorFormat() {
            return imageFormat;
        }

        @Override
        public int width() {
            return extentWidth;
        }

        @Override
        public int height() {
            return extentHeight;
        }
    }

    private VulkanSwapchain(VulkanContext context) {
        this.context = context;
        this.device = context.device();
    }

    static VulkanSwapchain create(VulkanContext context, long window) {
        VulkanSwapchain swapchain = new VulkanSwapchain(context);
        swapchain.createCommandPool();
        swapchain.createSyncObjects();
        swapchain.rebuild(window);
        return swapchain;
    }

    int extentWidth() {
        return extentWidth;
    }

    int extentHeight() {
        return extentHeight;
    }

    /** The swapchain image format, chosen in {@link #rebuild}. */
    int imageFormat() {
        return imageFormat;
    }

    /** The depth attachment format, chosen in {@link #rebuild}. */
    int depthFormat() {
        return depthFormat;
    }

    /**
     * Draws one frame and presents it.
     *
     * <p>An out-of-date surface is a resize, not a failure: the swapchain is rebuilt and the next call draws. The
     * first frame after a rebuild is skipped, because the swapchain is rebuilt at the end of a frame rather than
     * in the middle of one.</p>
     */
    /** Hands the draws collected since the last frame to the next recording. */
    void setPendingDraws(java.util.List<net.minecraftforge.client.render.vertex.FrameDraws.Operation> draws) {
        this.pendingDraws = draws;
    }

    void drawFrame(long window) {
        RenderWatchdog.start(Thread.currentThread());
        FrameTiming.begin();
        if (!outOfDate && windowSizeChanged()) {
            // A size change does not have to surface as VK_ERROR_OUT_OF_DATE_KHR - on Wayland it does not - so the
            // window is compared against the swapchain rather than waiting for the driver to complain.
            outOfDate = true;
        }
        if (outOfDate) {
            rebuild(window);
            if (outOfDate) {
                // Still out of date: a minimised window has no usable extent. Nothing to draw.
                return;
            }
        }

        final int frame = frameIndex;
        RenderWatchdog.blockingOn("waiting for frame " + frame + "'s fence (the GPU to finish two frames ago)");
        VkCheck.check(vkWaitForFences(device, fences[frame], true, Long.MAX_VALUE), "vkWaitForFences");
        FrameTiming.afterWait();
        // This slot's work has finished, so the staging buffers its recorded texture copies read from are free.
        // Released here rather than inside the stream's replay because the graph's nodes run before it and upload
        // through the same cache: freeing them at replay time would free the copy the node recorded moments earlier.
        if (textures != null) {
            textures.releaseSlot(frame);
        }
        if (stream != null) {
            stream.prepareFrame(frame);
        }
        FrameTiming.afterPrepare();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer imageIndexOut = stack.mallocInt(1);
            RenderWatchdog.blockingOn("waiting for a swapchain image");
            int acquire = vkAcquireNextImageKHR(device, swapchain, Long.MAX_VALUE,
                    imageAcquiredSemaphores[frame], 0L, imageIndexOut);
            if (acquire == VK_ERROR_OUT_OF_DATE_KHR) {
                outOfDate = true;
                return;
            }
            if (acquire != VK_SUCCESS && acquire != VK_SUBOPTIMAL_KHR) {
                throw new VkCheck.VulkanException("vkAcquireNextImageKHR returned " + acquire);
            }
            final int imageIndex = imageIndexOut.get(0);
            FrameTiming.afterAcquire();
            if (acquire == VK_SUBOPTIMAL_KHR) {
                // Presentable, but stretched or otherwise not matching the surface. Rebuild after this frame.
                outOfDate = true;
            }

            record(commandBuffers[frame], imageIndex, frame, stack);
            FrameTiming.afterRecord();
            submit(frame, imageIndex, stack);
            RenderWatchdog.blockingOn("presenting image " + imageIndex + " (FIFO present waits for the display)");
            present(imageIndex, stack);
            // The frame's fence is the only thing that says the copy has landed; the image is already on screen, so
            // waiting here costs the player nothing.
            finishPicture(frame);
            finishReads(frame);
        }

        FrameTiming.end();
        RenderWatchdog.frameCompleted();
        MemoryProbe.frameCompleted();
        VulkanMemoryProbe.frameCompleted();
        frameIndex = (frameIndex + 1) % FRAMES_IN_FLIGHT;
    }

    /**
     * Opens a rendering instance over the frame's attachments.
     *
     * <p>Extracted because a frame is not one instance: the main menu's framebuffer copy has to happen with no pass
     * open, so the sequence is begin, draw the panorama, end, copy, begin with {@code LOAD}, draw the blur. The load
     * op is the one thing that differs between the two calls, and it is a parameter rather than a flag so the
     * difference is visible at both sites.</p>
     *
     * <p>{@code CLEAR} for the first instance: each image starts the frame at {@code LAYOUT_UNDEFINED}, so its
     * contents are by definition undefined and loading them would read whatever the previous frame left in a
     * different layout. {@code LOAD} for a resume, whose whole purpose is keeping what is already there.</p>
     */
    /**
     * Points descriptor set 1 at the game's lightmap and binds it for the frame.
     *
     * <p>Bound once rather than carried by every draw: the lightmap is one image the whole frame reads, and it changes
     * when the sun moves or a torch flickers nearby, not per draw. The descriptor set is rewritten only when the image
     * it points at actually changes, because {@code vkUpdateDescriptorSets} is not free.</p>
     */
    private void bindLightmap(VkCommandBuffer commandBuffer, int slot) {
        stream.bindLightmap(commandBuffer, slot);
    }

    /**
     * Copies the finished image into host memory, so {@link #finishScreenshot} can write it out.
     *
     * <p>The image is in {@code ATTACHMENT_OPTIMAL} here, which no copy may read; it moves to
     * {@code TRANSFER_SRC_OPTIMAL} for the copy and the present barrier takes it from there. Rows are copied as they
     * are - the window's format is BGRA on every driver measured - and the swizzle and the flip happen on the CPU,
     * where a screenshot is not on any hot path.</p>
     */
    private void recordPictureCopy(VkCommandBuffer commandBuffer, int imageIndex, int requestedWidth,
                                   int requestedHeight,
                                   net.minecraftforge.client.render.screenshot.Screenshots.Request request,
                                   MemoryStack stack) {
        int width = Math.min(requestedWidth, extentWidth);
        int height = Math.min(requestedHeight, extentHeight);
        long bytes = (long) width * height * 4L;
        if (bytes <= 0 || bytes > Integer.MAX_VALUE) {
            net.minecraftforge.client.render.screenshot.Screenshots.failed(request,
                    "a " + width + "x" + height + " picture is not a size this backend can read back");
            return;
        }
        pictureWidth = width;
        pictureHeight = height;
        screenshotRequest = request;
        pictureBuffer = VulkanBuffer.createReadback(device, context, (int) bytes);

        VkImageMemoryBarrier2.Buffer toTransfer = VkImageMemoryBarrier2.calloc(1, stack);
        toTransfer.get(0)
                .sType$Default()
                .srcStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .srcAccessMask(VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                .dstStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT)
                .dstAccessMask(VK_ACCESS_2_TRANSFER_READ_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                .image(images[imageIndex])
                .subresourceRange(colorRange(stack));
        vkCmdPipelineBarrier2(commandBuffer, VkDependencyInfo.calloc(stack)
                .sType$Default().pImageMemoryBarriers(toTransfer));

        VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
        region.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
        region.get(0).imageSubresource()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
        region.get(0).imageOffset().set(0, 0, 0);
        region.get(0).imageExtent().set(width, height, 1);
        vkCmdCopyImageToBuffer(commandBuffer, images[imageIndex], VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                pictureBuffer.handle(), region);
    }

    /**
     * Fills the buffers {@code glReadPixels} was called with, now that the frame's copies have landed.
     *
     * <p>The wait is the same fence the screenshot path waits on, and it is free here for the same reason: the image
     * is already on screen, so the frame is done and the player is waiting for the next one.</p>
     */
    private void finishReads(int frame) {
        if (textures == null) {
            return;
        }
        if (!textures.hasReads(frame)) {
            return;
        }
        RenderWatchdog.blockingOn("waiting for read-back frame " + frame + "'s fence");
        VkCheck.check(vkWaitForFences(device, fences[frame], true, Long.MAX_VALUE), "vkWaitForFences");
        textures.finishReads(frame);
    }

    /** Hands over the picture whose copy the submitted frame contains, if there is one. */
    private void finishPicture(int frame) {
        if (pictureBuffer == null) {
            return;
        }
        net.minecraftforge.client.render.screenshot.Screenshots.Request screenshot = screenshotRequest;
        screenshotRequest = null;
        try {
            RenderWatchdog.blockingOn("waiting for picture frame " + frame + "'s fence");
            VkCheck.check(vkWaitForFences(device, fences[frame], true, Long.MAX_VALUE), "vkWaitForFences");
            byte[] bgra = pictureBuffer.read(pictureWidth * pictureHeight * 4);
            byte[] rgba = net.minecraftforge.client.render.screenshot.Screenshots.swizzleBgra(
                    java.nio.ByteBuffer.wrap(bgra), pictureWidth, pictureHeight);
            net.minecraftforge.client.render.screenshot.Screenshots.deliver(screenshot, rgba, pictureWidth,
                    pictureHeight);
        } finally {
            pictureBuffer.close();
            pictureBuffer = null;
        }
    }

    private void beginRenderingInstance(VkCommandBuffer commandBuffer, int imageIndex, int colorLoadOp) {
        beginRenderingInstance(commandBuffer, imageIndex, recordingSlot, colorLoadOp);
    }

    /**
     * Puts the frame's stencil at zero before anything in the frame can test against it.
     *
     * <p><b>Why here.</b> The game's own clear is colour and depth; it never names the stencil bit, so the stencil
     * of the window's depth attachment is whatever the last frame that used this slot left there. A mask effect that
     * reads it would be reading another frame's marks. The rendering instance cannot be asked to clear it instead:
     * LWJGL's {@code VkRenderingAttachmentInfo} has no accessor for the stencil load operation at all, so the one
     * explicit clear is what there is.</p>
     *
     * <p><b>Why it is harmless to the game's own path.</b> GL's default framebuffer leaves its stencil alone too,
     * and nothing in the game reads it across frames; what changes is that the value a mod starts from is now
     * defined rather than stale.</p>
     */
    private static void clearStencil(VkCommandBuffer commandBuffer, int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkClearAttachment.Buffer attachment =
                    org.lwjgl.vulkan.VkClearAttachment.calloc(1, stack);
            // STENCIL alone: naming the depth aspect too would wipe the depth the instance has just cleared to its
            // own value, which is the game's.
            attachment.get(0).aspectMask(VK_IMAGE_ASPECT_STENCIL_BIT);
            attachment.get(0).clearValue().depthStencil().depth(1.0F).stencil(0);
            org.lwjgl.vulkan.VkClearRect.Buffer rect = org.lwjgl.vulkan.VkClearRect.calloc(1, stack);
            rect.get(0).rect().offset().set(0, 0);
            rect.get(0).rect().extent().set(width, height);
            rect.get(0).baseArrayLayer(0);
            rect.get(0).layerCount(1);
            org.lwjgl.vulkan.VK10.vkCmdClearAttachments(commandBuffer, attachment, rect);
        }
    }

    private void beginRenderingInstance(VkCommandBuffer commandBuffer, int imageIndex, int slot, int colorLoadOp) {
        // The colour comes from what the game asked for, not from a constant: GlStateManager.clear(16640) and
        // Framebuffer.setFramebufferColor both happen before Display.update() hands the frame over. A resumed instance
        // ignores it, because a load op of LOAD does not consult the clear value.
        float[] requested = recording != null
                ? recording.pendingClearColor() : new float[] {0.0F, 0.0F, 0.0F, 1.0F};
        // Alpha is forced to 1 for the window, whatever the game asked for.
        //
        // The window is opaque, so the framebuffer's alpha is composited nowhere - except by the one thing that reads
        // it back: the main menu's blur copies a region of the framebuffer into a texture and draws it with
        // SRC_ALPHA blending. With a destination alpha of 0 every blurred layer is fully transparent and the sharp
        // panorama underneath shows instead, which is exactly what this renderer was doing while the GL client showed
        // a blurred background. Measured: the copied region's alpha was 0 in every frame.
        //
        // GL reaches alpha 1 by a different route - its default framebuffer reports opaque - so writing 1 here
        // reproduces that, which is what makes the blur visible. An offscreen target is the other way round: its alpha
        // is what the entity outline's edge detection reads, so it keeps whatever the game cleared it to.
        float depth = (float) (recording != null ? recording.pendingClearDepth() : 1.0);
        // Depth is LOADed on resume as well: the blur reads colour, but a depth clear mid-frame would discard the
        // occlusion the earlier draws established for anything drawn afterwards.
        RenderInstance.begin(commandBuffer, imageViews[imageIndex], depthImageViews[slot], extentWidth, extentHeight,
                colorLoadOp, requested, true, colorLoadOp, depth);
    }

    /**
     * One line at shutdown: what the renderer did, and whether either §11.5 budget was ever exceeded.
     *
     * <p>Deliberately not behind a property. The numbers are four counters and the line is printed once.</p>
     */
    static String report() {
        return "renderer: " + framesRecorded + " frames, at most " + maxInstances
                + " rendering instances in a frame (" + maxBinds + " binds at most, " + maxSwitches
                + " of them into a target),"
                + " instance budget exceeded " + instanceOverBudget + " times, copy budget exceeded "
                + copyOverBudget + " times, images " + VulkanImage.createdCount() + " created / "
                + VulkanImage.destroyedCount() + " destroyed ("
                + (VulkanImage.createdCount() - VulkanImage.destroyedCount()) + " live), "
                + VulkanMemoryProbe.report() + ", "
                + VulkanRenderTargets.stats() + cullReport();
    }

    /**
     * Where a frame's time goes, on one line so it is one line to delete.
     *
     * <p>CPU time per frame in segments (whether the CPU has headroom at all, and whether the GPU is making it wait),
     * the replay's per-vertex conversion against the rest of it, pipeline creation, and what the chunk-mesh capture
     * costs on the render thread.</p>
     */
    private String probeReport() {
        // The split goes first: callReport resets the replay count it divides by.
        String split = net.minecraftforge.client.render.vulkan.VulkanStream.splitReport();
        return "probe: cpu " + FrameTiming.reportAndReset()
                + ", replay " + net.minecraftforge.client.render.vulkan.VulkanStream.convertReport()
                + ", calls " + net.minecraftforge.client.render.vulkan.VulkanStream.callReport()
                + (split == null ? "" : ", " + split)
                + ", collect " + net.minecraftforge.client.render.vertex.FrameDraws.collectReport()
                + ", pipelines " + net.minecraftforge.client.render.vulkan.VulkanStream.pipelineReport()
                + ", " + MemoryProbe.report()
                + ", " + VulkanMemoryProbe.report()
                + ", " + (VulkanImage.liveBytes() >> 20) + " MB images"
                + (textures != null ? ", " + textures.stagingStats() : "")
                + ", chunk capture " + net.minecraftforge.client.render.ChunkMeshCapture.captureReport()
                // A figure taken through the validation layer is a figure about the layer, so the line says which
                // mode it was taken in.
                + ", validation " + (VulkanContext.validationActive() ? "ON (figures are about the layer)" : "off");
    }

    /**
     * The visibility walk's figures, but only when its probe is switched on.
     *
     * <p>Every question this renderer answered was measured the same way and the answer written down; the line keeps
     * only the counters that stay useful (instances, copies, images, targets). A probe that answers a closed question
     * does not belong in it.</p>
     */
    private static String cullReport() {
        String report = net.minecraftforge.client.render.probe.TerrainCullProbe.reportAndReset();
        return report == null ? "" : ", " + report;
    }

    private void record(VkCommandBuffer commandBuffer, int imageIndex, int slot, MemoryStack stack) {
        // Everything recorded for this frame - the barrier, the instance, the capture - has to name the same slot's
        // depth, and this is where that slot becomes the one the window target answers with.
        recordingSlot = slot;
        // Whatever the game asked for while building this frame belongs to it: the frame in flight is the picture the
        // player was looking at when they pressed the key.
        pendingScreenshot = net.minecraftforge.client.render.screenshot.Screenshots.take();
        RenderInstance.resetOpened();
        int copiesBefore = VulkanImage.copyCount();
        int binds = 0;
        int switches = 0;
        int copyOps = 0;
        FrameTiming.draws(pendingDraws.size());
        for (net.minecraftforge.client.render.vertex.FrameDraws.Operation op : pendingDraws) {
            if (op instanceof net.minecraftforge.client.render.vertex.FrameDraws.TargetBind bind) {
                binds++;
                if (bind.target() != 0) {
                    switches++;
                }
            } else if (op instanceof net.minecraftforge.client.render.vertex.FrameDraws.FramebufferCopy) {
                copyOps++;
            }
        }
        VkCheck.check(vkResetCommandBuffer(commandBuffer, 0), "vkResetCommandBuffer");
        VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                .sType$Default()
                .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
        VkCheck.check(vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer");

        // Textures first, while nothing is rendering: a first-use upload is a buffer-to-image copy plus two layout
        // transitions, all of which Vulkan forbids inside a render pass. Done here it is recorded once, before the
        // instance opens, and the replay below only binds.
        if (stream != null) {
            stream.prepareTextures(commandBuffer, pendingDraws, slot);
            // The terrain layer is one of the frame's operations, but it samples the atlas through its own pipeline
            // rather than through draw state, so that one texture is resolved by name.
            stream.prepareTerrainTexture(commandBuffer, slot);
        }
        FrameTiming.afterTextures();

        // Both attachments start undefined: nothing from a previous frame is needed, so the barriers only move
        // layouts and do not have to make anything available.
        VkImageMemoryBarrier2.Buffer barriers = VkImageMemoryBarrier2.calloc(2, stack);
        barriers.get(0)
                .sType$Default()
                .srcStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .srcAccessMask(0)
                .dstStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .dstAccessMask(VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                .newLayout(VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                .image(images[imageIndex])
                .subresourceRange(colorRange(stack));
        barriers.get(1)
                .sType$Default()
                .srcStageMask(VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT)
                .srcAccessMask(VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                .dstStageMask(VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT)
                .dstAccessMask(VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                .newLayout(VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                .image(depthImages[slot])
                .subresourceRange(depthBarrierRange(stack));

        VkDependencyInfo dependencyInfo = VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pImageMemoryBarriers(barriers);
        vkCmdPipelineBarrier2(commandBuffer, dependencyInfo);

        beginRenderingInstance(commandBuffer, imageIndex, slot,
                org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_CLEAR);
        clearStencil(commandBuffer, extentWidth, extentHeight);

        // Everything below runs inside the rendering instance because it draws into these attachments. The frame is
        // the recorded list and nothing else: the world, then the GUI on top, each operation issued where the game
        // issued it. That is why a mod's draw lands between the two vanilla draws it was called between rather than at
        // a fixed point, and why there is no pass scheduler in between the two.
        frameContext.imageIndex = imageIndex;
        if (stream != null && !pendingDraws.isEmpty()) {
            bindLightmap(commandBuffer, slot);
            stream.replay(commandBuffer, pendingDraws, slot, extentWidth, extentHeight, frameContext);
            pendingDraws = java.util.List.of();
        }

        vkCmdEndRendering(commandBuffer);

        // A screenshot asks for the frame the player is looking at, which is this one: it is taken here, after the
        // last draw and before the image becomes presentable. The copy has to be outside the rendering instance,
        // which is why the request is satisfied at this point rather than where the game asked.
        net.minecraftforge.client.render.screenshot.Screenshots.Request screenshot = pendingScreenshot;
        pendingScreenshot = null;
        boolean picture = screenshot != null;
        if (screenshot != null) {
            recordPictureCopy(commandBuffer, imageIndex, screenshot.width(), screenshot.height(), screenshot, stack);
        }

        // The frame is finished here: every draw has run, the screenshot copy has read what it needed, and the image
        // is about to be handed to the presentation engine. This is the last moment its contents can be kept.
        retainFrame(commandBuffer, imageIndex, stack);

        VkImageMemoryBarrier2.Buffer presentBarrier = VkImageMemoryBarrier2.calloc(1, stack);
        presentBarrier.get(0)
                .sType$Default()
                .srcStageMask(picture ? VK_PIPELINE_STAGE_2_TRANSFER_BIT
                        : VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .srcAccessMask(picture ? VK_ACCESS_2_TRANSFER_READ_BIT
                        : VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                .dstStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                .dstAccessMask(0)
                .oldLayout(picture ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
                        : VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL)
                .newLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                .image(images[imageIndex])
                .subresourceRange(colorRange(stack));
        VkDependencyInfo presentDependency = VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pImageMemoryBarriers(presentBarrier);
        vkCmdPipelineBarrier2(commandBuffer, presentDependency);

        VkCheck.check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");

        // Budgets, measured on the recorded frame rather than assumed: one instance for the window, one per bind, and
        // one more per framebuffer copy - a copy may not be recorded inside a rendering instance, so the instance is
        // closed around it and reopened with LOAD. Binds, not switches: a switch back to the window opens an instance
        // exactly like a switch into a target does, and the first version of this counted only the latter.
        int instances = RenderInstance.opened();
        int copies = VulkanImage.copyCount() - copiesBefore;
        int expectedCopies = copyOps + (screenshot != null ? 1 : 0);
        framesRecorded++;
        maxInstances = Math.max(maxInstances, instances);
        maxSwitches = Math.max(maxSwitches, switches);
        maxBinds = Math.max(maxBinds, binds);
        if (instances > binds + copyOps + 1) {
            instanceOverBudget++;
        }
        if (copies > expectedCopies) {
            copyOverBudget++;
        }
        // Every fifteen seconds, the same line the shutdown prints - by time, not by frame, because frame rate is not
        // a clock: an uncapped menu renders ten times faster than a world and would otherwise report ten times as
        // often. A run that is killed rather than closed still reports, and a budget that starts being exceeded is
        // visible while the session is still going.
        long now = System.nanoTime();
        if (lastReportAt == 0L) {
            // The first report is due fifteen seconds after the first frame, not immediately: a report on frame one
            // covers nothing and prints a line of zeroes that reads like a measurement.
            lastReportAt = now;
        }
        if (now - lastReportAt >= 15_000_000_000L) {
            lastReportAt = now;
            LOGGER.info("{}", report());
            LOGGER.info("{}", probeReport());
        }
    }

    /**
     * Copies the finished swapchain image out for the first few frames, so the picture that reaches the screen can be
     * looked at directly.
     *
     * <p>Every other diagnostic in this renderer reads an intermediate: the copied region, the atlas, the vertex
     * data. All of those have been correct while the screen was wrong, which is exactly the case the presented image
     * settles and they cannot.</p>
     */
    private void submit(int frame, int imageIndex, MemoryStack stack) {
        VkSemaphoreSubmitInfo.Buffer wait = VkSemaphoreSubmitInfo.calloc(1, stack);
        wait.get(0)
                .sType$Default()
                .semaphore(imageAcquiredSemaphores[frame])
                .stageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT);
        VkSemaphoreSubmitInfo.Buffer signal = VkSemaphoreSubmitInfo.calloc(1, stack);
        signal.get(0)
                .sType$Default()
                .semaphore(renderCompleteSemaphores[imageIndex])
                .stageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT);
        VkCommandBufferSubmitInfo.Buffer commandBufferInfo = VkCommandBufferSubmitInfo.calloc(1, stack);
        commandBufferInfo.get(0).sType$Default().commandBuffer(commandBuffers[frame]);

        // Reset here, immediately before the submit that will signal it, and not a line earlier: everything that can
        // throw - the recording, with every texture upload it does - runs before this point, and a fence left reset
        // with nothing submitted against it is a permanent freeze the next time this slot is waited on.
        VkCheck.check(vkResetFences(device, fences[frame]), "vkResetFences");

        VkSubmitInfo2.Buffer submitInfo = VkSubmitInfo2.calloc(1, stack);
        submitInfo.get(0)
                .sType$Default()
                .pWaitSemaphoreInfos(wait)
                .pCommandBufferInfos(commandBufferInfo)
                .pSignalSemaphoreInfos(signal);
        VkCheck.check(vkQueueSubmit2(context.graphicsQueue(), submitInfo, fences[frame]), "vkQueueSubmit2");
    }

    private void present(int imageIndex, MemoryStack stack) {
        VkPresentInfoKHR presentInfo = VkPresentInfoKHR.calloc(stack)
                .sType$Default()
                .pWaitSemaphores(stack.longs(renderCompleteSemaphores[imageIndex]))
                .swapchainCount(1)
                .pSwapchains(stack.longs(swapchain))
                .pImageIndices(stack.ints(imageIndex));
        int result = vkQueuePresentKHR(context.graphicsQueue(), presentInfo);
        if (result == VK_ERROR_OUT_OF_DATE_KHR || result == VK_SUBOPTIMAL_KHR) {
            outOfDate = true;
        } else if (result != VK_SUCCESS) {
            throw new VkCheck.VulkanException("vkQueuePresentKHR returned " + result);
        }
    }

    /**
     * Whether the window's pixel size differs from the swapchain's. A minimised window reports 0 and is ignored.
     *
     * <p>Reads the size the event pump recorded instead of asking SDL: this runs on the game thread, while
     * {@code SDL_GetWindowSizeInPixels} is a video function that may only run on the first thread. The recorded value
     * is that same call's answer, refreshed on the resize events that change it.</p>
     */
    private boolean windowSizeChanged() {
        int w = org.lwjgl.opengl.Display.getFramebufferWidth();
        int h = org.lwjgl.opengl.Display.getFramebufferHeight();
        if (w <= 0 || h <= 0) {
            return false;
        }
        return w != extentWidth || h != extentHeight;
    }

    private static VkImageSubresourceRange colorRange(MemoryStack stack) {
        return VkImageSubresourceRange.calloc(stack)
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .levelCount(1)
                .layerCount(1);
    }

    /**
     * The subresource range for barriers on the depth attachment.
     *
     * <p>The chosen format has both a depth and a stencil aspect, and {@code separateDepthStencilLayouts} is not
     * enabled, so the spec requires both bits here even though only depth is written. The image <i>view</i> still
     * asks for depth alone: a view selects what is sampled, not what is transitioned.</p>
     */
    private static VkImageSubresourceRange depthBarrierRange(MemoryStack stack) {
        return VkImageSubresourceRange.calloc(stack)
                .aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT)
                .levelCount(1)
                .layerCount(1);
    }

    private static VkImageSubresourceRange depthViewRange(MemoryStack stack) {
        return VkImageSubresourceRange.calloc(stack)
                .aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                .levelCount(1)
                .layerCount(1);
    }

    private void createCommandPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo createInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    // Command buffers are reset explicitly before every recording.
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(context.graphicsFamily());
            LongBuffer poolOut = stack.mallocLong(1);
            VkCheck.check(vkCreateCommandPool(device, createInfo, null, poolOut), "vkCreateCommandPool");
            commandPool = poolOut.get(0);

            VkCommandBufferAllocateInfo allocateInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType$Default()
                    .commandPool(commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(FRAMES_IN_FLIGHT);
            PointerBuffer buffers = stack.mallocPointer(FRAMES_IN_FLIGHT);
            VkCheck.check(vkAllocateCommandBuffers(device, allocateInfo, buffers), "vkAllocateCommandBuffers");
            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                commandBuffers[i] = new VkCommandBuffer(buffers.get(i), device);
            }
        }
    }

    private void createSyncObjects() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFenceCreateInfo fenceCreateInfo = VkFenceCreateInfo.calloc(stack)
                    .sType$Default()
                    // Signalled, or the very first wait would block until its timeout.
                    .flags(VK_FENCE_CREATE_SIGNALED_BIT);
            VkSemaphoreCreateInfo semaphoreCreateInfo = VkSemaphoreCreateInfo.calloc(stack).sType$Default();

            LongBuffer handleOut = stack.mallocLong(1);
            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                VkCheck.check(vkCreateFence(device, fenceCreateInfo, null, handleOut), "vkCreateFence");
                fences[i] = handleOut.get(0);
                VkCheck.check(vkCreateSemaphore(device, semaphoreCreateInfo, null, handleOut), "vkCreateSemaphore");
                imageAcquiredSemaphores[i] = handleOut.get(0);
            }
        }
    }

    /**
     * Requests a swap interval, rebuilding so it takes effect.
     *
     * <p>Mapped to a present mode rather than stored: {@code 1} is FIFO, which is vsync; {@code 0} is mailbox when
     * the surface offers it, because that is uncapped without tearing, and immediate otherwise. FIFO is the only
     * mode every implementation guarantees, so wanting it off can end in it being on - that fallback is logged,
     * since otherwise the setting silently does nothing.</p>
     */
    /** Installs the replay path for the game's own draws. */
    void setTextures(VulkanTextures textures) {
        this.textures = textures;
    }

    void setStream(VulkanStream stream) {
        this.stream = stream;
    }

    /** Installs the holder for the game's per-frame requests. */
    void setFrameRecording(net.minecraftforge.client.render.target.FrameRecording recording) {
        this.recording = recording;
    }

    void setSwapInterval(int interval, long window) {
        if (interval == swapInterval) {
            return;
        }
        swapInterval = interval;
        rebuild(window);
    }

    /** (Re)creates the swapchain and everything sized by the window. {@code oldSwapchain} is 0 on the first call. */
    private void rebuild(long window) {
        vkDeviceWaitIdle(device);
        destroySizedResources();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.malloc(stack);
            VkCheck.check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(context.physicalDevice(), context.surface(),
                    capabilities), "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");

            imageFormat = chooseSurfaceFormat(stack);
            int presentMode = choosePresentMode(stack);
            depthFormat = chooseDepthFormat(stack);

            // 0xFFFFFFFF means "the surface decides", which is what Wayland reports; asking the window is the only
            // way to get a usable extent there.
            if (capabilities.currentExtent().width() != 0xFFFFFFFF) {
                extentWidth = capabilities.currentExtent().width();
                extentHeight = capabilities.currentExtent().height();
            } else {
                IntBuffer width = stack.mallocInt(1);
                IntBuffer height = stack.mallocInt(1);
                SDLVideo.SDL_GetWindowSizeInPixels(window, width, height);
                extentWidth = clamp(width.get(0), capabilities.minImageExtent().width(),
                        capabilities.maxImageExtent().width());
                extentHeight = clamp(height.get(0), capabilities.minImageExtent().height(),
                        capabilities.maxImageExtent().height());
            }
            if (extentWidth <= 0 || extentHeight <= 0) {
                // A minimised window has no surface to draw into. Stay out of date until it comes back.
                outOfDate = true;
                return;
            }

            int imageCount = capabilities.minImageCount() + 1;
            if (capabilities.maxImageCount() > 0 && imageCount > capabilities.maxImageCount()) {
                imageCount = capabilities.maxImageCount();
            }

            VkSwapchainCreateInfoKHR createInfo = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType$Default()
                    .surface(context.surface())
                    .minImageCount(imageCount)
                    .imageFormat(imageFormat)
                    .imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
            VkExtent2D imageExtent = VkExtent2D.calloc(stack);
            imageExtent.width(extentWidth).height(extentHeight);
            createInfo
                    .imageExtent(imageExtent)
                    .imageArrayLayers(1)
                    // TRANSFER_SRC so the main menu's blur can read the framebuffer it is painting into.
                    // TRANSFER_DST as well: a blit's destination can be the window. OpenBlocks' sky block renderer
                    // copies a rectangle of a render target onto the screen, which is the ordinary use of
                    // glBlitFramebuffer and the reason this flag was missing - nothing had ever blitted before.
                    .imageUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .preTransform(capabilities.currentTransform())
                    .compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                    .presentMode(presentMode)
                    .clipped(true)
                    // 0, not the previous handle: it was destroyed above, and a destroyed handle is not a
                    // valid oldSwapchain. Reusing it would only save the driver some work anyway.
                    .oldSwapchain(0L);

            LongBuffer swapchainOut = stack.mallocLong(1);
            VkCheck.check(vkCreateSwapchainKHR(device, createInfo, null, swapchainOut), "vkCreateSwapchainKHR");
            swapchain = swapchainOut.get(0);

            IntBuffer countOut = stack.mallocInt(1);
            VkCheck.check(vkGetSwapchainImagesKHR(device, swapchain, countOut, null), "vkGetSwapchainImagesKHR");
            LongBuffer imagesOut = stack.mallocLong(countOut.get(0));
            VkCheck.check(vkGetSwapchainImagesKHR(device, swapchain, countOut, imagesOut), "vkGetSwapchainImagesKHR");

            images = new long[imagesOut.capacity()];
            imageViews = new long[imagesOut.capacity()];
            for (int i = 0; i < imagesOut.capacity(); i++) {
                images[i] = imagesOut.get(i);
                imageViews[i] = createImageView(images[i], imageFormat, VK_IMAGE_ASPECT_COLOR_BIT, stack);
            }

            createDepthResources(stack);
            if (retainFrames) {
                createRetainedResources(stack);
            }
            createRenderCompleteSemaphores(images.length);

            outOfDate = false;
            LOGGER.info("Vulkan swapchain: {}x{}, {} images, {}, present mode {}, depth {}", extentWidth, extentHeight,
                    images.length, formatName(imageFormat), presentMode, formatName(depthFormat));
        }
    }

    private void createDepthResources(MemoryStack stack) {
        VkImageCreateInfo imageCreateInfo = VkImageCreateInfo.calloc(stack)
                .sType$Default()
                .imageType(VK_IMAGE_TYPE_2D)
                .format(depthFormat);
        VkExtent3D depthExtent = VkExtent3D.calloc(stack);
        depthExtent.width(extentWidth).height(extentHeight).depth(1);
        imageCreateInfo
                .extent(depthExtent)
                .mipLevels(1)
                .arrayLayers(1)
                .samples(VK_SAMPLE_COUNT_1_BIT)
                .tiling(VK_IMAGE_TILING_OPTIMAL)
                // TRANSFER_SRC because the frame's depth is read, not only written: a mod's glCopyTexImage2D of
                // GL_DEPTH_COMPONENT is a vkCmdCopyImageToBuffer out of this image, and copying from an image whose
                // usage does not include TRANSFER_SRC is undefined - it happened to work on this driver, which is the
                // kind of thing that works until it does not.
                .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);

        for (int slot = 0; slot < FRAMES_IN_FLIGHT; slot++) {
            LongBuffer imageOut = stack.mallocLong(1);
            VkCheck.check(vkCreateImage(device, imageCreateInfo, null, imageOut), "vkCreateImage");
            depthImages[slot] = imageOut.get(0);

            VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, depthImages[slot], requirements);
            VkMemoryAllocateInfo allocateInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default()
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType(requirements.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack));
            LongBuffer memoryOut = stack.mallocLong(1);
            VkCheck.check(vkAllocateMemory(device, allocateInfo, null, memoryOut), "vkAllocateMemory");
            depthImageMemories[slot] = memoryOut.get(0);
            VulkanMemoryProbe.allocated();
            try {
                VkCheck.check(vkBindImageMemory(device, depthImages[slot], depthImageMemories[slot], 0L),
                        "vkBindImageMemory");

                // Both aspects: the stencil half of the format is what a mod's glStencilFunc writes to, and a depth-only
                // view cannot be attached as a stencil target.
                depthImageViews[slot] = createImageView(depthImages[slot], depthFormat,
                        VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT, stack);
            } catch (RuntimeException e) {
                if (depthImageViews[slot] != 0L) {
                    vkDestroyImageView(device, depthImageViews[slot], null);
                    depthImageViews[slot] = 0L;
                }
                if (depthImageMemories[slot] != 0L) {
                    vkFreeMemory(device, depthImageMemories[slot], null);
                    VulkanMemoryProbe.freed();
                    depthImageMemories[slot] = 0L;
                }
                if (depthImages[slot] != 0L) {
                    vkDestroyImage(device, depthImages[slot], null);
                    depthImages[slot] = 0L;
                }
                throw e;
            }
        }
    }

    /**
     * Allocates the image that keeps the last finished frame.
     *
     * <p>Same format and extent as the swapchain, because it is a straight copy of one of its images.</p>
     */
    private void createRetainedResources(MemoryStack stack) {
        VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                .sType$Default()
                .imageType(VK_IMAGE_TYPE_2D)
                .format(imageFormat);
        info.extent().width(extentWidth).height(extentHeight).depth(1);
        info.mipLevels(1)
                .arrayLayers(1)
                .samples(VK_SAMPLE_COUNT_1_BIT)
                .tiling(VK_IMAGE_TILING_OPTIMAL)
                .usage(org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                        | org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT
                        | org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                .initialLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED);

        LongBuffer imageOut = stack.mallocLong(1);
        VkCheck.check(vkCreateImage(device, info, null, imageOut), "vkCreateImage(retained frame)");
        retainedImage = imageOut.get(0);

        VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
        vkGetImageMemoryRequirements(device, retainedImage, requirements);
        VkMemoryAllocateInfo allocateInfo = VkMemoryAllocateInfo.calloc(stack)
                .sType$Default()
                .allocationSize(requirements.size())
                .memoryTypeIndex(memoryType(requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack));
        LongBuffer memoryOut = stack.mallocLong(1);
        VkCheck.check(vkAllocateMemory(device, allocateInfo, null, memoryOut), "vkAllocateMemory(retained frame)");
        retainedMemory = memoryOut.get(0);
        VulkanMemoryProbe.allocated();
        try {
            VkCheck.check(vkBindImageMemory(device, retainedImage, retainedMemory, 0L),
                    "vkBindImageMemory(retained frame)");
        } catch (RuntimeException e) {
            vkFreeMemory(device, retainedMemory, null);
            VulkanMemoryProbe.freed();
            retainedMemory = 0L;
            vkDestroyImage(device, retainedImage, null);
            retainedImage = 0L;
            throw e;
        }
        retainedLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
    }

    private void destroyRetainedResources() {
        if (retainedImage != 0L) {
            org.lwjgl.vulkan.VK10.vkDestroyImage(device, retainedImage, null);
            retainedImage = 0L;
        }
        if (retainedMemory != 0L) {
            org.lwjgl.vulkan.VK10.vkFreeMemory(device, retainedMemory, null);
            VulkanMemoryProbe.freed();
            retainedMemory = 0L;
        }
        retainedLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
    }

    /**
     * Copies this frame's finished image aside, for a copy issued at the top of the next frame.
     *
     * <p>Runs after the last draw and before the image is handed to the presentation engine, which is the last moment
     * its contents are this renderer's to read.</p>
     */
    private void retainFrame(VkCommandBuffer commandBuffer, int imageIndex, MemoryStack stack) {
        if (!retainFrames) {
            return;
        }
        if (retainedImage == 0L) {
            createRetainedResources(stack);
        }
        VulkanImage.transitionForTransfer(commandBuffer, stack, images[imageIndex],
                org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        VulkanImage.transitionForTransfer(commandBuffer, stack, retainedImage, retainedLayout,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        try (MemoryStack region = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageCopy.Buffer copy = org.lwjgl.vulkan.VkImageCopy.calloc(1, region);
            copy.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0)
                    .layerCount(1);
            copy.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0)
                    .layerCount(1);
            copy.get(0).srcOffset().set(0, 0, 0);
            copy.get(0).dstOffset().set(0, 0, 0);
            copy.get(0).extent().width(extentWidth).height(extentHeight).depth(1);
            org.lwjgl.vulkan.VK10.vkCmdCopyImage(commandBuffer, images[imageIndex],
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, retainedImage,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
        }
        // Straight to the layout the next frame's copy reads it in, so no frame ever has to move it again.
        VulkanImage.transitionForTransfer(commandBuffer, stack, retainedImage,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        retainedLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        // And the window's image goes back, because presenting needs it as an attachment.
        VulkanImage.transitionForTransfer(commandBuffer, stack, images[imageIndex],
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_ATTACHMENT_OPTIMAL);
    }

    private int memoryType(int allowedBits, int required, MemoryStack stack) {
        VkPhysicalDeviceMemoryProperties memoryProperties = VkPhysicalDeviceMemoryProperties.malloc(stack);
        vkGetPhysicalDeviceMemoryProperties(context.physicalDevice(), memoryProperties);
        for (int i = 0; i < memoryProperties.memoryTypeCount(); i++) {
            boolean allowed = (allowedBits & (1 << i)) != 0;
            boolean matches = (memoryProperties.memoryTypes(i).propertyFlags() & required) == required;
            if (allowed && matches) {
                return i;
            }
        }
        throw new VkCheck.VulkanException("no memory type for depth image (bits 0x" + Integer.toHexString(allowedBits) + ")");
    }

    private long createImageView(long image, int format, int aspect, MemoryStack stack) {
        VkImageViewCreateInfo createInfo = VkImageViewCreateInfo.calloc(stack)
                .sType$Default()
                .image(image)
                .viewType(VK_IMAGE_VIEW_TYPE_2D)
                .format(format)
                .subresourceRange(aspect == VK_IMAGE_ASPECT_COLOR_BIT ? colorRange(stack) : depthViewRange(stack));
        LongBuffer viewOut = stack.mallocLong(1);
        VkCheck.check(vkCreateImageView(device, createInfo, null, viewOut), "vkCreateImageView");
        return viewOut.get(0);
    }

    private void createRenderCompleteSemaphores(int count) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreCreateInfo createInfo = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
            LongBuffer handleOut = stack.mallocLong(1);
            renderCompleteSemaphores = new long[count];
            for (int i = 0; i < count; i++) {
                VkCheck.check(vkCreateSemaphore(device, createInfo, null, handleOut), "vkCreateSemaphore");
                renderCompleteSemaphores[i] = handleOut.get(0);
            }
        }
    }

    private int chooseSurfaceFormat(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VkCheck.check(vkGetPhysicalDeviceSurfaceFormatsKHR(context.physicalDevice(), context.surface(), count, null),
                "vkGetPhysicalDeviceSurfaceFormatsKHR");
        VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.malloc(count.get(0), stack);
        VkCheck.check(vkGetPhysicalDeviceSurfaceFormatsKHR(context.physicalDevice(), context.surface(), count, formats),
                "vkGetPhysicalDeviceSurfaceFormatsKHR");

        // B8G8R8A8_UNORM, deliberately, not the SRGB variant that is the "obviously correct" choice.
        //
        // The game was authored against GL without an sRGB framebuffer: every byte it writes is a gamma-space value,
        // every colour it sets is gamma-space, and all of its blending maths assumes that. Rendering into an sRGB
        // attachment would encode each stored fragment again, and the parts that cannot be decoded on the way in -
        // vertex colours, which arrive as plain numbers - come out visibly wrong: the font's 25% shadow at 0x3F
        // renders as 0x88, which reads as a pale ghost behind every string rather than a dark shadow.
        //
        // Matching the original's encoding is the faithful choice here, not the physically tidy one. A colour-managed
        // pipeline would have to convert colours at every one of the game's own call sites, which is not a renderer
        // change but a rewrite of how the game specifies colour.
        for (int i = 0; i < formats.capacity(); i++) {
            VkSurfaceFormatKHR format = formats.get(i);
            if (format.format() == VK_FORMAT_B8G8R8A8_UNORM
                    && format.colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                return format.format();
            }
        }
        for (int i = 0; i < formats.capacity(); i++) {
            VkSurfaceFormatKHR format = formats.get(i);
            if (format.format() == VK_FORMAT_B8G8R8A8_UNORM) {
                return format.format();
            }
        }
        return formats.get(0).format();
    }

    private int choosePresentMode(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VkCheck.check(vkGetPhysicalDeviceSurfacePresentModesKHR(context.physicalDevice(), context.surface(), count, null),
                "vkGetPhysicalDeviceSurfacePresentModesKHR");
        IntBuffer modes = stack.mallocInt(count.get(0));
        VkCheck.check(vkGetPhysicalDeviceSurfacePresentModesKHR(context.physicalDevice(), context.surface(), count, modes),
                "vkGetPhysicalDeviceSurfacePresentModesKHR");
        // Interval > 0 means vsync, and FIFO is the only mode guaranteed to exist that means it.
        if (swapInterval > 0) {
            for (int i = 0; i < modes.capacity(); i++) {
                if (modes.get(i) == VK_PRESENT_MODE_FIFO_KHR) {
                    return VK_PRESENT_MODE_FIFO_KHR;
                }
            }
            return modes.get(0);
        }
        // Interval 0 wants uncapped: mailbox first because it does not tear, immediate second.
        for (int wanted : new int[] {VK_PRESENT_MODE_MAILBOX_KHR, VK_PRESENT_MODE_IMMEDIATE_KHR}) {
            for (int i = 0; i < modes.capacity(); i++) {
                if (modes.get(i) == wanted) {
                    return wanted;
                }
            }
        }
        LOGGER.warn("vsync was turned off, but this surface offers neither mailbox nor immediate presentation; "
                + "staying on FIFO, so the frame rate remains capped");
        return VK_PRESENT_MODE_FIFO_KHR;
    }

    private int chooseDepthFormat(MemoryStack stack) {
        // The spec guarantees at least one of these two is usable as a depth attachment.
        int[] candidates = {VK_FORMAT_D32_SFLOAT_S8_UINT, VK_FORMAT_D24_UNORM_S8_UINT};
        VkFormatProperties properties = VkFormatProperties.malloc(stack);
        for (int candidate : candidates) {
            vkGetPhysicalDeviceFormatProperties(context.physicalDevice(), candidate, properties);
            if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) != 0) {
                return candidate;
            }
        }
        throw new VkCheck.VulkanException("no depth format usable as a depth attachment");
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String formatName(int format) {
        return switch (format) {
            case VK_FORMAT_B8G8R8A8_SRGB -> "B8G8R8A8_SRGB";
            case VK_FORMAT_D32_SFLOAT_S8_UINT -> "D32_SFLOAT_S8_UINT";
            case VK_FORMAT_D24_UNORM_S8_UINT -> "D24_UNORM_S8_UINT";
            case VK_FORMAT_UNDEFINED -> "UNDEFINED";
            default -> "format#" + format;
        };
    }

    private void destroySizedResources() {
        // The retained frame is the window's size too, so it goes with the swapchain rather than staying at a stale
        // extent - and it is released here at shutdown for the same reason.
        destroyRetainedResources();
        for (int slot = 0; slot < FRAMES_IN_FLIGHT; slot++) {
            if (depthImageViews[slot] != 0L) {
                vkDestroyImageView(device, depthImageViews[slot], null);
                depthImageViews[slot] = 0L;
            }
            if (depthImages[slot] != 0L) {
                vkDestroyImage(device, depthImages[slot], null);
                depthImages[slot] = 0L;
            }
            if (depthImageMemories[slot] != 0L) {
                vkFreeMemory(device, depthImageMemories[slot], null);
                VulkanMemoryProbe.freed();
                depthImageMemories[slot] = 0L;
            }
        }
        for (long view : imageViews) {
            if (view != 0L) {
                vkDestroyImageView(device, view, null);
            }
        }
        imageViews = new long[0];
        images = new long[0];
        for (long semaphore : renderCompleteSemaphores) {
            vkDestroySemaphore(device, semaphore, null);
        }
        renderCompleteSemaphores = new long[0];
        if (swapchain != 0L) {
            vkDestroySwapchainKHR(device, swapchain, null);
            swapchain = 0L;
        }
    }

    void close() {
        RenderWatchdog.blockingOn("waiting for the device to go idle at shutdown");
        vkDeviceWaitIdle(device);
        destroySizedResources();
        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            vkDestroyFence(device, fences[i], null);
            vkDestroySemaphore(device, imageAcquiredSemaphores[i], null);
        }
        vkDestroyCommandPool(device, commandPool, null);
    }
}
