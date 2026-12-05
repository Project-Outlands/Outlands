package net.minecraftforge.client.render.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK14;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The rule a device uses to rasterise a line wider than one pixel.
 *
 * <p><b>Why this is worth a decision rather than a constant.</b> GL rasterises a wide line as a rectangle. Vulkan does
 * not promise that, and the line rasterization extension exists precisely because the implementations differ: RADV
 * draws non-strict wide lines as parallelograms with slanted ends, llvmpipe draws squares. Immersive Engineering's
 * Tesla coil draws 4- and 8-pixel lines, so which rule is in force is visible in the game - and it must be the same
 * everywhere, or the same scene looks different on different machines.</p>
 *
 * <p><b>What has to be true for the rectangle.</b> Two things, and both of them: the extension is what allows the mode
 * to be set at all, and the {@code rectangularLines} feature bit is the device saying it can rasterise that shape. A
 * device with the extension but not the bit keeps its own shape - the same answer as a device without the extension,
 * and the honest one.</p>
 *
 * <p>The mode is decided once, when the device is created, and every pipeline inherits it: it is a device
 * capability wearing a pipeline state's clothes.</p>
 */
class LineRasterizationModeTest {

    @Test
    void theRectangleIsUsedOnlyWhenTheDeviceCanBeAskedForIt() {
        assertEquals(VK14.VK_LINE_RASTERIZATION_MODE_RECTANGULAR,
                VulkanPipeline.lineRasterizationMode(true, true),
                "the extension and the feature bit: the rule GL uses");
        assertEquals(VK14.VK_LINE_RASTERIZATION_MODE_DEFAULT,
                VulkanPipeline.lineRasterizationMode(true, false),
                "the extension without the feature bit: this device cannot rasterise that shape");
        assertEquals(VK14.VK_LINE_RASTERIZATION_MODE_DEFAULT,
                VulkanPipeline.lineRasterizationMode(false, true),
                "no extension: the mode cannot be set at all, whatever the feature bit says");
        assertEquals(VK14.VK_LINE_RASTERIZATION_MODE_DEFAULT,
                VulkanPipeline.lineRasterizationMode(false, false),
                "neither: the driver's own shape, which is what this backend had before");
    }
}
