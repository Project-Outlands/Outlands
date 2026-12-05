package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.shader.GlShaders;
import net.minecraftforge.client.render.vulkan.shader.SpirvReflection;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkDevice;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_COMPUTE;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.vkAllocateDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkCmdBindDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkCmdBindPipeline;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;
import static org.lwjgl.vulkan.VK10.vkCreateComputePipelines;
import static org.lwjgl.vulkan.VK10.vkCreateDescriptorPool;
import static org.lwjgl.vulkan.VK10.vkCreateDescriptorSetLayout;
import static org.lwjgl.vulkan.VK10.vkCreatePipelineLayout;
import static org.lwjgl.vulkan.VK10.vkDestroyDescriptorPool;
import static org.lwjgl.vulkan.VK10.vkDestroyDescriptorSetLayout;
import static org.lwjgl.vulkan.VK10.vkDestroyPipeline;
import static org.lwjgl.vulkan.VK10.vkDestroyPipelineLayout;
import static org.lwjgl.vulkan.VK10.vkResetDescriptorPool;
import static org.lwjgl.vulkan.VK10.vkUpdateDescriptorSets;

/**
 * A compute pipeline and the descriptor sets one dispatch needs.
 *
 * <p><b>Why this is not {@code VulkanProgram}.</b> The two share nothing but a shader module. A graphics pipeline has
 * a vertex input, attachments, blend state and a pipeline key per draw state; a compute pipeline has none of those and
 * one pipeline per program. Trying to express both through one class would have given the graphics path half a dozen
 * fields that are meaningless to it, and the compute path a per-draw cache it does not need.</p>
 *
 * <p><b>Where the bindings come from.</b> Reflection, as everywhere else: each storage block's (set, binding) becomes a
 * {@code STORAGE_BUFFER} descriptor, and the block's *name* is what the API matches a mod's {@code Storage} against.
 * The mod names its buffer the same way it names the variable in the shader, which is the same rule textures already
 * follow.</p>
 */
final class VulkanCompute implements AutoCloseable {

    /** Sets one frame may allocate. A dispatch gets one set per set index; sixteen dispatches is a generous frame. */
    private static final int POOL_SETS = 64;

    private final VkDevice device;
    private final long pipeline;
    private final long pipelineLayout;
    private final long[] setLayouts;
    private final List<SpirvReflection.Block> blocks;
    private final long[] pools = new long[VulkanSwapchain.FRAMES_IN_FLIGHT];

    private VulkanCompute(VkDevice device, long pipeline, long pipelineLayout, long[] setLayouts,
                          List<SpirvReflection.Block> blocks) {
        this.device = device;
        this.pipeline = pipeline;
        this.pipelineLayout = pipelineLayout;
        this.setLayouts = setLayouts;
        this.blocks = blocks;
    }

