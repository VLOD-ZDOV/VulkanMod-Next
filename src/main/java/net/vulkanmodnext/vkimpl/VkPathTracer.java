package net.vulkanmodnext.vkimpl;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Full compute-based Path Tracer using VK_KHR_ray_query + BDA vertex fetch,
 * paired with a full SVGF denoiser (temporal moments + 3-pass edge-stopping
 * A-Trous wavelet filter) and single-triangle depth+color present.
 */
final class VkPathTracer {

    private static final Logger LOGGER = LogManager.getLogger("VulkanModNext/PathTracer");
    private static final int UNIFORM_BYTES = 1280;

    private final VulkanContextImpl ctx;
    private final int slots;
    private final long pipelineCacheHandle;

    private boolean ready;
    private boolean broken;

    private int width;
    private int height;
    private boolean imagesInitialized;
    private int svgf1Layout = VK_IMAGE_LAYOUT_UNDEFINED;
    private int lastPtStyle = -1;
    private boolean lastNasaMode = false;
    private boolean lastFlashlightMode = false;
    private long boundRenderPass;

    // Pipelines & layouts
    private long traceDescLayout;
    private long tracePipeLayout;
    private long tracePipeline;

    private long temporalDescLayout;
    private long temporalPipeLayout;
    private long temporalPipeline;

    private long atrousDescLayout;
    private long atrousPipeLayout;
    private long atrousPipeline;

    private long presentDescLayout;
    private long presentPipeLayout;
    private long presentPipeline;

    private long descriptorPool;
    private long[] traceSets;      // slots * 2 (ping-pong)
    private long[] temporalSets;   // slots * 2 (ping-pong)
    private long[] atrousSets;     // slots * 4 (currPing 0..1 x atrousPing 0..1)
    private long presentSet;

    private long[] boundTlas;
    private int[] boundMetaVersion;
    private long[] boundAtlasView;
    private long[] boundAtlasSampler;

    private long[] uboBuffer;
    private long[] uboMemory;
    private long[] uboMapped;

    private long linearSampler;
    private long nearestSampler;

    // Screen-sized images
    private long radianceImage, radianceMem, radianceView;
    private long indirectImage, indirectMem, indirectView;
    private long albedoImage, albedoMem, albedoView;
    private long depthImage, depthMem, depthView;
    private long finalImage, finalMem, finalView;
    private final long[] normalDepthImage = new long[2];
    private final long[] normalDepthMem = new long[2];
    private final long[] normalDepthView = new long[2];
    private final long[] historyImage = new long[2];
    private final long[] historyMem = new long[2];
    private final long[] historyView = new long[2];
    private final long[] indHistoryImage = new long[2];
    private final long[] indHistoryMem = new long[2];
    private final long[] indHistoryView = new long[2];
    private final long[] momentsImage = new long[2];
    private final long[] momentsMem = new long[2];
    private final long[] momentsView = new long[2];
    private final long[] svgfImage = new long[2];
    private final long[] svgfMem = new long[2];
    private final long[] svgfView = new long[2];
    private final long[] indSvgfImage = new long[2];
    private final long[] indSvgfMem = new long[2];
    private final long[] indSvgfView = new long[2];
    private final long[] reservoirImage = new long[2];
    private final long[] reservoirMem = new long[2];
    private final long[] reservoirView = new long[2];

    private int ptFrameIndex;
    private final float[] invMvp = new float[16];
    private final float[] prevMvp = new float[16];
    private double prevViewX;
    private double prevViewY;
    private double prevViewZ;
    private boolean hasPrevFrame;
    private boolean lastCameraInWater;
    private int lastMaxBounces = -1;

    boolean isBroken() {
        return broken;
    }

    VkPathTracer(VulkanContextImpl ctx, int slots, long pipelineCacheHandle) {
        this.ctx = ctx;
        this.slots = Math.max(1, slots);
        this.pipelineCacheHandle = pipelineCacheHandle;
        this.traceSets = new long[this.slots * 2];
        this.temporalSets = new long[this.slots * 2];
        this.atrousSets = new long[this.slots * 4];
        this.boundTlas = new long[this.slots];
        this.boundMetaVersion = new int[this.slots];
        this.boundAtlasView = new long[this.slots];
        this.boundAtlasSampler = new long[this.slots];
        this.uboBuffer = new long[this.slots];
        this.uboMemory = new long[this.slots];
        this.uboMapped = new long[this.slots];
    }

    private VkDevice device() {
        return ctx.getDevice();
    }

    boolean isUsable() {
        return !broken && ctx.isPathTracingCapable();
    }

    void resetHistory() {
        hasPrevFrame = false;
        ptFrameIndex = 0;
    }

    /** Frees screen-sized PT storage images when path tracing is off or the world unloads. */
    void releaseImages() {
        if (device() == null || radianceImage == 0L) {
            resetHistory();
            return;
        }
        if (!VkTerrainRenderer.cardStoppedAnswering) {
            vkDeviceWaitIdle(device());
        }
        destroyImages();
        width = 0;
        height = 0;
        imagesInitialized = false;
        svgf1Layout = VK_IMAGE_LAYOUT_UNDEFINED;
        for (int s = 0; s < slots; s++) {
            boundTlas[s] = 0L;
            boundMetaVersion[s] = -1;
            boundAtlasView[s] = 0L;
            boundAtlasSampler[s] = 0L;
        }
        resetHistory();
    }

