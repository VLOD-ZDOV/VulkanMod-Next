package net.vulkanmodnext.mixin;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.VboRenderList;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.client.renderer.vertex.VertexBuffer;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.math.BlockPos;
import net.vulkanmodnext.client.GlFacingGroups;
import net.vulkanmodnext.client.TerrainHooks;
import net.vulkanmodnext.client.VertexBufferSlot;
import net.vulkanmodnext.client.VulkanConfig;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * The chunk-drawing chokepoint: when this fires, the game has already built
 * the exact visible chunk list for the layer. If the Vulkan terrain renderer
 * takes the layer, the vanilla GL draw is skipped entirely. In OpenGL
 * fallback mode, opaque/cutout layers with facing groups skip back-facing
 * shelves before vertex shading.
 */
@Mixin(VboRenderList.class)
public abstract class VboRenderListMixin extends net.minecraft.client.renderer.ChunkRenderContainer {

    @Unique
    private final int[] vulkanmodnext$firsts = new int[4];

    @Unique
    private final int[] vulkanmodnext$counts = new int[4];

    @Unique
    private final double[] vulkanmodnext$camOffset = new double[3];

    @Shadow
    private void setupArrayPointers() {
    }

    @Inject(method = "renderChunkLayer", at = @At("HEAD"), cancellable = true)
    private void vulkanmodnext$renderViaVulkan(BlockRenderLayer layer, CallbackInfo ci) {
        List<RenderChunk> chunks = this.renderChunks;
        if (TerrainHooks.renderChunkLayer(layer, chunks)) {
            chunks.clear();
            ci.cancel();
            return;
        }
        // Vanilla is about to draw this one. Timing it is how we learn what the
        // layers we do not take actually cost — over an ocean that is the whole
        // frame, and it decides whether moving translucent into Vulkan pays.
        TerrainHooks.beginVanillaLayer(layer, chunks.size());

        if (!this.initialized
                || layer == BlockRenderLayer.TRANSLUCENT
                || !VulkanConfig.isGroupFacings()
                || chunks.isEmpty()) {
            return;
        }

        GlFacingGroups.readCameraOffset(this.vulkanmodnext$camOffset);
        ChunkRenderContainerAccessor container = (ChunkRenderContainerAccessor) this;
        double viewX = container.vulkanmodnext$viewEntityX() + this.vulkanmodnext$camOffset[0];
        double viewY = container.vulkanmodnext$viewEntityY() + this.vulkanmodnext$camOffset[1];
        double viewZ = container.vulkanmodnext$viewEntityZ() + this.vulkanmodnext$camOffset[2];

        int layerIdx = layer.ordinal();
        for (int i = 0, n = chunks.size(); i < n; i++) {
            RenderChunk renderchunk = chunks.get(i);
            VertexBuffer vertexbuffer = renderchunk.getVertexBufferByLayer(layerIdx);
            GlFacingGroups.ChunkGroups groups = ((VertexBufferSlot) (Object) vertexbuffer).vulkanmodnext$glGroups();
            if (groups != null) {
                BlockPos pos = renderchunk.getPosition();
                int runs = GlFacingGroups.visibleRuns(
                        groups,
                        viewX - pos.getX(),
                        viewY - pos.getY(),
                        viewZ - pos.getZ(),
                        this.vulkanmodnext$firsts,
                        this.vulkanmodnext$counts);
                if (runs <= 0) {
                    continue;
                }
                GlStateManager.pushMatrix();
                this.preRenderChunk(renderchunk);
                renderchunk.multModelviewMatrix();
                vertexbuffer.bindBuffer();
                this.setupArrayPointers();
                GlFacingGroups.drawRuns(runs, this.vulkanmodnext$firsts, this.vulkanmodnext$counts);
                GlStateManager.popMatrix();
            } else {
                GlStateManager.pushMatrix();
                this.preRenderChunk(renderchunk);
                renderchunk.multModelviewMatrix();
                vertexbuffer.bindBuffer();
                this.setupArrayPointers();
                vertexbuffer.drawArrays(GL11.GL_QUADS);
                GlStateManager.popMatrix();
            }
        }

        OpenGlHelper.glBindBuffer(OpenGlHelper.GL_ARRAY_BUFFER, 0);
        GlStateManager.resetColor();
        chunks.clear();
        TerrainHooks.endVanillaLayer();
        ci.cancel();
    }

    @Inject(method = "renderChunkLayer", at = @At("RETURN"))
    private void vulkanmodnext$timeVanillaLayer(BlockRenderLayer layer, CallbackInfo ci) {
        TerrainHooks.endVanillaLayer();
    }

}
