package net.vulkanmodnext.client;

import net.minecraft.client.renderer.chunk.CompiledChunk;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.util.BlockRenderLayer;
import net.vulkanmodnext.VulkanBridge;
import net.vulkanmodnext.VulkanLoader;

import java.nio.ByteBuffer;

/**
 * Game-side receiver for the VertexBuffer mixin. Forwards VBO uploads across
 * the bridge so the Vulkan side keeps a VRAM mirror of all world geometry.
 * Called from the mixin very early — must never assume the bridge exists.
 */
public final class ChunkMirror {

    private ChunkMirror() {
    }

    public static void onBufferData(int slot, ByteBuffer data) {
        bumpSlotGeneration(slot);
        VulkanBridge bridge = TerrainHooks.liveBridge();
        if (bridge != null && bridge.isInitialized()) {
            // Passed straight through rather than duplicated. This runs for
            // every chunk the game uploads — a burst of them every time the
            // camera turns — and a defensive copy of the buffer object was an
            // allocation per upload. The mirror reads the address and the
            // remaining count and touches neither position nor limit, which
            // the bridge documents as a requirement, so the GL upload that
            // follows still sees exactly what it expects.
            bridge.mirrorChunkBuffer(slot, data);
        }
    }

    /**
     * Mirrors a chunk from the builder thread that produced it. Returns false
     * when the fast path was unavailable, which is not a failure: the render
     * thread then mirrors it the ordinary way when it uploads the GL buffer.
     */
    public static boolean onWorkerBuild(int slot, ByteBuffer data) {
        VulkanBridge bridge = TerrainHooks.liveBridge();
        if (bridge == null || !bridge.isInitialized()) {
            return false;
        }
        boolean staged = bridge.stageChunkBuffer(slot, data);
        if (staged) {
            bumpSlotGeneration(slot);
        }
        return staged;
    }

    /**
     * Hands over what a chunk layer is made of, before its geometry follows.
     *
     * Silently does nothing when the bridge is not up, which is the same answer
     * the geometry paths give: materials are an extra, and a chunk without them
     * draws exactly as terrain always has.
     */
    public static void onMaterials(int slot, int[] runs, int runCount) {
        VulkanBridge bridge = TerrainHooks.liveBridge();
        if (bridge != null && bridge.isInitialized()) {
            bridge.stageChunkMaterials(slot, runs, runCount);
        }
    }

    /** Which layer this slot is for; see {@link VulkanBridge#noteChunkLayer}. */
    public static void onLayer(int slot, boolean translucent) {
        VulkanBridge bridge = TerrainHooks.liveBridge();
        if (bridge != null && bridge.isInitialized()) {
            bridge.noteChunkLayer(slot, translucent);
        }
    }

    private static final class PendingEmpty {
        final RenderChunk chunk;
        final BlockRenderLayer layer;
        final int slot;
        final long expectedGen;

        PendingEmpty(RenderChunk chunk, BlockRenderLayer layer, int slot, long expectedGen) {
            this.chunk = chunk;
            this.layer = layer;
            this.slot = slot;
            this.expectedGen = expectedGen;
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer, Long> slotGenerations =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    private static final java.util.concurrent.ConcurrentLinkedQueue<PendingEmpty> pendingEmpty =
            new java.util.concurrent.ConcurrentLinkedQueue<PendingEmpty>();

    private static void bumpSlotGeneration(int slot) {
        if (slot != ChunkSlots.UNASSIGNED) {
            slotGenerations.merge(slot, 1L, Long::sum);
        }
    }

    /** Queues an emptied layer slot from any Chunk Batcher thread to be retired on the Client thread. */
    public static void scheduleEmptySlot(RenderChunk chunk, BlockRenderLayer layer, int slot) {
        if (chunk != null && layer != null && slot != ChunkSlots.UNASSIGNED) {
            Long gen = slotGenerations.get(slot);
            pendingEmpty.add(new PendingEmpty(chunk, layer, slot, gen != null ? gen : 0L));
        }
    }

    /** Drains emptied layer slots on the Client thread, skipping any slot reused by a newer upload. */
    public static void drainEmptySlots() {
        PendingEmpty entry;
        while ((entry = pendingEmpty.poll()) != null) {
            Long currentGen = slotGenerations.get(entry.slot);
            long cur = currentGen != null ? currentGen : 0L;
            if (cur != entry.expectedGen) {
                continue;
            }
            CompiledChunk compiled = entry.chunk.getCompiledChunk();
            if (compiled == null || compiled == CompiledChunk.DUMMY || !compiled.isLayerEmpty(entry.layer)) {
                continue;
            }
            onBufferDelete(entry.slot);
        }
    }

    public static void clearPendingEmpty() {
        pendingEmpty.clear();
    }

    public static void onBufferDelete(int slot) {
        VulkanBridge bridge = TerrainHooks.liveBridge();
        if (bridge != null && bridge.isInitialized()) {
            bridge.releaseChunkBuffer(slot);
        }
    }

}
