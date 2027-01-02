package net.vulkanmodnext.mixin;

import net.minecraft.client.renderer.chunk.CompiledChunk;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.client.renderer.vertex.VertexBuffer;
import net.minecraft.util.BlockRenderLayer;
import net.vulkanmodnext.client.ChunkMirror;
import net.vulkanmodnext.client.ChunkSlots;
import net.vulkanmodnext.client.CompiledArrivals;
import net.vulkanmodnext.client.TerrainHooks;
import net.vulkanmodnext.client.VertexBufferSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Notes a chunk that has just finished building, and retires empty layer slots
 * from the Vulkan chunk mirror so ray tracing never retains phantom broken blocks.
 */
@Mixin(RenderChunk.class)
public abstract class CompiledArrivalMixin {

    @Inject(method = "setCompiledChunk", at = @At("RETURN"))
    private void vulkanmodnext$noteArrival(CompiledChunk compiled, CallbackInfo ci) {
        if (compiled == null) {
            return;
        }
        RenderChunk self = (RenderChunk) (Object) this;
        if (self.getCompiledChunk() != compiled) {
            return;
        }
        if (compiled != CompiledChunk.DUMMY && TerrainHooks.isVulkanReady()) {
            for (BlockRenderLayer layer : BlockRenderLayer.values()) {
                if (compiled.isLayerEmpty(layer)) {
                    VertexBuffer vb = self.getVertexBufferByLayer(layer.ordinal());
                    if (vb instanceof VertexBufferSlot) {
                        int slot = ((VertexBufferSlot) vb).vulkanmodnext$slot();
                        if (slot != ChunkSlots.UNASSIGNED) {
                            ChunkMirror.scheduleEmptySlot(self, layer, slot);
                        }
                    }
                }
            }
        }
        if (!compiled.isEmpty() || !compiled.getTileEntities().isEmpty()) {
            CompiledArrivals.arrived(self);
        }
    }
}