    boolean recordCompute(
            VkCommandBuffer cmd,
            int slot,
            int fbWidth,
            int fbHeight,
            long renderPass,
            VkRayTracing rayTracing,
            long atlasView,
            long atlasSampler,
            float[] mvp,
            double viewX,
            double viewY,
            double viewZ,
            float[] sunDir,
            float[] fogState,
            float rainStrength,
            float timeSeconds,
            float[] dynamicLights,
            int dynamicLightCount,
            int maxBounces,
            float[] materialSprites,
            int materialSpriteCount) {
        if (!isUsable() || rayTracing == null || atlasView == 0L || atlasSampler == 0L) {
            return false;
        }
        long tlas = rayTracing.topLevel(slot);
        long metaBuf = rayTracing.instanceMetaBuffer(slot);
        if (tlas == 0L || metaBuf == 0L) {
            return false;
        }
        try {
            int ptScale = readIntProp("vulkanmodnext.ptRenderScale", 100, 50, 100);
            int ptW = Math.max(64, (fbWidth * ptScale) / 100);
            int ptH = Math.max(64, (fbHeight * ptScale) / 100);
            ensurePipelines(renderPass);
            ensureImages(ptW, ptH);
            updateDescriptorsIfNeeded(slot, rayTracing, tlas, metaBuf, atlasView, atlasSampler);
            if (!writeUniforms(slot, ptW, ptH, mvp, viewX, viewY, viewZ,
                    sunDir, fogState, rainStrength, timeSeconds,
                    dynamicLights, dynamicLightCount, rayTracing.lastInstanceCount(),
                    rayTracing.effectiveRadiusBlocks(), maxBounces,
                    materialSprites, materialSpriteCount)) {
                resetHistory();
                return false;
            }

            int currPing = ptFrameIndex & 1;
            int setIdx = slot * 2 + currPing;

            try (MemoryStack stack = stackPush()) {
                // Ensure AS build writes are visible to compute ray queries
                VkMemoryBarrier.Buffer asBarrier = VkMemoryBarrier.calloc(1, stack);
                asBarrier.get(0)
                        .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                        .srcAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
                        .dstAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
                vkCmdPipelineBarrier(cmd,
                        KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                        0, asBarrier, null, null);

                if (!imagesInitialized) {
                    transitionImage(stack, cmd, radianceImage,
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indirectImage,
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, albedoImage,
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, depthImage,
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, finalImage,
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, svgfImage[0],
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, svgfImage[1],
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indSvgfImage[0],
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indSvgfImage[1],
                            VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                            0, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    svgf1Layout = VK_IMAGE_LAYOUT_GENERAL;
                    for (int i = 0; i < 2; i++) {
                        int initLayout = (i == currPing)
                                ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                        transitionImage(stack, cmd, normalDepthImage[i],
                                VK_IMAGE_LAYOUT_UNDEFINED, initLayout,
                                0, VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
                                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                        transitionImage(stack, cmd, historyImage[i],
                                VK_IMAGE_LAYOUT_UNDEFINED, initLayout,
                                0, VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
                                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                        transitionImage(stack, cmd, indHistoryImage[i],
                                VK_IMAGE_LAYOUT_UNDEFINED, initLayout,
                                0, VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
                                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                        transitionImage(stack, cmd, momentsImage[i],
                                VK_IMAGE_LAYOUT_UNDEFINED, initLayout,
                                0, VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
                                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                        transitionImage(stack, cmd, reservoirImage[i],
                                VK_IMAGE_LAYOUT_UNDEFINED, initLayout,
                                0, VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
                                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    }
                    imagesInitialized = true;
                } else {
                    transitionImage(stack, cmd, radianceImage,
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indirectImage,
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, albedoImage,
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, depthImage,
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, normalDepthImage[currPing],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, historyImage[currPing],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indHistoryImage[currPing],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, momentsImage[currPing],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, reservoirImage[currPing],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, svgfImage[0],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indSvgfImage[0],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    if (svgf1Layout != VK_IMAGE_LAYOUT_GENERAL) {
                        transitionImage(stack, cmd, svgfImage[1],
                                svgf1Layout, VK_IMAGE_LAYOUT_GENERAL,
                                VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                        transitionImage(stack, cmd, indSvgfImage[1],
                                svgf1Layout, VK_IMAGE_LAYOUT_GENERAL,
                                VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                        svgf1Layout = VK_IMAGE_LAYOUT_GENERAL;
                    }
                    transitionImage(stack, cmd, finalImage,
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                }

                int groupsX = (width + 7) / 8;
                int groupsY = (height + 7) / 8;

                // Pass 1: Path Tracing (ReSTIR DI + Direct/Specular + Multi-bounce Indirect GI)
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, tracePipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, tracePipeLayout,
                        0, stack.longs(traceSets[setIdx]), null);
                vkCmdDispatch(cmd, groupsX, groupsY, 1);

                transitionImage(stack, cmd, radianceImage,
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, indirectImage,
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, albedoImage,
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, normalDepthImage[currPing],
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, reservoirImage[currPing],
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, depthImage,
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);

                // Pass 2: Split Direct/Indirect SVGF Temporal Reprojection + Moments -> svgf[0], indSvgf[0]
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, temporalPipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, temporalPipeLayout,
                        0, stack.longs(temporalSets[setIdx]), null);
                vkCmdDispatch(cmd, groupsX, groupsY, 1);

                transitionImage(stack, cmd, historyImage[currPing],
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, indHistoryImage[currPing],
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, momentsImage[currPing],
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, svgfImage[0],
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                transitionImage(stack, cmd, indSvgfImage[0],
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

                // Pass 3..5: Split Direct/Indirect Edge-Stopping A-Trous Wavelet Filter
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, atrousPipeline);
                IntBuffer pc = stack.mallocInt(2);
                int atrousBase = slot * 4 + currPing * 2;
                boolean denoiserOn = !"false".equalsIgnoreCase(System.getProperty("vulkanmodnext.ptDenoiser", "true"));

                if (denoiserOn) {
                    // Step 1: svgf[0]/indSvgf[0] -> svgf[1]/indSvgf[1]
                    pc.put(0, 1).put(1, 0);
                    vkCmdPushConstants(cmd, atrousPipeLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pc);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, atrousPipeLayout,
                            0, stack.longs(atrousSets[atrousBase]), null);
                    vkCmdDispatch(cmd, groupsX, groupsY, 1);

                    transitionImage(stack, cmd, svgfImage[1],
                            VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indSvgfImage[1],
                            VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    svgf1Layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                    transitionImage(stack, cmd, svgfImage[0],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indSvgfImage[0],
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

                    // Step 2: svgf[1]/indSvgf[1] -> svgf[0]/indSvgf[0]
                    pc.put(0, 2).put(1, 0);
                    vkCmdPushConstants(cmd, atrousPipeLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pc);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, atrousPipeLayout,
                            0, stack.longs(atrousSets[atrousBase + 1]), null);
                    vkCmdDispatch(cmd, groupsX, groupsY, 1);

                    transitionImage(stack, cmd, svgfImage[0],
                            VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                    transitionImage(stack, cmd, indSvgfImage[0],
                            VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

                    // Step 4 (final): svgf[0] -> finalImage
                    pc.put(0, 4).put(1, 1);
                    vkCmdPushConstants(cmd, atrousPipeLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pc);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, atrousPipeLayout,
                            0, stack.longs(atrousSets[atrousBase]), null);
                    vkCmdDispatch(cmd, groupsX, groupsY, 1);
                } else {
                    // Bypass wavelet filter: single final composite pass (stepSize = 0, isFinal = 1)
                    pc.put(0, 0).put(1, 1);
                    vkCmdPushConstants(cmd, atrousPipeLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pc);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, atrousPipeLayout,
                            0, stack.longs(atrousSets[atrousBase]), null);
                    vkCmdDispatch(cmd, groupsX, groupsY, 1);
                }

                transitionImage(stack, cmd, finalImage,
                        VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
            }

            System.arraycopy(mvp, 0, prevMvp, 0, 16);
            prevViewX = viewX;
            prevViewY = viewY;
            prevViewZ = viewZ;
            hasPrevFrame = true;
            ptFrameIndex++;
            return true;
        } catch (Throwable t) {
            broken = true;
            LOGGER.error("Path tracer failed and has been disabled for this session", t);
            return false;
        }
    }

    void recordPresent(VkCommandBuffer cmd) {
        if (!ready || broken || presentPipeline == 0L || presentSet == 0L) {
            return;
        }
        try (MemoryStack stack = stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, presentPipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, presentPipeLayout,
                    0, stack.longs(presentSet), null);
            vkCmdDraw(cmd, 3, 1, 0, 0);
        }
    }

    private boolean writeUniforms(
            int slot, int w, int h, float[] mvp,
            double viewX, double viewY, double viewZ,
            float[] sunDir, float[] fogState, float rainStrength, float timeSeconds,
            float[] dynamicLights, int dynamicLightCount, int tlasInstanceCount,
            int maxRayDistance, int maxBounces,
            float[] materialSprites, int materialSpriteCount) {
        long base = uboMapped[slot];
        if (base == 0L) {
            return false;
        }
        if (!invertMatrix4x4(mvp, invMvp)) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            MemoryUtil.memPutFloat(base + i * 4L, invMvp[i]);
        }
        for (int i = 0; i < 16; i++) {
            MemoryUtil.memPutFloat(base + 64L + i * 4L, mvp[i]);
        }
        float[] pm = hasPrevFrame ? prevMvp : mvp;
        for (int i = 0; i < 16; i++) {
            MemoryUtil.memPutFloat(base + 128L + i * 4L, pm[i]);
        }
        // 192: cameraDelta (xyz, w = viewY)
        float dx = hasPrevFrame ? (float) (viewX - prevViewX) : 0.0f;
        float dy = hasPrevFrame ? (float) (viewY - prevViewY) : 0.0f;
        float dz = hasPrevFrame ? (float) (viewZ - prevViewZ) : 0.0f;
        MemoryUtil.memPutFloat(base + 192L, dx);
        MemoryUtil.memPutFloat(base + 196L, dy);
        MemoryUtil.memPutFloat(base + 200L, dz);
        MemoryUtil.memPutFloat(base + 204L, (float) viewY);

        // 208: sunDir (xyz, w = strength)
        float sx = sunDir != null ? sunDir[0] : 0.3f;
        float sy = sunDir != null ? sunDir[1] : 0.85f;
        float sz = sunDir != null ? sunDir[2] : 0.4f;
        float sLen = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (sLen > 1e-4f) {
            sx /= sLen;
            sy /= sLen;
            sz /= sLen;
        } else {
            sx = 0.0f;
            sy = 1.0f;
            sz = 0.0f;
        }
        boolean day = sy > -0.05f;
        float sunHeight = Math.max(0.0f, Math.min(1.0f, (sy + 0.05f) * 3.5f));
        float rainAtten = 1.0f - Math.max(0.0f, Math.min(1.0f, rainStrength)) * 0.72f;
        float sunStrength = day ? (sunHeight * rainAtten) : (Math.max(0.0f, -sy) * 0.14f * rainAtten);
        float traceX = day ? sx : -sx;
        float traceY = day ? sy : -sy;
        float traceZ = day ? sz : -sz;
        MemoryUtil.memPutFloat(base + 208L, traceX);
        MemoryUtil.memPutFloat(base + 212L, traceY);
        MemoryUtil.memPutFloat(base + 216L, traceZ);
        MemoryUtil.memPutFloat(base + 220L, sunStrength);

        // 5 curated PT styles: 0=Natural, 1=Golden Hour, 2=SEUS PTGI, 3=Complementary, 4=BSL Soft
        int ptStyle = readIntProp("vulkanmodnext.ptStyle", 0, 0, 4);
        if (lastPtStyle >= 0 && lastPtStyle != ptStyle) {
            resetHistory();
        }
        lastPtStyle = ptStyle;
        int softnessPct = readIntProp("vulkanmodnext.shadowSoftness", 35, 0, 100);
        float styleSoftMult = (ptStyle == 4) ? 1.25f : (ptStyle == 3 ? 0.75f : 1.0f);
        float sunRadiusRad = 0.002f + (softnessPct / 100.0f) * 0.020f * styleSoftMult;
        if (day) {
            float sunset = 1.0f - Math.min(1.0f, Math.max(0.0f, sy) * 3.0f);
            float sr = 2.25f + sunset * 1.15f;
            float sg = 2.15f - sunset * 1.00f;
            float sb = 1.98f - sunset * 1.35f;
            if (ptStyle == 1) { // Golden Hour: honey-gold sun
                sr *= 1.22f; sg *= 1.02f; sb *= 0.74f;
            } else if (ptStyle == 2) { // SEUS PTGI: realistic warm cream sun
                sr *= 1.14f; sg *= 1.06f; sb *= 0.90f;
            } else if (ptStyle == 3) { // Complementary: crisp vibrant daylight
                sr *= 1.08f; sg *= 1.08f; sb *= 1.05f;
            } else if (ptStyle == 4) { // BSL Soft: gentle warm sunlight
                sr *= 1.05f; sg *= 1.00f; sb *= 0.92f;
            }
            MemoryUtil.memPutFloat(base + 224L, sr);
            MemoryUtil.memPutFloat(base + 228L, sg);
            MemoryUtil.memPutFloat(base + 232L, sb);
        } else {
            MemoryUtil.memPutFloat(base + 224L, 0.34f);
            MemoryUtil.memPutFloat(base + 228L, 0.48f);
            MemoryUtil.memPutFloat(base + 232L, 0.82f);
        }
        MemoryUtil.memPutFloat(base + 236L, sunRadiusRad);

        // 240: skyZenith (rgb, w = timeSeconds)
        float dayFactor = Math.max(0.0f, Math.min(1.0f, (sy + 0.12f) * 2.5f));
        float zr = lerp(0.012f, 0.075f, dayFactor) * rainAtten + 0.09f * rainStrength;
        float zg = lerp(0.024f, 0.25f, dayFactor) * rainAtten + 0.11f * rainStrength;
        float zb = lerp(0.068f, 0.82f, dayFactor) * rainAtten + 0.15f * rainStrength;
        if (ptStyle == 1) { zr *= 1.12f; zg *= 0.96f; zb *= 0.88f; }
        else if (ptStyle == 2) { zr *= 0.82f; zg *= 0.96f; zb *= 1.16f; }
        else if (ptStyle == 3) { zr *= 0.88f; zg *= 1.14f; zb *= 1.24f; }
        else if (ptStyle == 4) { zr *= 1.02f; zg *= 1.04f; zb *= 1.06f; }
        MemoryUtil.memPutFloat(base + 240L, zr);
        MemoryUtil.memPutFloat(base + 244L, zg);
        MemoryUtil.memPutFloat(base + 248L, zb);
        MemoryUtil.memPutFloat(base + 252L, timeSeconds);

        // 256: skyHorizon (rgb, w = rainStrength)
        float hr = lerp(0.028f, 0.32f, dayFactor) * rainAtten + 0.20f * rainStrength;
        float hg = lerp(0.044f, 0.54f, dayFactor) * rainAtten + 0.22f * rainStrength;
        float hb = lerp(0.098f, 0.86f, dayFactor) * rainAtten + 0.26f * rainStrength;
        if (ptStyle == 1) { hr *= 1.35f; hg *= 1.08f; hb *= 0.82f; }
        else if (ptStyle == 2) { hr *= 1.12f; hg *= 1.04f; hb *= 0.98f; }
        else if (ptStyle == 3) { hr *= 1.02f; hg *= 1.14f; hb *= 1.16f; }
        else if (ptStyle == 4) { hr *= 1.20f; hg *= 1.08f; hb *= 0.96f; }
        MemoryUtil.memPutFloat(base + 256L, hr);
        MemoryUtil.memPutFloat(base + 260L, hg);
        MemoryUtil.memPutFloat(base + 264L, hb);
        MemoryUtil.memPutFloat(base + 268L, rainStrength);

        // 272: fogParams (rgb = fogColor linear, w = maxRayDist)
        float fr = fogState != null ? (float) Math.pow(Math.max(0.0f, fogState[0]), 2.2) : hr;
        float fg = fogState != null ? (float) Math.pow(Math.max(0.0f, fogState[1]), 2.2) : hg;
        float fb = fogState != null ? (float) Math.pow(Math.max(0.0f, fogState[2]), 2.2) : hb;
        MemoryUtil.memPutFloat(base + 272L, fr);
        MemoryUtil.memPutFloat(base + 276L, fg);
        MemoryUtil.memPutFloat(base + 280L, fb);
        MemoryUtil.memPutFloat(base + 284L, (float) maxRayDistance);

        // Exact eye-viewpoint underwater flag from TerrainHooks (never triggers in shallow puddles!)
        boolean cameraInWater = Boolean.getBoolean("vulkanmodnext.cameraInWater");
        if (cameraInWater != lastCameraInWater) {
            resetHistory();
            lastCameraInWater = cameraInWater;
        }
        int clampedBounces = Math.max(1, Math.min(6, maxBounces));
        if (lastMaxBounces >= 0 && lastMaxBounces != clampedBounces) {
            resetHistory();
        }
        lastMaxBounces = clampedBounces;

        boolean cloudsOn = !"false".equalsIgnoreCase(System.getProperty("vulkanmodnext.ptClouds", "true"));
        boolean nasaMode = Boolean.getBoolean("vulkanmodnext.ptNasaMode");
        boolean flashlightMode = Boolean.getBoolean("vulkanmodnext.heldFlashlight");
        if (nasaMode != lastNasaMode) {
            resetHistory();
            lastNasaMode = nasaMode;
        }
        if (flashlightMode != lastFlashlightMode) {
            resetHistory();
            lastFlashlightMode = flashlightMode;
        }
        int packedFlags = Math.max(1, Math.min(6, maxBounces))
                | (cloudsOn ? 0x100 : 0)
                | (nasaMode ? 0x200 : 0)
                | (flashlightMode ? 0x400 : 0)
                | ((ptStyle & 0xF) << 12);

        // 288: params (uvec4: width, height, frameIndex, maxBounces | flags)
        MemoryUtil.memPutInt(base + 288L, w);
        MemoryUtil.memPutInt(base + 292L, h);
        MemoryUtil.memPutInt(base + 296L, hasPrevFrame ? ptFrameIndex : 0);
        MemoryUtil.memPutInt(base + 300L, packedFlags);

        // 304: ptTuning (exposure, emissiveBoost, giBoost, temporalAlpha)
        int expPct = readIntProp("vulkanmodnext.ptExposure", 100, 50, 200);
        int giPct = readIntProp("vulkanmodnext.ptGiStrength", 100, 0, 200);
        float styleExp = (ptStyle == 2) ? 0.56f : (ptStyle == 4 ? 0.55f : 0.57f);
        float styleGi = (ptStyle == 1 || ptStyle == 2) ? 1.24f : (ptStyle == 3 ? 1.18f : 1.08f);
        MemoryUtil.memPutFloat(base + 304L, styleExp * (expPct / 100.0f));
        MemoryUtil.memPutFloat(base + 308L, 1.05f);
        MemoryUtil.memPutFloat(base + 312L, styleGi * (giPct / 100.0f));
        MemoryUtil.memPutFloat(base + 316L, 0.035f);

        // 320: lightInfo (lightCount, rawSunY, tlasInstanceCount, cameraInWater)
        int lc = Math.max(0, Math.min(32, dynamicLightCount));
        MemoryUtil.memPutFloat(base + 320L, (float) lc);
        MemoryUtil.memPutFloat(base + 324L, sy);
        MemoryUtil.memPutFloat(base + 328L, (float) tlasInstanceCount);
        MemoryUtil.memPutFloat(base + 332L, cameraInWater ? 1.0f : 0.0f);

        // 336: lights[32] (512 bytes)
        for (int i = 0; i < lc * 4; i++) {
            MemoryUtil.memPutFloat(base + 336L + i * 4L, dynamicLights[i]);
        }

        // 848: worldPhase (worldViewX mod 64, worldViewZ mod 64, materialSpriteCount, godRaysStrength)
        // Computed in double so water waves and caustics stay world-locked at any coordinate without seams.
        float phaseX = (float) (viewX - Math.floor(viewX / 64.0) * 64.0);
        float phaseZ = (float) (viewZ - Math.floor(viewZ / 64.0) * 64.0);
        int sc = materialSprites != null ? Math.max(0, Math.min(8, materialSpriteCount)) : 0;
        float godRays = readIntProp("vulkanmodnext.godRays", 45, 0, 100) / 100.0f;
        MemoryUtil.memPutFloat(base + 848L, phaseX);
        MemoryUtil.memPutFloat(base + 852L, phaseZ);
        MemoryUtil.memPutFloat(base + 856L, (float) sc);
        MemoryUtil.memPutFloat(base + 860L, godRays);

        // 864: materialSprites[16] (8 pairs of vec4: rect(minU,minV,maxU,maxV) + info(matId,0,0,0), 256 bytes)
        for (int i = 0; i < sc * 8; i++) {
            MemoryUtil.memPutFloat(base + 864L + i * 4L, materialSprites[i]);
        }
        return true;
    }

    private void ensurePipelines(long renderPass) {
        if (ready && boundRenderPass == renderPass) {
            return;
        }
        if (ready && boundRenderPass != renderPass) {
            vkDeviceWaitIdle(device());
            if (presentPipeline != 0L) {
                vkDestroyPipeline(device(), presentPipeline, null);
                presentPipeline = 0L;
            }
            try (MemoryStack stack = stackPush()) {
                createPresentPipeline(stack, renderPass);
            }
            boundRenderPass = renderPass;
            return;
        }

        try (MemoryStack stack = stackPush()) {
            VkSamplerCreateInfo samp = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR)
                    .minFilter(VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            LongBuffer pSamp = stack.mallocLong(1);
            check(vkCreateSampler(device(), samp, null, pSamp), "vkCreateSampler(pt linear)");
            linearSampler = pSamp.get(0);

            samp.magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST);
            check(vkCreateSampler(device(), samp, null, pSamp), "vkCreateSampler(pt nearest)");
            nearestSampler = pSamp.get(0);

            for (int s = 0; s < slots; s++) {
                long[] buf = createHostBuffer(stack, UNIFORM_BYTES, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
                uboBuffer[s] = buf[0];
                uboMemory[s] = buf[1];
                PointerBuffer pp = stack.mallocPointer(1);
                check(vkMapMemory(device(), uboMemory[s], 0, UNIFORM_BYTES, 0, pp), "vkMapMemory(pt ubo)");
                uboMapped[s] = pp.get(0);
            }

            LongBuffer pLayout = stack.mallocLong(1);

            // Trace layout: 0=AS, 1=SSBO, 2=UBO, 3=atlas, 4..9=StorageImage (rad,alb,nd,dep,ind,res), 10..11=Sampler (prevND,prevRes)
            VkDescriptorSetLayoutBinding.Buffer tb = VkDescriptorSetLayoutBinding.calloc(12, stack);
            tb.get(0).binding(0).descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            tb.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            tb.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            tb.get(3).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            for (int i = 4; i <= 9; i++) {
                tb.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            for (int i = 10; i <= 11; i++) {
                tb.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            check(vkCreateDescriptorSetLayout(device(),
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(tb), null, pLayout), "vkCreateDescriptorSetLayout(pt trace)");
            traceDescLayout = pLayout.get(0);

            // Temporal layout: 0=UBO, 1..7=Sampler, 8..10=StorageImage, 11..12=Sampler (ind), 13..14=StorageImage (ind)
            VkDescriptorSetLayoutBinding.Buffer mb = VkDescriptorSetLayoutBinding.calloc(15, stack);
            mb.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            for (int i = 1; i <= 7; i++) {
                mb.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            for (int i = 8; i <= 10; i++) {
                mb.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            for (int i = 11; i <= 12; i++) {
                mb.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            for (int i = 13; i <= 14; i++) {
                mb.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            check(vkCreateDescriptorSetLayout(device(),
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(mb), null, pLayout), "vkCreateDescriptorSetLayout(pt temporal)");
            temporalDescLayout = pLayout.get(0);

            // Atrous layout: 0=UBO, 1..3=Sampler, 4..5=StorageImage, 6=Sampler (inInd), 7=StorageImage (outInd)
            VkDescriptorSetLayoutBinding.Buffer ab = VkDescriptorSetLayoutBinding.calloc(8, stack);
            ab.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            for (int i = 1; i <= 3; i++) {
                ab.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            ab.get(4).binding(4).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            ab.get(5).binding(5).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            ab.get(6).binding(6).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            ab.get(7).binding(7).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            check(vkCreateDescriptorSetLayout(device(),
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(ab), null, pLayout), "vkCreateDescriptorSetLayout(pt atrous)");
            atrousDescLayout = pLayout.get(0);

            // Present layout: 0=finalColor sampler, 1=depth sampler
            VkDescriptorSetLayoutBinding.Buffer pb = VkDescriptorSetLayoutBinding.calloc(2, stack);
            pb.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            pb.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            check(vkCreateDescriptorSetLayout(device(),
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(pb), null, pLayout), "vkCreateDescriptorSetLayout(pt present)");
            presentDescLayout = pLayout.get(0);

            // Pipeline layouts
            LongBuffer pPipeLayout = stack.mallocLong(1);
            check(vkCreatePipelineLayout(device(),
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                            .pSetLayouts(stack.longs(traceDescLayout)), null, pPipeLayout),
                    "vkCreatePipelineLayout(pt trace)");
            tracePipeLayout = pPipeLayout.get(0);

            check(vkCreatePipelineLayout(device(),
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                            .pSetLayouts(stack.longs(temporalDescLayout)), null, pPipeLayout),
                    "vkCreatePipelineLayout(pt temporal)");
            temporalPipeLayout = pPipeLayout.get(0);

            VkPushConstantRange.Buffer atrousPc = VkPushConstantRange.calloc(1, stack);
            atrousPc.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(8);
            check(vkCreatePipelineLayout(device(),
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                            .pSetLayouts(stack.longs(atrousDescLayout))
                            .pPushConstantRanges(atrousPc), null, pPipeLayout),
                    "vkCreatePipelineLayout(pt atrous)");
            atrousPipeLayout = pPipeLayout.get(0);

            check(vkCreatePipelineLayout(device(),
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                            .pSetLayouts(stack.longs(presentDescLayout)), null, pPipeLayout),
                    "vkCreatePipelineLayout(pt present)");
            presentPipeLayout = pPipeLayout.get(0);

            // Pipelines
            tracePipeline = createComputePipeline(stack, "vulkanmodnext/shaders/pt_trace.comp.spv", tracePipeLayout);
            temporalPipeline = createComputePipeline(stack, "vulkanmodnext/shaders/pt_temporal.comp.spv", temporalPipeLayout);
            atrousPipeline = createComputePipeline(stack, "vulkanmodnext/shaders/pt_svgf_atrous.comp.spv", atrousPipeLayout);
            createPresentPipeline(stack, renderPass);
            boundRenderPass = renderPass;

            // Descriptor pool
            int nSets = slots * 2;
            int nAtrous = slots * 4;
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(5, stack);
            poolSizes.get(0).type(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                    .descriptorCount(nSets);
            poolSizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(nSets);
            poolSizes.get(2).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(nSets * 2 + nAtrous);
            poolSizes.get(3).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(nSets * 12 + nAtrous * 4 + 2);
            poolSizes.get(4).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(nSets * 11 + nAtrous * 3);
            LongBuffer pPool = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device(),
                    VkDescriptorPoolCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                            .maxSets(nSets * 2 + nAtrous + 1)
                            .pPoolSizes(poolSizes), null, pPool), "vkCreateDescriptorPool(pt)");
            descriptorPool = pPool.get(0);

            LongBuffer traceLayouts = stack.mallocLong(nSets);
            LongBuffer tempLayouts = stack.mallocLong(nSets);
            for (int i = 0; i < nSets; i++) {
                traceLayouts.put(i, traceDescLayout);
                tempLayouts.put(i, temporalDescLayout);
            }
            LongBuffer outSets = stack.mallocLong(nSets);
            check(vkAllocateDescriptorSets(device(),
                    VkDescriptorSetAllocateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                            .descriptorPool(descriptorPool)
                            .pSetLayouts(traceLayouts), outSets), "vkAllocateDescriptorSets(pt trace)");
            for (int i = 0; i < nSets; i++) traceSets[i] = outSets.get(i);

            check(vkAllocateDescriptorSets(device(),
                    VkDescriptorSetAllocateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                            .descriptorPool(descriptorPool)
                            .pSetLayouts(tempLayouts), outSets), "vkAllocateDescriptorSets(pt temporal)");
            for (int i = 0; i < nSets; i++) temporalSets[i] = outSets.get(i);

            LongBuffer atrousLayouts = stack.mallocLong(nAtrous);
            for (int i = 0; i < nAtrous; i++) atrousLayouts.put(i, atrousDescLayout);
            LongBuffer outAtrous = stack.mallocLong(nAtrous);
            check(vkAllocateDescriptorSets(device(),
                    VkDescriptorSetAllocateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                            .descriptorPool(descriptorPool)
                            .pSetLayouts(atrousLayouts), outAtrous), "vkAllocateDescriptorSets(pt atrous)");
            for (int i = 0; i < nAtrous; i++) atrousSets[i] = outAtrous.get(i);

            LongBuffer oneSet = stack.mallocLong(1);
            check(vkAllocateDescriptorSets(device(),
                    VkDescriptorSetAllocateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                            .descriptorPool(descriptorPool)
                            .pSetLayouts(stack.longs(presentDescLayout)), oneSet),
                    "vkAllocateDescriptorSets(pt present)");
            presentSet = oneSet.get(0);
        }
        ready = true;
        LOGGER.info("Path tracer + SVGF wavelet denoiser pipelines ready");
    }

    private long createComputePipeline(MemoryStack stack, String resource, long layout) {
        long mod = createShaderModule(stack, resource);
        try {
            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
            info.get(0)
                    .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                    .layout(layout)
                    .stage(VkPipelineShaderStageCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                            .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                            .module(mod)
                            .pName(stack.UTF8("main")));
            LongBuffer pPipe = stack.mallocLong(1);
            check(vkCreateComputePipelines(device(), pipelineCacheHandle, info, null, pPipe),
                    "vkCreateComputePipelines(" + resource + ")");
            return pPipe.get(0);
        } finally {
            vkDestroyShaderModule(device(), mod, null);
        }
    }

    private void createPresentPipeline(MemoryStack stack, long renderPass) {
        long vert = createShaderModule(stack, "vulkanmodnext/shaders/pt_present.vert.spv");
        long frag = createShaderModule(stack, "vulkanmodnext/shaders/pt_present.frag.spv");
        try {
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vert)
                    .pName(stack.UTF8("main"));
            stages.get(1)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(frag)
                    .pName(stack.UTF8("main"));

            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO);
            VkPipelineInputAssemblyStateCreateInfo inputAssembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                    .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            VkPipelineViewportStateCreateInfo viewportState = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                    .viewportCount(1)
                    .scissorCount(1);
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(VK_POLYGON_MODE_FILL)
                    .cullMode(VK_CULL_MODE_NONE)
                    .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
                    .lineWidth(1.0f);
            VkPipelineMultisampleStateCreateInfo ms = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            VkPipelineDepthStencilStateCreateInfo ds = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                    .depthTestEnable(true)
                    .depthWriteEnable(true)
                    .depthCompareOp(VK_COMPARE_OP_ALWAYS);
            VkPipelineColorBlendAttachmentState.Buffer blendAtt = VkPipelineColorBlendAttachmentState.calloc(1, stack);
            blendAtt.get(0).colorWriteMask(
                    VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                            | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .pAttachments(blendAtt);
            VkPipelineDynamicStateCreateInfo dyn = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));

            VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            info.get(0)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(raster)
                    .pMultisampleState(ms)
                    .pDepthStencilState(ds)
                    .pColorBlendState(blend)
                    .pDynamicState(dyn)
                    .layout(presentPipeLayout)
                    .renderPass(renderPass)
                    .subpass(0);
            LongBuffer pPipe = stack.mallocLong(1);
            check(vkCreateGraphicsPipelines(device(), pipelineCacheHandle, info, null, pPipe),
                    "vkCreateGraphicsPipelines(pt present)");
            presentPipeline = pPipe.get(0);
        } finally {
            vkDestroyShaderModule(device(), vert, null);
            vkDestroyShaderModule(device(), frag, null);
        }
    }

    private void ensureImages(int w, int h) {
        if (w == width && h == height && radianceImage != 0L) {
            return;
        }
        vkDeviceWaitIdle(device());
        destroyImages();
        width = Math.max(1, w);
        height = Math.max(1, h);
        imagesInitialized = false;
        svgf1Layout = VK_IMAGE_LAYOUT_UNDEFINED;
        hasPrevFrame = false;
        ptFrameIndex = 0;

        try (MemoryStack stack = stackPush()) {
            long[] out = new long[3];
            createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
            radianceImage = out[0]; radianceMem = out[1]; radianceView = out[2];

            createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
            indirectImage = out[0]; indirectMem = out[1]; indirectView = out[2];

            createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
            albedoImage = out[0]; albedoMem = out[1]; albedoView = out[2];

            createStorageImage(stack, width, height, VK_FORMAT_R32_SFLOAT, out);
            depthImage = out[0]; depthMem = out[1]; depthView = out[2];

            createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
            finalImage = out[0]; finalMem = out[1]; finalView = out[2];

            for (int i = 0; i < 2; i++) {
                createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
                normalDepthImage[i] = out[0]; normalDepthMem[i] = out[1]; normalDepthView[i] = out[2];

                createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
                historyImage[i] = out[0]; historyMem[i] = out[1]; historyView[i] = out[2];

                createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
                indHistoryImage[i] = out[0]; indHistoryMem[i] = out[1]; indHistoryView[i] = out[2];

                createStorageImage(stack, width, height, VK_FORMAT_R16G16_SFLOAT, out);
                momentsImage[i] = out[0]; momentsMem[i] = out[1]; momentsView[i] = out[2];

                createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
                svgfImage[i] = out[0]; svgfMem[i] = out[1]; svgfView[i] = out[2];

                createStorageImage(stack, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, out);
                indSvgfImage[i] = out[0]; indSvgfMem[i] = out[1]; indSvgfView[i] = out[2];

                createStorageImage(stack, width, height, VK_FORMAT_R32G32B32A32_SFLOAT, out);
                reservoirImage[i] = out[0]; reservoirMem[i] = out[1]; reservoirView[i] = out[2];
            }

            // Update temporal & atrous descriptors
            for (int s = 0; s < slots; s++) {
                boundTlas[s] = 0L;
                boundMetaVersion[s] = -1;
                boundAtlasView[s] = 0L;
                boundAtlasSampler[s] = 0L;
                VkDescriptorBufferInfo.Buffer uInfo = VkDescriptorBufferInfo.calloc(1, stack)
                        .buffer(uboBuffer[s]).offset(0).range(UNIFORM_BYTES);
                VkDescriptorImageInfo.Buffer iRad = imgInfo(stack, nearestSampler, radianceView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer iInd = imgInfo(stack, nearestSampler, indirectView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer iAlb = imgInfo(stack, nearestSampler, albedoView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer iDepth = imgInfo(stack, nearestSampler, depthView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer oSvgf0 = imgInfo(stack, VK_NULL_HANDLE, svgfView[0], VK_IMAGE_LAYOUT_GENERAL);
                VkDescriptorImageInfo.Buffer oSvgf1 = imgInfo(stack, VK_NULL_HANDLE, svgfView[1], VK_IMAGE_LAYOUT_GENERAL);
                VkDescriptorImageInfo.Buffer iSvgf0 = imgInfo(stack, nearestSampler, svgfView[0], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer iSvgf1 = imgInfo(stack, nearestSampler, svgfView[1], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer oIndSvgf0 = imgInfo(stack, VK_NULL_HANDLE, indSvgfView[0], VK_IMAGE_LAYOUT_GENERAL);
                VkDescriptorImageInfo.Buffer oIndSvgf1 = imgInfo(stack, VK_NULL_HANDLE, indSvgfView[1], VK_IMAGE_LAYOUT_GENERAL);
                VkDescriptorImageInfo.Buffer iIndSvgf0 = imgInfo(stack, nearestSampler, indSvgfView[0], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer iIndSvgf1 = imgInfo(stack, nearestSampler, indSvgfView[1], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer oFinal = imgInfo(stack, VK_NULL_HANDLE, finalView, VK_IMAGE_LAYOUT_GENERAL);

                for (int ping = 0; ping < 2; ping++) {
                    int prev = 1 - ping;
                    long tSet = temporalSets[s * 2 + ping];
                    VkDescriptorImageInfo.Buffer iND = imgInfo(stack, nearestSampler, normalDepthView[ping], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    VkDescriptorImageInfo.Buffer iHistR = imgInfo(stack, linearSampler, historyView[prev], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    VkDescriptorImageInfo.Buffer iHistInd = imgInfo(stack, linearSampler, indHistoryView[prev], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    VkDescriptorImageInfo.Buffer iHistND = imgInfo(stack, nearestSampler, normalDepthView[prev], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    VkDescriptorImageInfo.Buffer iHistMom = imgInfo(stack, linearSampler, momentsView[prev], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    VkDescriptorImageInfo.Buffer oHist = imgInfo(stack, VK_NULL_HANDLE, historyView[ping], VK_IMAGE_LAYOUT_GENERAL);
                    VkDescriptorImageInfo.Buffer oIndHist = imgInfo(stack, VK_NULL_HANDLE, indHistoryView[ping], VK_IMAGE_LAYOUT_GENERAL);
                    VkDescriptorImageInfo.Buffer oMom = imgInfo(stack, VK_NULL_HANDLE, momentsView[ping], VK_IMAGE_LAYOUT_GENERAL);

                    VkWriteDescriptorSet.Buffer wds = VkWriteDescriptorSet.calloc(15, stack);
                    wds.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(0)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(uInfo);
                    wds.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(1)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iRad);
                    wds.get(2).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(2)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iAlb);
                    wds.get(3).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(3)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iND);
                    wds.get(4).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(4)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iDepth);
                    wds.get(5).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(5)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iHistR);
                    wds.get(6).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(6)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iHistND);
                    wds.get(7).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(7)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iHistMom);
                    wds.get(8).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(8)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oHist);
                    wds.get(9).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(9)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oMom);
                    wds.get(10).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(10)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oSvgf0);
                    wds.get(11).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(11)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iInd);
                    wds.get(12).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(12)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iHistInd);
                    wds.get(13).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(13)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oIndHist);
                    wds.get(14).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(tSet).dstBinding(14)
                            .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oIndSvgf0);
                    vkUpdateDescriptorSets(device(), wds, null);

                    // Atrous sets for this (slot, currPing):
                    // [0]: reads svgf[0]/indSvgf[0], writes svgf[1]/indSvgf[1] (and finalImage when isFinal=1)
                    // [1]: reads svgf[1]/indSvgf[1], writes svgf[0]/indSvgf[0]
                    for (int aPing = 0; aPing < 2; aPing++) {
                        long aSet = atrousSets[s * 4 + ping * 2 + aPing];
                        VkWriteDescriptorSet.Buffer aw = VkWriteDescriptorSet.calloc(8, stack);
                        aw.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(0)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(uInfo);
                        aw.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(1)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                                .pImageInfo(aPing == 0 ? iSvgf0 : iSvgf1);
                        aw.get(2).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(2)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iAlb);
                        aw.get(3).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(3)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iND);
                        aw.get(4).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(4)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                                .pImageInfo(aPing == 0 ? oSvgf1 : oSvgf0);
                        aw.get(5).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(5)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oFinal);
                        aw.get(6).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(6)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                                .pImageInfo(aPing == 0 ? iIndSvgf0 : iIndSvgf1);
                        aw.get(7).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(aSet).dstBinding(7)
                                .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                                .pImageInfo(aPing == 0 ? oIndSvgf1 : oIndSvgf0);
                        vkUpdateDescriptorSets(device(), aw, null);
                    }
                }
            }

            VkDescriptorImageInfo.Buffer pCol = imgInfo(stack, linearSampler, finalView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkDescriptorImageInfo.Buffer pDep = imgInfo(stack, nearestSampler, depthView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkWriteDescriptorSet.Buffer pw = VkWriteDescriptorSet.calloc(2, stack);
            pw.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(presentSet).dstBinding(0)
                    .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(pCol);
            pw.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(presentSet).dstBinding(1)
                    .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(pDep);
            vkUpdateDescriptorSets(device(), pw, null);
        }
    }

    private void updateDescriptorsIfNeeded(
            int slot, VkRayTracing rayTracing, long tlas, long metaBuf, long atlasView, long atlasSampler) {
        int metaVer = rayTracing.instanceMetaVersion(slot);
        if (boundTlas[slot] == tlas && boundMetaVersion[slot] == metaVer
                && boundAtlasView[slot] == atlasView && boundAtlasSampler[slot] == atlasSampler) {
            return;
        }
        try (MemoryStack stack = stackPush()) {
            LongBuffer pAs = stack.longs(tlas);
            VkWriteDescriptorSetAccelerationStructureKHR asInfo =
                    VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
                            .sType(KHRAccelerationStructure.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET_ACCELERATION_STRUCTURE_KHR)
                            .pAccelerationStructures(pAs);
            VkDescriptorBufferInfo.Buffer metaInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(metaBuf).offset(0).range(rayTracing.instanceMetaCapacityBytes(slot));
            VkDescriptorBufferInfo.Buffer uboInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(uboBuffer[slot]).offset(0).range(UNIFORM_BYTES);
            VkDescriptorImageInfo.Buffer atlInfo = imgInfo(stack, atlasSampler, atlasView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkDescriptorImageInfo.Buffer oRad = imgInfo(stack, VK_NULL_HANDLE, radianceView, VK_IMAGE_LAYOUT_GENERAL);
            VkDescriptorImageInfo.Buffer oInd = imgInfo(stack, VK_NULL_HANDLE, indirectView, VK_IMAGE_LAYOUT_GENERAL);
            VkDescriptorImageInfo.Buffer oAlb = imgInfo(stack, VK_NULL_HANDLE, albedoView, VK_IMAGE_LAYOUT_GENERAL);
            VkDescriptorImageInfo.Buffer oDep = imgInfo(stack, VK_NULL_HANDLE, depthView, VK_IMAGE_LAYOUT_GENERAL);

            for (int ping = 0; ping < 2; ping++) {
                int prev = 1 - ping;
                long set = traceSets[slot * 2 + ping];
                VkDescriptorImageInfo.Buffer oND = imgInfo(stack, VK_NULL_HANDLE, normalDepthView[ping], VK_IMAGE_LAYOUT_GENERAL);
                VkDescriptorImageInfo.Buffer oRes = imgInfo(stack, VK_NULL_HANDLE, reservoirView[ping], VK_IMAGE_LAYOUT_GENERAL);
                VkDescriptorImageInfo.Buffer iPrevND = imgInfo(stack, nearestSampler, normalDepthView[prev], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkDescriptorImageInfo.Buffer iPrevRes = imgInfo(stack, nearestSampler, reservoirView[prev], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkWriteDescriptorSet.Buffer wds = VkWriteDescriptorSet.calloc(12, stack);
                wds.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).pNext(asInfo.address())
                        .dstSet(set).dstBinding(0).descriptorCount(1)
                        .descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR);
                wds.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(1)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(metaInfo);
                wds.get(2).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(2)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(uboInfo);
                wds.get(3).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(3)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(atlInfo);
                wds.get(4).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(4)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oRad);
                wds.get(5).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(5)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oAlb);
                wds.get(6).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(6)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oND);
                wds.get(7).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(7)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oDep);
                wds.get(8).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(8)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oInd);
                wds.get(9).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(9)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(oRes);
                wds.get(10).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(10)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iPrevND);
                wds.get(11).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(11)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(iPrevRes);
                vkUpdateDescriptorSets(device(), wds, null);
            }
        }
        boundTlas[slot] = tlas;
        boundMetaVersion[slot] = metaVer;
        boundAtlasView[slot] = atlasView;
        boundAtlasSampler[slot] = atlasSampler;
    }

    private static VkDescriptorImageInfo.Buffer imgInfo(MemoryStack stack, long sampler, long view, int layout) {
        return VkDescriptorImageInfo.calloc(1, stack)
                .sampler(sampler)
                .imageView(view)
                .imageLayout(layout);
    }

    private static void transitionImage(
            MemoryStack stack, VkCommandBuffer cmd, long image,
            int oldLayout, int newLayout, int srcAccess, int dstAccess, int srcStage, int dstStage) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                .srcAccessMask(srcAccess)
                .dstAccessMask(dstAccess)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image)
                .subresourceRange(r -> r
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1)
                        .baseArrayLayer(0).layerCount(1));
        vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
    }

    private void createStorageImage(MemoryStack stack, int w, int h, int format, long[] out) {
        VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                .imageType(VK_IMAGE_TYPE_2D)
                .format(format)
                .extent(e -> e.width(w).height(h).depth(1))
                .mipLevels(1)
                .arrayLayers(1)
                .samples(VK_SAMPLE_COUNT_1_BIT)
                .tiling(VK_IMAGE_TILING_OPTIMAL)
                .usage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
        LongBuffer pImg = stack.mallocLong(1);
        check(vkCreateImage(device(), info, null, pImg), "vkCreateImage(pt)");
        long img = pImg.get(0);

        VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
        vkGetImageMemoryRequirements(device(), img, req);
        VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                .allocationSize(req.size())
                .memoryTypeIndex(findMemoryType(stack, req.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
        LongBuffer pMem = stack.mallocLong(1);
        check(vkAllocateMemory(device(), alloc, null, pMem), "vkAllocateMemory(pt img)");
        long mem = pMem.get(0);
        check(vkBindImageMemory(device(), img, mem, 0), "vkBindImageMemory(pt img)");

        VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                .image(img)
                .viewType(VK_IMAGE_VIEW_TYPE_2D)
                .format(format)
                .subresourceRange(r -> r
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1)
                        .baseArrayLayer(0).layerCount(1));
        LongBuffer pView = stack.mallocLong(1);
        check(vkCreateImageView(device(), viewInfo, null, pView), "vkCreateImageView(pt)");
        out[0] = img;
        out[1] = mem;
        out[2] = pView.get(0);
    }

    private long[] createHostBuffer(MemoryStack stack, long size, int usage) {
        org.lwjgl.vulkan.VkBufferCreateInfo info = org.lwjgl.vulkan.VkBufferCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                .size(size)
                .usage(usage)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
        LongBuffer pBuf = stack.mallocLong(1);
        check(vkCreateBuffer(device(), info, null, pBuf), "vkCreateBuffer(pt ubo)");
        long buf = pBuf.get(0);

        VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
        vkGetBufferMemoryRequirements(device(), buf, req);
        VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                .allocationSize(req.size())
                .memoryTypeIndex(findMemoryType(stack, req.memoryTypeBits(),
                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT));
        LongBuffer pMem = stack.mallocLong(1);
        check(vkAllocateMemory(device(), alloc, null, pMem), "vkAllocateMemory(pt ubo)");
        long mem = pMem.get(0);
        check(vkBindBufferMemory(device(), buf, mem, 0), "vkBindBufferMemory(pt ubo)");
        return new long[]{buf, mem};
    }

    private int findMemoryType(MemoryStack stack, int typeBits, int properties) {
        VkPhysicalDeviceMemoryProperties memProps = VkPhysicalDeviceMemoryProperties.malloc(stack);
        vkGetPhysicalDeviceMemoryProperties(ctx.getPhysicalDevice(), memProps);
        for (int i = 0; i < memProps.memoryTypeCount(); i++) {
            if ((typeBits & (1 << i)) != 0
                    && (memProps.memoryTypes(i).propertyFlags() & properties) == properties) {
                return i;
            }
        }
        throw new IllegalStateException("No matching Vulkan memory type for path tracer");
    }

    private long createShaderModule(MemoryStack stack, String resource) {
        byte[] bytes;
        try (InputStream in = VkPathTracer.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing shader resource: " + resource);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            bytes = out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read shader resource: " + resource, e);
        }
        ByteBuffer code = MemoryUtil.memAlloc(bytes.length);
        try {
            code.put(bytes).flip();
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);
            LongBuffer pMod = stack.mallocLong(1);
            check(vkCreateShaderModule(device(), info, null, pMod), "vkCreateShaderModule(" + resource + ")");
            return pMod.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private void destroyImages() {
        destroyImage(radianceImage, radianceMem, radianceView);
        radianceImage = radianceMem = radianceView = 0L;
        destroyImage(indirectImage, indirectMem, indirectView);
        indirectImage = indirectMem = indirectView = 0L;
        destroyImage(albedoImage, albedoMem, albedoView);
        albedoImage = albedoMem = albedoView = 0L;
        destroyImage(depthImage, depthMem, depthView);
        depthImage = depthMem = depthView = 0L;
        destroyImage(finalImage, finalMem, finalView);
        finalImage = finalMem = finalView = 0L;
        for (int i = 0; i < 2; i++) {
            destroyImage(normalDepthImage[i], normalDepthMem[i], normalDepthView[i]);
            normalDepthImage[i] = normalDepthMem[i] = normalDepthView[i] = 0L;
            destroyImage(historyImage[i], historyMem[i], historyView[i]);
            historyImage[i] = historyMem[i] = historyView[i] = 0L;
            destroyImage(indHistoryImage[i], indHistoryMem[i], indHistoryView[i]);
            indHistoryImage[i] = indHistoryMem[i] = indHistoryView[i] = 0L;
            destroyImage(momentsImage[i], momentsMem[i], momentsView[i]);
            momentsImage[i] = momentsMem[i] = momentsView[i] = 0L;
            destroyImage(svgfImage[i], svgfMem[i], svgfView[i]);
            svgfImage[i] = svgfMem[i] = svgfView[i] = 0L;
            destroyImage(indSvgfImage[i], indSvgfMem[i], indSvgfView[i]);
            indSvgfImage[i] = indSvgfMem[i] = indSvgfView[i] = 0L;
            destroyImage(reservoirImage[i], reservoirMem[i], reservoirView[i]);
            reservoirImage[i] = reservoirMem[i] = reservoirView[i] = 0L;
        }
    }

    private void destroyImage(long img, long mem, long view) {
        if (view != 0L) vkDestroyImageView(device(), view, null);
        if (img != 0L) vkDestroyImage(device(), img, null);
        if (mem != 0L) vkFreeMemory(device(), mem, null);
    }

    void destroy() {
        if (device() == null) {
            return;
        }
        if (!VkTerrainRenderer.cardStoppedAnswering) {
            vkDeviceWaitIdle(device());
        }
        destroyImages();
        if (uboMemory != null) {
            for (int s = 0; s < slots; s++) {
                if (uboMemory[s] != 0L) {
                    if (uboMapped[s] != 0L) {
                        vkUnmapMemory(device(), uboMemory[s]);
                    }
                    if (uboBuffer[s] != 0L) {
                        vkDestroyBuffer(device(), uboBuffer[s], null);
                    }
                    vkFreeMemory(device(), uboMemory[s], null);
                    uboBuffer[s] = uboMemory[s] = uboMapped[s] = 0L;
                }
            }
        }
        if (descriptorPool != 0L) vkDestroyDescriptorPool(device(), descriptorPool, null);
        if (tracePipeline != 0L) vkDestroyPipeline(device(), tracePipeline, null);
        if (temporalPipeline != 0L) vkDestroyPipeline(device(), temporalPipeline, null);
        if (atrousPipeline != 0L) vkDestroyPipeline(device(), atrousPipeline, null);
        if (presentPipeline != 0L) vkDestroyPipeline(device(), presentPipeline, null);
        if (tracePipeLayout != 0L) vkDestroyPipelineLayout(device(), tracePipeLayout, null);
        if (temporalPipeLayout != 0L) vkDestroyPipelineLayout(device(), temporalPipeLayout, null);
        if (atrousPipeLayout != 0L) vkDestroyPipelineLayout(device(), atrousPipeLayout, null);
        if (presentPipeLayout != 0L) vkDestroyPipelineLayout(device(), presentPipeLayout, null);
        if (traceDescLayout != 0L) vkDestroyDescriptorSetLayout(device(), traceDescLayout, null);
        if (temporalDescLayout != 0L) vkDestroyDescriptorSetLayout(device(), temporalDescLayout, null);
        if (atrousDescLayout != 0L) vkDestroyDescriptorSetLayout(device(), atrousDescLayout, null);
        if (presentDescLayout != 0L) vkDestroyDescriptorSetLayout(device(), presentDescLayout, null);
        if (linearSampler != 0L) vkDestroySampler(device(), linearSampler, null);
        if (nearestSampler != 0L) vkDestroySampler(device(), nearestSampler, null);
        descriptorPool = tracePipeline = temporalPipeline = atrousPipeline = presentPipeline = 0L;
        tracePipeLayout = temporalPipeLayout = atrousPipeLayout = presentPipeLayout = 0L;
        traceDescLayout = temporalDescLayout = atrousDescLayout = presentDescLayout = 0L;
        linearSampler = nearestSampler = 0L;
        ready = false;
    }

    private static int readIntProp(String key, int fallback, int min, int max) {
        try {
            int v = Integer.parseInt(System.getProperty(key, Integer.toString(fallback)));
            return v < min ? min : (v > max ? max : v);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static void identity(float[] m) {
        for (int i = 0; i < 16; i++) m[i] = 0.0f;
        m[0] = m[5] = m[10] = m[15] = 1.0f;
    }

    private static boolean invertMatrix4x4(float[] m, float[] inv) {
        float m00 = m[0], m01 = m[1], m02 = m[2], m03 = m[3];
        float m10 = m[4], m11 = m[5], m12 = m[6], m13 = m[7];
        float m20 = m[8], m21 = m[9], m22 = m[10], m23 = m[11];
        float m30 = m[12], m31 = m[13], m32 = m[14], m33 = m[15];

        float b00 = m00 * m11 - m01 * m10;
        float b01 = m00 * m12 - m02 * m10;
        float b02 = m00 * m13 - m03 * m10;
        float b03 = m01 * m12 - m02 * m11;
        float b04 = m01 * m13 - m03 * m11;
        float b05 = m02 * m13 - m03 * m12;
        float b06 = m20 * m31 - m21 * m30;
        float b07 = m20 * m32 - m22 * m30;
        float b08 = m20 * m33 - m23 * m30;
        float b09 = m21 * m32 - m22 * m31;
        float b10 = m21 * m33 - m23 * m31;
        float b11 = m22 * m33 - m23 * m32;

        float det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06;
        if (!Float.isFinite(det) || Math.abs(det) < 1e-12f) {
            return false;
        }
        float invDet = 1.0f / det;
        inv[0]  = ( m11 * b11 - m12 * b10 + m13 * b09) * invDet;
        inv[1]  = (-m01 * b11 + m02 * b10 - m03 * b09) * invDet;
        inv[2]  = ( m31 * b05 - m32 * b04 + m33 * b03) * invDet;
        inv[3]  = (-m21 * b05 + m22 * b04 - m23 * b03) * invDet;
        inv[4]  = (-m10 * b11 + m12 * b08 - m13 * b07) * invDet;
        inv[5]  = ( m00 * b11 - m02 * b08 + m03 * b07) * invDet;
        inv[6]  = (-m30 * b05 + m32 * b02 - m33 * b01) * invDet;
        inv[7]  = ( m20 * b05 - m22 * b02 + m23 * b01) * invDet;
        inv[8]  = ( m10 * b10 - m11 * b08 + m13 * b06) * invDet;
        inv[9]  = (-m00 * b10 + m01 * b08 - m03 * b06) * invDet;
        inv[10] = ( m30 * b04 - m31 * b02 + m33 * b00) * invDet;
        inv[11] = (-m20 * b04 + m21 * b02 - m23 * b00) * invDet;
        inv[12] = (-m10 * b09 + m11 * b07 - m12 * b06) * invDet;
        inv[13] = ( m00 * b09 - m01 * b07 + m02 * b06) * invDet;
        inv[14] = (-m30 * b03 + m31 * b01 - m32 * b00) * invDet;
        inv[15] = ( m20 * b03 - m21 * b01 + m22 * b00) * invDet;
        for (int i = 0; i < 16; i++) {
            if (!Float.isFinite(inv[i])) {
                return false;
            }
        }
        return true;
    }

    private static void check(int result, String call) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(call + " failed with VkResult " + result);
        }
    }
}