    /**
     * Builds the pipeline for a linked compute program.
     *
     * @throws IllegalStateException when the program declares bindings this backend cannot express, naming which
     */
    static VulkanCompute create(VkDevice device, GlShaders.Program source) {
        List<SpirvReflection.Block> blocks = source.storageBlocks();
        for (SpirvReflection.Block block : blocks) {
            if (!block.storage()) {
                throw new IllegalStateException("compute program " + source.id() + " declares a uniform block at set "
                        + block.set() + " binding " + block.binding() + "; a compute program's data is storage"
                        + " buffers, and a uniform block would need a per-dispatch copy this path does not make");
            }
        }
        if (!source.samplerUniforms().isEmpty()) {
            throw new IllegalStateException("compute program " + source.id() + " samples textures, which this"
                    + " backend does not bind for compute yet");
        }
        byte[] spirv = source.stageModule(GlShaders.COMPUTE_SHADER);
        if (spirv == null) {
            throw new IllegalStateException("program " + source.id() + " has no compute stage");
        }

        VulkanShader shader = VulkanShader.create(device, spirv, "compute program " + source.id());
        long[] setLayouts = new long[0];
        long pipelineLayout = 0L;
        long pipeline = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int sets = 0;
            for (SpirvReflection.Block block : blocks) {
                sets = Math.max(sets, block.set() + 1);
            }
            setLayouts = new long[sets];
            for (int set = 0; set < sets; set++) {
                setLayouts[set] = createSetLayout(device, blocks, set, stack);
            }
            VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default();
            if (sets > 0) {
                layoutInfo.pSetLayouts(stack.longs(setLayouts));
            }
            LongBuffer layoutOut = stack.mallocLong(1);
            VkCheck.check(vkCreatePipelineLayout(device, layoutInfo, null, layoutOut),
                    "vkCreatePipelineLayout(compute)");
            pipelineLayout = layoutOut.get(0);

            VkPipelineShaderStageCreateInfo.Buffer stage = VkPipelineShaderStageCreateInfo.calloc(1, stack);
            stage.get(0).sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(shader.handle())
                    .pName(stack.UTF8("main"));
            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
            info.get(0).sType$Default().stage(stage.get(0)).layout(pipelineLayout);
            LongBuffer pipelineOut = stack.mallocLong(1);
            VkCheck.check(vkCreateComputePipelines(device,
                    net.minecraftforge.client.render.vulkan.VulkanPipeline.pipelineCache(), info, null, pipelineOut),
                    "vkCreateComputePipelines");
            pipeline = pipelineOut.get(0);
        } catch (RuntimeException e) {
            for (long layout : setLayouts) {
                if (layout != 0L) {
                    vkDestroyDescriptorSetLayout(device, layout, null);
                }
            }
            if (pipeline != 0L) {
                vkDestroyPipeline(device, pipeline, null);
            }
            if (pipelineLayout != 0L) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
            }
            shader.close();
            throw e;
        }
        shader.close();

        VulkanCompute compute = new VulkanCompute(device, pipeline, pipelineLayout, setLayouts, blocks);
        try {
            for (int slot = 0; slot < compute.pools.length; slot++) {
                compute.pools[slot] = createPool(device);
            }
        } catch (RuntimeException e) {
            compute.close();
            throw e;
        }
        return compute;
    }

    private static long createSetLayout(VkDevice device, List<SpirvReflection.Block> blocks, int set,
                                        MemoryStack stack) {
        List<SpirvReflection.Block> inSet = new ArrayList<>();
        for (SpirvReflection.Block block : blocks) {
            if (block.set() == set) {
                inSet.add(block);
            }
        }
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(inSet.size(), stack);
        for (int i = 0; i < inSet.size(); i++) {
            bindings.get(i).binding(inSet.get(i).binding()).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
        }
        VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                .sType$Default()
                .pBindings(bindings);
        LongBuffer out = stack.mallocLong(1);
        VkCheck.check(vkCreateDescriptorSetLayout(device, info, null, out), "vkCreateDescriptorSetLayout(compute)");
        return out.get(0);
    }

    private static long createPool(VkDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(POOL_SETS * 8);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .maxSets(POOL_SETS)
                    .pPoolSizes(sizes);
            LongBuffer out = stack.mallocLong(1);
            VkCheck.check(vkCreateDescriptorPool(device, info, null, out), "vkCreateDescriptorPool(compute)");
            return out.get(0);
        }
    }

    /** The bindings a dispatch needs, by the block name the shader declared. */
    interface Bindings {
        /**
         * The buffer bound to this block, or {@code 0} when the mod supplied none.
         *
         * @param name      the instance name, which is what the shader's expressions use
         * @param blockName the block's own name, which is what a mod usually writes on its side
         */
        long buffer(String name, String blockName);
    }

    /** The storage blocks this pipeline binds, in declaration order, for a caller that wants to prepare them. */
    List<SpirvReflection.Block> blocks() {
        return blocks;
    }

    /** Starts a frame: the descriptor sets this slot used are free to reuse. */
    void prepareFrame(int slot) {
        vkResetDescriptorPool(device, pools[slot], 0);
    }

    /**
     * Records one dispatch.
     *
     * <p>Must be called outside a rendering instance: Vulkan forbids compute inside one, which is why the frame's
     * replay ends the instance around a dispatch.</p>
     */
    void record(VkCommandBuffer commandBuffer, int slot, int groupsX, int groupsY, int groupsZ, Bindings bindings) {
        vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
        if (setLayouts.length > 0) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer sets = stack.mallocLong(setLayouts.length);
                long[] buffers = new long[blocks.size()];
                for (int i = 0; i < blocks.size(); i++) {
                    SpirvReflection.Block block = blocks.get(i);
                    buffers[i] = bindings.buffer(block.name(), block.blockName());
                    if (buffers[i] == 0L) {
                        throw new IllegalStateException("the shader declares storage buffer '" + block.name()
                                + "' (block '" + block.blockName() + "') and no Storage was created under either name");
                    }
                }
                VkDescriptorSetAllocateInfo allocate = VkDescriptorSetAllocateInfo.calloc(stack)
                        .sType$Default()
                        .descriptorPool(pools[slot])
                        .pSetLayouts(stack.longs(setLayouts));
                LongBuffer setOut = stack.mallocLong(setLayouts.length);
                VkCheck.check(vkAllocateDescriptorSets(device, allocate, setOut),
                        "vkAllocateDescriptorSets(compute)");
                for (int set = 0; set < setLayouts.length; set++) {
                    sets.put(set, setOut.get(set));
                }

                org.lwjgl.vulkan.VkDescriptorBufferInfo.Buffer infos =
                        org.lwjgl.vulkan.VkDescriptorBufferInfo.calloc(blocks.size(), stack);
                org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer writes =
                        org.lwjgl.vulkan.VkWriteDescriptorSet.calloc(blocks.size(), stack);
                for (int i = 0; i < blocks.size(); i++) {
                    SpirvReflection.Block block = blocks.get(i);
                    infos.get(i).buffer(buffers[i]).offset(0L)
                            .range(org.lwjgl.vulkan.VK10.VK_WHOLE_SIZE);
                    writes.get(i)
                            .sType$Default()
                            .dstSet(setOut.get(block.set()))
                            .dstBinding(block.binding())
                            .descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                            .pBufferInfo(infos.slice(i, 1));
                }
                vkUpdateDescriptorSets(device, writes, null);
                vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, sets, null);
            }
        }
        vkCmdDispatch(commandBuffer, groupsX, groupsY, groupsZ);
    }

    @Override
    public void close() {
        for (int slot = 0; slot < pools.length; slot++) {
            if (pools[slot] != 0L) {
                vkDestroyDescriptorPool(device, pools[slot], null);
                pools[slot] = 0L;
            }
        }
        vkDestroyPipeline(device, pipeline, null);
        for (long layout : setLayouts) {
            if (layout != 0L) {
                vkDestroyDescriptorSetLayout(device, layout, null);
            }
        }
        vkDestroyPipelineLayout(device, pipelineLayout, null);
    }
}
