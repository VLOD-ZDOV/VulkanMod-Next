package net.vulkanmodnext.vkimpl;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateFlagsInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructurePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkSubmitInfo;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Acceleration structures over the terrain this renderer already owns.
 *
 * <h2>What this is for, and how it got here</h2>
 *
 * These are traced against every frame: the terrain shader asks them whether
 * anything stands between a surface and the sun, and since August whether
 * anything creature-shaped does.
 *
 * They were built before anything read them, and deliberately. The roadmap had
 * carried one sentence about ray tracing for weeks — that the structure has to
 * be rebuilt whenever a chunk is, and that rebuilding chunks is already the
 * largest cost in a moving frame — and it had never been a number. Writing the
 * shader first would have meant finding out afterwards whether the thing it
 * read could be maintained at all. So this built them, kept them, and reported
 * what they cost, and the answer decided that there was a shader worth
 * writing.
 *
 * <h2>How it maps onto what already exists</h2>
 *
 * It maps unusually well, which is the reason to try. Chunk geometry is already
 * one device-local buffer of quads with a shared triangle index buffer beside
 * it, and vertices are already chunk-local with the chunk's position supplied
 * separately — which is exactly the shape an acceleration structure wants: one
 * structure per chunk in its own coordinates, and one instance per chunk
 * carrying the translation. The position is the first twelve bytes of each
 * twenty-eight byte vertex, so no repacking is needed either.
 *
 * <h2>Bounded on purpose</h2>
 *
 * Only chunks near the camera get a structure, and only a few are built per
 * frame. Both limits exist because the alternative is unbounded: a world at
 * render distance sixty-four is tens of thousands of chunks, and a structure
 * for each would cost more memory than the geometry it describes. Anything a
 * traced ray is going to be believed about — a shadow, a contact reflection —
 * is near the camera anyway.
 */
final class VkRayTracing {

    private static final Logger LOGGER = LogManager.getLogger("VulkanModNext/RayTracing");

    /**
     * Creature geometry, which is captured whole and never packed.
     *
     * Chunk geometry may be either this or {@link VertexLayout#COMPACT_STRIDE},
     * and the two live in different buffers, so each structure is told which
     * of the two it is reading.
     */
    private static final int VERTEX_STRIDE = 28;

    /**
     * What one unit of a packed position is worth once the card has normalised
     * it.
     *
     * Acceleration structures take a short list of vertex formats and a signed
     * integer is not on it; the nearest that is, {@code R16G16B16A16_SNORM},
     * divides by 32 767 on the way in. The packed position counts 2048 units to
     * a block, so multiplying by this undoes both at once and lands on exactly
     * the number the vertex shader works out for itself — the structures and
     * the drawn world stay one calculation apart rather than two.
     */
    private static final float PACKED_TO_BLOCKS = 32767.0f / VertexLayout.POSITION_SCALE;

    private final VkContext ctx;

    private long commandPool;
    private VkCommandBuffer commandBuffer;
    private long fence;
    private boolean ready;
    private boolean broken;
    private boolean submitted;

    boolean isBroken() {
        return broken;
    }

    private long scratchBuffer;
    private long scratchMemory;
    private long scratchAddress;
    private long scratchCapacity;
    private long scratchAlignment = 256;

    private long instanceBuffer;
    private long instanceMemory;
    private long instanceMapped;
    private long instanceAddress;
    private int instanceCapacity;

    /**
     * One top-level structure per frame in flight, and the reason is a lost
     * device rather than tidiness.
     *
     * A shader traverses this while it shades, and shading a frame outlives the
     * command that started it by however many frames the renderer runs ahead.
     * One structure rebuilt every frame is therefore rewritten underneath the
     * frames still reading it, and a traversal walking a structure being
     * rewritten does not come back wrong — it does not come back. The card
     * gives up on switching away from it and the driver resets, which is what a
     * CTX SWITCH TIMEOUT is.
     *
     * Per slot, the write happens after the fence that says every frame which
     * used that slot has finished.
     */
    private long[] tlas;
    private long[] tlasBuffer;
    private long[] tlasMemory;
    private long[] tlasCapacity;
    // Per-slot instance metadata SSBO for the path tracer (32 bytes per TLAS instance).
    private long[] metaBuffer;
    private long[] metaMemory;
    private long[] metaMapped;
    private int[] metaCapacity;
    private int[] metaVersion;
    private int activeSlot;
    private int slotCount = 1;
    private boolean pathTracingActive;

    /**
     * Structures that are no longer wanted but may still be under a ray.
     *
     * Freed once every frame that could name them has finished. The same rule
     * the chunk mirror follows for its geometry buffers, and for the same
     * reason: a handle in a command buffer already submitted is a handle the
     * card will read.
     */
    private final java.util.ArrayList<Retired> retired = new java.util.ArrayList<Retired>();

    private static final class Retired {
        long structure;
        long buffer;
        long memory;
        long bytes;
        long frame;
    }

    /** One structure per mirror slot, keyed by it. */
    private final java.util.HashMap<Integer, Blas> structures = new java.util.HashMap<Integer, Blas>();
    private final java.util.ArrayList<Blas> live = new java.util.ArrayList<Blas>();

    // Everything below is measurement, kept because the cost of these
    // structures is the thing that decides whether tracing stays on.
    private int lastBuilt;
    private int lastInstances;
    private long lastBuildNanos;
    private long totalBuilt;
    private long structureBytes;

    private static final class Blas {
        int mirrorSlot = -1;
        long structure;
        long buffer;
        long memory;
        long address;
        long bytes;
        /** What it was built from; a change in any of these means it is stale. */
        long sourceOffset;
        int sourceSize;
        long sourceVersion;
        float x;
        float y;
        float z;
        /** The chunk's own world origin, so it can be placed again unseen. */
        double worldX;
        double worldY;
        double worldZ;
        long touchedFrame;
        long touchedNanos;
        /**
         * Whether the geometry this was built from is the packed sixteen-byte
         * vertex. Chunks follow whatever the layout settled on; creatures are
         * captured as the game draws them and are always the wide one.
         */
        boolean packed;
        /** See {@link #KIND_SOLID}: what a ray is allowed to see through. */
        int kind;
        double distSq;
        long pendingOffset;
        int pendingSize;
        long pendingVersion;
    }

    /**
     * What a structure is made of, as far as a shadow ray is concerned.
     *
     * A ray does not read textures, so without this every leaf quad stops a ray
     * as though it were stone — which is exactly what a canopy's shadow looked
     * like: a solid block of shade under a tree that is mostly holes. The kind
     * travels in the instance's custom index, twenty-four bits of which are
     * free, and the shader turns it into how likely the quad is to stop light.
     */
    static final int KIND_SOLID = 0;
    static final int KIND_FOLIAGE = 1;
    static final int KIND_CUTOUT = 2;
    static final int KIND_CREATURE = 3;
    static final int KIND_TRANSLUCENT = 4;

    private int solidCount;
    private int foliageEnd;
    private int cutoutEnd = Integer.MAX_VALUE;

    /**
     * Where each kind ends in the list handed to {@link #update}.
     *
     * The renderer builds that list by joining the layers in a fixed order, so
     * a position in it is the only thing that says what a chunk is made of —
     * there is no room for a tag beside it and no need for one.
     */
    void setKindBounds(int solidCount, int foliageEnd) {
        setKindBounds(solidCount, foliageEnd, Integer.MAX_VALUE);
    }

    void setKindBounds(int solidCount, int foliageEnd, int cutoutEnd) {
        this.solidCount = solidCount;
        this.foliageEnd = foliageEnd;
        this.cutoutEnd = cutoutEnd;
    }

    void setPathTracingActive(boolean active) {
        this.pathTracingActive = active;
    }

    long instanceMetaBuffer(int slot) {
        return metaBuffer == null || slot < 0 || slot >= metaBuffer.length ? 0L : metaBuffer[slot];
    }

    long instanceMetaCapacityBytes(int slot) {
        return metaCapacity == null || slot < 0 || slot >= metaCapacity.length ? 0L : (long) metaCapacity[slot] * 32L;
    }

    int instanceMetaVersion(int slot) {
        return metaVersion == null || slot < 0 || slot >= metaVersion.length ? 0 : metaVersion[slot];
    }

    int lastInstanceCount() {
        return lastInstances;
    }

    VkRayTracing(VkContext ctx) {
        this.ctx = ctx;
    }

    private VkDevice device() {
        return ctx.getDevice();
    }

    /** The structure the shaders of one frame slot trace against, or 0. */
    long topLevel(int slot) {
        return tlas == null || slot < 0 || slot >= tlas.length ? 0 : tlas[slot];
    }

    boolean isUsable() {
        return !broken && ctx.isRayTracingEnabled();
    }

    /**
     * Brings this frame's structures up to date and submits the builds.
     *
     * Called once a frame with the same chunk list the opaque layer draws, so
     * the set of structures follows what is actually on screen rather than a
     * second notion of visibility maintained here.
     */
    void update(int[] chunks, int chunkCount, VkChunkMirror mirror, long frameIndex,
                int slot, int slots, double viewX, double viewY, double viewZ) {
        if (!isUsable()) {
            return;
        }
        this.activeSlot = slot;
        this.slotCount = Math.max(1, slots);
        try {
            ensureResources();
            waitForPreviousBuild();
            // Safe here and nowhere earlier: the submission that named these
            // has just been waited on.
            releaseRetiredScratch();
            releaseRetired(frameIndex);
            buildFrame(chunks, chunkCount, mirror, frameIndex, viewX, viewY, viewZ);
        } catch (Throwable t) {
            broken = true;
            // Told to the context as well, because what asks "is this session
            // tracing" asks it there.
            ctx.noteRayTracingBroken();
            LOGGER.error("Acceleration structures failed and are now off for this session; "
                    + "nothing else in the renderer depends on them", t);
        }
    }

    /** The frame the current batch of builds belongs to, for retiring. */
    private long buildFrameIndex;

    /**
     * The two per-frame lists this used to allocate afresh every frame.
     *
     * At a long render distance the chunk array alone was tens of kilobytes a
     * frame, several hundred times a second, and none of it outlives the method
     * that fills it. Fields instead, on the same reasoning as the renderer's own
     * lookup scratch: {@code update} is called from the render thread and from
     * nowhere else, so there is one caller and no need for a lock.
     *
     * Entries past this frame's count are left where they are rather than
     * cleared. They are read only below {@code chunkCount}, and clearing them
     * would be the per-frame work this is removing.
     */
    private VkChunkMirror.Entry[] entryScratch = new VkChunkMirror.Entry[0];
    private final java.util.ArrayList<Blas> buildScratch = new java.util.ArrayList<Blas>();
    private final java.util.ArrayList<Blas> staleScratch = new java.util.ArrayList<Blas>();
    private static final double NEAR_PRIORITY_DIST_SQ = 32.0 * 32.0;
    private static final java.util.Comparator<Blas> STALE_PRIORITY = (a, b) -> {
        boolean aNearMod = a.structure != 0 && a.distSq <= NEAR_PRIORITY_DIST_SQ;
        boolean bNearMod = b.structure != 0 && b.distSq <= NEAR_PRIORITY_DIST_SQ;
        if (aNearMod != bNearMod) {
            return aNearMod ? -1 : 1;
        }
        return Double.compare(a.distSq, b.distSq);
    };

    private void buildFrame(int[] chunks, int chunkCount, VkChunkMirror mirror, long frameIndex,
                            double viewX, double viewY, double viewZ) {
        buildFrameIndex = frameIndex;
        int radius = effectiveRadiusBlocks();
        int budget = buildsPerFrame();
        int maxStructures = maxStructures();

        if (entryScratch.length < chunkCount) {
            entryScratch = new VkChunkMirror.Entry[Integer.highestOneBit(chunkCount) * 2];
        }
        VkChunkMirror.Entry[] entries = entryScratch;
        mirror.findAll(chunks, chunkCount, entries);

        live.clear();
        java.util.ArrayList<Blas> toBuild = buildScratch;
        toBuild.clear();
        staleScratch.clear();
        long geometryAddress = bufferAddress(mirror.geometryBuffer());
        if (geometryAddress == 0) {
            return;
        }
        long materialAddress = mirror.materialBuffer() != 0 ? bufferAddress(mirror.materialBuffer()) : 0L;
        long geometryEnd = mirror.geometryCapacity();

        long nowNanos = System.nanoTime();
        double maxDistSq = (double) radius * radius;
        for (int c = 0; c < chunkCount; c++) {
            VkChunkMirror.Entry entry = entries[c];
            int chunkStride = VertexLayout.stride();
            if (entry == null || entry.size < chunkStride || entry.size % chunkStride != 0) {
                continue;
            }
            // Inside the buffer, or not built at all. A draw past the end is
            // caught by robust buffer access; a structure build is not, it
            // reads what is there and faults the card. The mirror's own
            // allocator has been seen with its mark past the buffer at least
            // once, cause still unknown, so this is the line that keeps that
            // from becoming a device loss — and says so the first time.
            if (entry.offset < 0 || entry.offset + entry.size > geometryEnd) {
                if (!outOfBoundsWarned) {
                    outOfBoundsWarned = true;
                    LOGGER.error("A chunk's geometry lies outside the geometry buffer "
                            + "(offset {}, size {}, buffer {}); not building its structure",
                            entry.offset, entry.size, geometryEnd);
                }
                continue;
            }
            double dx = chunks[c * 4 + 1] - viewX;
            double dy = chunks[c * 4 + 2] - viewY;
            double dz = chunks[c * 4 + 3] - viewZ;
            double distSq = sectionDistSq(dx, dy, dz);
            if (distSq > maxDistSq) {
                continue;
            }
            int slot = chunks[c * 4];
            Blas blas = structures.get(slot);
            if (blas == null) {
                blas = new Blas();
                blas.mirrorSlot = slot;
                structures.put(slot, blas);
            } else if (blas.touchedFrame == frameIndex) {
                continue;
            }
            blas.x = (float) dx;
            blas.y = (float) dy;
            blas.z = (float) dz;
            blas.distSq = distSq;
            blas.worldX = chunks[c * 4 + 1];
            blas.worldY = chunks[c * 4 + 2];
            blas.worldZ = chunks[c * 4 + 3];
            blas.touchedFrame = frameIndex;
            blas.touchedNanos = nowNanos;
            blas.packed = VertexLayout.isCompact();
            blas.kind = c < solidCount ? KIND_SOLID
                    : (c < foliageEnd ? KIND_FOLIAGE
                    : (c < cutoutEnd ? KIND_CUTOUT : KIND_TRANSLUCENT));
            // The version and not just the place and the length. Break one
            // block and a chunk usually keeps its length, and the allocator
            // usually hands back the range it just freed — so the two look
            // identical while the geometry is not, and the structure went on
            // describing a wall that was no longer there.
            boolean stale = blas.structure == 0
                    || blas.sourceOffset != entry.offset
                    || blas.sourceSize != entry.size
                    || blas.sourceVersion != entry.version;
            if (stale) {
                blas.pendingOffset = entry.offset;
                blas.pendingSize = entry.size;
                blas.pendingVersion = entry.version;
                staleScratch.add(blas);
            } else if (live.size() < maxStructures) {
                live.add(blas);
            }
        }

        if (!staleScratch.isEmpty()) {
            if (staleScratch.size() > 1) {
                staleScratch.sort(STALE_PRIORITY);
            }
            int buildLimit = Math.min(budget, Math.max(0, maxStructures - live.size()));
            for (int i = 0; i < staleScratch.size() && i < buildLimit; i++) {
                Blas blas = staleScratch.get(i);
                blas.sourceOffset = blas.pendingOffset;
                blas.sourceSize = blas.pendingSize;
                blas.sourceVersion = blas.pendingVersion;
                toBuild.add(blas);
                live.add(blas);
            }
        }

        // Keep behind-the-camera structures for shadow/GI stability, but verify
        // against the chunk mirror every frame so broken or reloaded chunks
        // disappear immediately instead of leaving phantom blocks behind.
        int minChunkBytes = VertexLayout.stride();
        java.util.Iterator<java.util.Map.Entry<Integer, Blas>> behindIt = structures.entrySet().iterator();
        while (behindIt.hasNext()) {
            Blas blas = behindIt.next().getValue();
            if (blas.touchedFrame == frameIndex) {
                continue;
            }
            VkChunkMirror.Entry cur = blas.mirrorSlot >= 0 ? mirror.find(blas.mirrorSlot) : null;
            boolean validInMirror = cur != null
                    && cur.size >= minChunkBytes
                    && cur.offset == blas.sourceOffset
                    && cur.size == blas.sourceSize
                    && cur.version == blas.sourceVersion;
            if (!validInMirror) {
                retire(blas, frameIndex);
                behindIt.remove();
                continue;
            }
            if (blas.structure == 0 || live.size() >= maxStructures) {
                continue;
            }
            double dx = blas.worldX - viewX;
            double dy = blas.worldY - viewY;
            double dz = blas.worldZ - viewZ;
            if (sectionDistSq(dx, dy, dz) > (double) radius * radius) {
                continue;
            }
            blas.x = (float) dx;
            blas.y = (float) dy;
            blas.z = (float) dz;
            // Empty layers are retired immediately via CompiledArrivalMixin -> ChunkMirror.onBufferDelete,
            // so any BLAS that is still valid in the mirror and within radius is real geometry behind the camera.
            blas.touchedNanos = nowNanos;
            live.add(blas);
        }

        dropUntouched(frameIndex, nowNanos);

        // The creatures, if there are any and there is room for one more.
        //
        // Always stale, because a walking animal is different geometry every
        // frame — there is nothing to compare against and no point looking.
        // Counted outside the per-frame build budget: that budget exists to
        // spread the cost of a filling world over several frames, and a shadow
        // that appears on the third frame after the mob does would be worse
        // than none.
        boolean creatures = creatureVertices >= 4 && creatureAddress != 0
                && live.size() < maxStructures;
        // Recorded, because what takes vanilla's round shadow away has to ask
        // whether anything replaced it. Three ways to end up here with nothing
        // in the structure: no creature drawn by us this frame, a run of
        // vertices that turned out not to be contiguous, and a full structure
        // budget. In all three the mob would otherwise stand on nothing at all.
        creaturesInStructure = creatures;
        Blas creatureBlas = creatures ? creatureRing[(int) (frameIndex & (CREATURE_RING_SIZE - 1))] : null;
        if (creatures) {
            creatureBlas.x = creatureShiftX;
            creatureBlas.y = creatureShiftY;
            creatureBlas.z = creatureShiftZ;
            creatureBlas.touchedFrame = frameIndex;
            // Opaque, and deliberately: a skin is opaque wherever it is drawn
            // at all, and letting a ray through it at random would give a mob
            // a shadow full of holes.
            creatureBlas.kind = KIND_CREATURE;
            creatureBlas.sourceOffset = creatureOffset;
            creatureBlas.sourceSize = creatureVertices * VERTEX_STRIDE;
            creatureBlas.packed = false;
            live.add(creatureBlas);
        }

        long start = System.nanoTime();
        try (MemoryStack stack = stackPush()) {
            beginCommands(stack);
            for (Blas blas : toBuild) {
                buildOne(stack, blas, geometryAddress, false);
            }
            if (creatures) {
                buildOne(stack, creatureBlas, creatureAddress, true);
            }
            int instances = writeInstances(stack, geometryAddress, materialAddress);
            // Rebuilt even when empty once this slot has a structure: left
            // alone, it would go on naming bottom-level structures that are
            // retired and then freed while the shader still traces through it.
            if (instances > 0 || topLevel(activeSlot) != 0) {
                buildTopLevel(stack, instances);
            }
            lastInstances = instances;
            endAndSubmit(stack);
        }
        lastBuilt = toBuild.size();
        totalBuilt += lastBuilt;
        lastBuildNanos = System.nanoTime() - start;
    }

    /**
     * Frees structures for chunks that were not in this frame's list.
     *
     * The mirror reuses a slot as soon as a chunk is gone, so a structure kept
     * for a slot that moved on describes geometry that is no longer there —
     * which is worse than not having it, because a ray would hit it.
     */
    private void dropUntouched(long frameIndex, long nowNanos) {
        java.util.Iterator<java.util.Map.Entry<Integer, Blas>> it = structures.entrySet().iterator();
        while (it.hasNext()) {
            Blas blas = it.next().getValue();
            // Keep behind-the-camera structures for 15 real seconds (not a fixed frame count,
            // which was only 0.3s at 1000 FPS!) so cave/crater walls behind the player never
            // vanish and let sunlight leak through.
            if (nowNanos - blas.touchedNanos < KEEP_NANOS) {
                continue;
            }
            retire(blas, frameIndex);
            it.remove();
        }
    }

    private static final long KEEP_NANOS = 15_000_000_000L;

    /** Squared distance from camera (0,0,0) to the nearest point of a 16x16x16 section AABB. */
    private static double sectionDistSq(double dx, double dy, double dz) {
        double cx = dx > 0.0 ? dx : (dx + 16.0 < 0.0 ? dx + 16.0 : 0.0);
        double cy = dy > 0.0 ? dy : (dy + 16.0 < 0.0 ? dy + 16.0 : 0.0);
        double cz = dz > 0.0 ? dz : (dz + 16.0 < 0.0 ? dz + 16.0 : 0.0);
        return cx * cx + cy * cy + cz * cz;
    }

    private void buildOne(MemoryStack stack, Blas blas, long geometryAddress, boolean reuseCapacity) {
        int stride = blas.kind == KIND_CREATURE ? VERTEX_STRIDE
                : (blas.packed ? VertexLayout.COMPACT_STRIDE : VertexLayout.SOURCE_STRIDE);
        int vertexCount = blas.sourceSize / stride;
        int triangles = vertexCount / 4 * 2;
        if (triangles <= 0) {
            return;
        }

        VkAccelerationStructureGeometryKHR.Buffer geometry =
                VkAccelerationStructureGeometryKHR.calloc(1, stack);
        geometry.get(0)
                .sType(KHRAccelerationStructure.VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_GEOMETRY_KHR)
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                // Opaque only where it is true. Marking a leaf quad opaque
                // tells the driver it may stop a ray without asking anybody,
                // and then no amount of work in the shader can put the holes
                // back — the ray never comes back to be asked.
                .flags(blas.kind == KIND_SOLID || blas.kind == KIND_CREATURE
                        ? KHRAccelerationStructure.VK_GEOMETRY_OPAQUE_BIT_KHR : 0);
        geometry.get(0).geometry().triangles()
                .sType(KHRAccelerationStructure
                        .VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_GEOMETRY_TRIANGLES_DATA_KHR)
                // Packed positions come in as normalised shorts, which is a
                // format acceleration structures accept; the scale that undoes
                // the normalising rides in the instance transform.
                .vertexFormat(blas.packed
                        ? VK_FORMAT_R16G16B16A16_SNORM : VK_FORMAT_R32G32B32_SFLOAT)
                // Offset into the shared buffer rather than a firstVertex on
                // the build range: the address can carry it, and then the
                // indices are read exactly as the draw path reads them.
                .vertexData(it -> it.deviceAddress(geometryAddress + blas.sourceOffset))
                .vertexStride(stride)
                .maxVertex(vertexCount - 1)
                .indexType(VK_INDEX_TYPE_UINT32)
                .indexData(it -> it.deviceAddress(indexAddress()));

        VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo =
                VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);
        buildInfo.get(0)
                .sType(KHRAccelerationStructure
                        .VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_BUILD_GEOMETRY_INFO_KHR)
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(1)
                .pGeometries(geometry);

        VkAccelerationStructureBuildSizesInfoKHR sizes =
                VkAccelerationStructureBuildSizesInfoKHR.calloc(stack)
                        .sType(KHRAccelerationStructure
                                .VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_BUILD_SIZES_INFO_KHR);
        KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(device(),
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
                buildInfo.get(0), stack.ints(triangles), sizes);

        // Chunk BLASes always build into a fresh handle and retire the previous
        // one. Creature BLASes cycle through a 4-frame ring and rebuild in place
        // when capacity suffices, avoiding per-frame vkAllocateMemory churn.
        if (!reuseCapacity || blas.structure == 0 || blas.bytes < sizes.accelerationStructureSize()) {
            retire(blas, buildFrameIndex);
            long allocSize = reuseCapacity
                    ? ((sizes.accelerationStructureSize() + (sizes.accelerationStructureSize() >> 1) + 255L) & ~255L)
                    : sizes.accelerationStructureSize();
            createBlas(stack, blas, allocSize);
        }
        ensureScratch(sizes.buildScratchSize());

        buildInfo.get(0)
                .dstAccelerationStructure(blas.structure)
                .scratchData(it -> it.deviceAddress(scratchAddress));

        VkAccelerationStructureBuildRangeInfoKHR.Buffer range =
                VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);
        range.get(0).primitiveCount(triangles).primitiveOffset(0).firstVertex(0).transformOffset(0);
        PointerBuffer ranges = stack.mallocPointer(1);
        ranges.put(0, range.address());

        KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(commandBuffer, buildInfo, ranges);
        // One scratch buffer serves every build in the batch, so each one has
        // to finish before the next begins. Serialising them is slower than
        // giving each its own scratch and costs nothing worth having here:
        // what is being measured is whether the builds are affordable at all,
        // and a batch that is affordable serialised is affordable either way.
        scratchBarrier();
    }

    private void scratchBarrier() {
        try (MemoryStack stack = stackPush()) {
            VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
            barrier.get(0)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                    .srcAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
                    .dstAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR
                            | KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR);
            vkCmdPipelineBarrier(commandBuffer,
                    KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                    KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                    0, barrier, null, null);
        }
    }

    /**
     * Writes one instance per live structure: which structure, and where it is.
     *
     * The transform is the chunk's position relative to the camera, the same
     * number the vertex shader adds to every vertex — so the structures and the
     * drawn world agree by construction rather than by two calculations that
     * have to be kept the same.
     */
    private int writeInstances(MemoryStack stack, long geometryAddress, long materialAddress) {
        int count = live.size();
        if (count == 0) {
            return 0;
        }
        ensureInstanceCapacity(count);
        ensureMetaCapacity(activeSlot, count);
        long at = instanceMapped;
        long metaAt = metaMapped[activeSlot];
        for (Blas blas : live) {
            if (blas.structure == 0 || blas.address == 0) {
                continue;
            }
            // A row-major 3x4: a scale down the diagonal and the chunk origin
            // in the last column. For wide geometry the scale is one and the
            // column is the origin, which is what it always was. For packed
            // geometry the same matrix does the unpacking: the diagonal turns a
            // normalised short back into blocks, and the column carries the
            // half-section the packing counts from as well as the origin.
            float scale = blas.packed ? PACKED_TO_BLOCKS : 1.0f;
            float shift = blas.packed ? VertexLayout.POSITION_ORIGIN : 0.0f;
            MemoryUtil.memPutFloat(at, scale);
            MemoryUtil.memPutFloat(at + 4, 0.0f);
            MemoryUtil.memPutFloat(at + 8, 0.0f);
            MemoryUtil.memPutFloat(at + 12, blas.x + shift);
            MemoryUtil.memPutFloat(at + 16, 0.0f);
            MemoryUtil.memPutFloat(at + 20, scale);
            MemoryUtil.memPutFloat(at + 24, 0.0f);
            MemoryUtil.memPutFloat(at + 28, blas.y + shift);
            MemoryUtil.memPutFloat(at + 32, 0.0f);
            MemoryUtil.memPutFloat(at + 36, 0.0f);
            MemoryUtil.memPutFloat(at + 40, scale);
            MemoryUtil.memPutFloat(at + 44, blas.z + shift);
            // instanceCustomIndex 24 bits, mask 8 bits.
            // Bit 0 (0x01): solid and foliage terrain
            // Bit 1 (0x02): cutout plants (grass/flowers/torches)
            // Bit 2 (0x04): translucent (water/ice/stained glass)
            // Bit 3 (0x08): creatures (separate from terrain so held/entity lights never self-shadow on the carrier)
            int mask = blas.kind == KIND_CUTOUT ? 0x02
                    : (blas.kind == KIND_TRANSLUCENT ? 0x04
                    : (blas.kind == KIND_CREATURE ? 0x08 : 0x01));
            MemoryUtil.memPutInt(at + 48, (mask << 24) | (blas.kind & 0xFFFFFF));
            // shaderBindingTableRecordOffset 24 bits, flags 8 bits.
            MemoryUtil.memPutInt(at + 52, 0);
            MemoryUtil.memPutLong(at + 56, blas.address);
            at += 64;

            // Instance metadata entry for path tracer (32 bytes, std430):
            //  0..7:  vertexAddr (BDA)
            //  8..15: materialAddr (BDA, or 0 for creatures / no materials)
            // 16..27: origin xyz (camera-relative chunk origin)
            // 28..31: flags (bits 0..3 kind, bit 4 packed, bits 8..31 vertexCount)
            int stride = blas.kind == KIND_CREATURE ? VERTEX_STRIDE
                    : (blas.packed ? VertexLayout.COMPACT_STRIDE : VertexLayout.SOURCE_STRIDE);
            int vertexCount = blas.sourceSize / stride;
            long vAddr = (blas.kind == KIND_CREATURE ? creatureAddress : geometryAddress) + blas.sourceOffset;
            long mAddr = (blas.kind != KIND_CREATURE && materialAddress != 0L)
                    ? materialAddress + (blas.sourceOffset / stride) : 0L;
            MemoryUtil.memPutLong(metaAt, vAddr);
            MemoryUtil.memPutLong(metaAt + 8, mAddr);
            MemoryUtil.memPutFloat(metaAt + 16, blas.x);
            MemoryUtil.memPutFloat(metaAt + 20, blas.y);
            MemoryUtil.memPutFloat(metaAt + 24, blas.z);
            boolean wide32 = !blas.packed && blas.kind != KIND_CREATURE && VertexLayout.SOURCE_STRIDE == 32;
            int metaFlags = (blas.kind & 0xF) | (blas.packed ? 0x10 : 0) | (wide32 ? 0x20 : 0)
                    | ((vertexCount & 0xFFFFFF) << 8);
            MemoryUtil.memPutInt(metaAt + 28, metaFlags);
            metaAt += 32;
        }
        return (int) ((at - instanceMapped) / 64);
    }

    private void buildTopLevel(MemoryStack stack, int instances) {
        VkAccelerationStructureGeometryKHR.Buffer geometry =
                VkAccelerationStructureGeometryKHR.calloc(1, stack);
        geometry.get(0)
                .sType(KHRAccelerationStructure.VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_GEOMETRY_KHR)
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_INSTANCES_KHR);
        geometry.get(0).geometry().instances()
                .sType(KHRAccelerationStructure
                        .VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_GEOMETRY_INSTANCES_DATA_KHR)
                .arrayOfPointers(false)
                .data(it -> it.deviceAddress(instanceAddress));

        VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo =
                VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);
        buildInfo.get(0)
                .sType(KHRAccelerationStructure
                        .VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_BUILD_GEOMETRY_INFO_KHR)
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
                .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(1)
                .pGeometries(geometry);

        VkAccelerationStructureBuildSizesInfoKHR sizes =
                VkAccelerationStructureBuildSizesInfoKHR.calloc(stack)
                        .sType(KHRAccelerationStructure
                                .VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_BUILD_SIZES_INFO_KHR);
        KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(device(),
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
                buildInfo.get(0), stack.ints(instances), sizes);

        ensureTopLevelSlots();
        int slot = activeSlot;
        long required = sizes.accelerationStructureSize();
        if (tlas[slot] == 0 || tlasCapacity[slot] < required) {
            retireTopLevel(slot);
            // Over-allocate (min 1 MiB, 2x growth, 256-byte aligned) so turning the camera
            // does not reallocate TLAS and stall the device with vkDeviceWaitIdle.
            long allocSize = Math.max(1024L * 1024L, ((required * 2L) + 255L) & ~255L);
            long[] out = new long[3];
            createStructure(stack, allocSize,
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR, out);
            tlas[slot] = out[0];
            tlasBuffer[slot] = out[1];
            tlasMemory[slot] = out[2];
            tlasCapacity[slot] = allocSize;
        }
        ensureScratch(sizes.buildScratchSize());

        buildInfo.get(0)
                .dstAccelerationStructure(tlas[slot])
                .scratchData(it -> it.deviceAddress(scratchAddress));

        VkAccelerationStructureBuildRangeInfoKHR.Buffer range =
                VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);
        range.get(0).primitiveCount(instances).primitiveOffset(0).firstVertex(0).transformOffset(0);
        PointerBuffer ranges = stack.mallocPointer(1);
        ranges.put(0, range.address());
        KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(commandBuffer, buildInfo, ranges);
    }

    // ------------------------------------------------------------------
    // Resources
    // ------------------------------------------------------------------

    private void ensureResources() {
        if (ready) {
            return;
        }
        try (MemoryStack stack = stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(ctx.getGraphicsQueueFamily());
            LongBuffer pPool = stack.mallocLong(1);
            check(vkCreateCommandPool(device(), poolInfo, null, pPool), "vkCreateCommandPool(rt)");
            commandPool = pPool.get(0);

            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            PointerBuffer pCmd = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device(), allocInfo, pCmd), "vkAllocateCommandBuffers(rt)");
            commandBuffer = new VkCommandBuffer(pCmd.get(0), device());

            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            LongBuffer pFence = stack.mallocLong(1);
            check(vkCreateFence(device(), fenceInfo, null, pFence), "vkCreateFence(rt)");
            fence = pFence.get(0);

            VkPhysicalDeviceAccelerationStructurePropertiesKHR asProps =
                    VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack)
                            .sType(KHRAccelerationStructure
                                    .VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ACCELERATION_STRUCTURE_PROPERTIES_KHR);
            VkPhysicalDeviceProperties2 props2 = VkPhysicalDeviceProperties2.calloc(stack)
                    .sType(org.lwjgl.vulkan.VK11.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2)
                    .pNext(asProps.address());
            org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2(ctx.getPhysicalDevice(), props2);
            scratchAlignment = Math.max(256L, asProps.minAccelerationStructureScratchOffsetAlignment());
        }
        ready = true;
        LOGGER.info("Acceleration structures ready, scratch alignment {}", scratchAlignment);
    }

    private void waitForPreviousBuild() {
        if (!submitted) {
            return;
        }
        // Timed, because it is the only view this class has of what the builds
        // cost the card. Everything else here is the processor writing
        // commands; the work itself happens after the submit, and if it were
        // expensive this is where it would show — the frame after.
        long start = System.nanoTime();
        check(vkWaitForFences(device(), fence, true, 5_000_000_000L), "vkWaitForFences(rt)");
        lastWaitNanos = System.nanoTime() - start;
        check(vkResetFences(device(), fence), "vkResetFences(rt)");
        submitted = false;
    }

    private long lastWaitNanos;

    private void beginCommands(MemoryStack stack) {
        vkResetCommandBuffer(commandBuffer, 0);
        VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
        check(vkBeginCommandBuffer(commandBuffer, begin), "vkBeginCommandBuffer(rt)");
    }

    private void endAndSubmit(MemoryStack stack) {
        // The finished structures, made visible to everything that comes after
        // on this queue.
        //
        // Submission order alone does not give this. Work from separate
        // submissions to one queue may overlap, so without a barrier the
        // terrain pass can begin tracing a structure whose build has not
        // finished — and a traversal of a half-built structure is the failure
        // that does not come back at all.
        VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                .srcAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
                .dstAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
        vkCmdPipelineBarrier(commandBuffer,
                KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                0, barrier, null, null);
        check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer(rt)");
        VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .pCommandBuffers(stack.pointers(commandBuffer));
        check(vkQueueSubmit(ctx.getGraphicsQueue(), submit, fence), "vkQueueSubmit(rt)");
        submitted = true;
    }

    private void createBlas(MemoryStack stack, Blas blas, long size) {
        long[] out = new long[3];
        createStructure(stack, size,
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, out);
        blas.structure = out[0];
        blas.buffer = out[1];
        blas.memory = out[2];
        blas.bytes = size;
        structureBytes += size;
        VkAccelerationStructureDeviceAddressInfoKHR info =
                VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack)
                        .sType(KHRAccelerationStructure
                                .VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_DEVICE_ADDRESS_INFO_KHR)
                        .accelerationStructure(blas.structure);
        blas.address = KHRAccelerationStructure
                .vkGetAccelerationStructureDeviceAddressKHR(device(), info);
    }

    /** Backing buffer plus the structure that lives in it. */
    private void createStructure(MemoryStack stack, long size, int type, long[] out) {
        long[] buffer = new long[2];
        createBuffer(stack, size,
                KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
                        | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, buffer);
        VkAccelerationStructureCreateInfoKHR info = VkAccelerationStructureCreateInfoKHR.calloc(stack)
                .sType(KHRAccelerationStructure.VK_STRUCTURE_TYPE_ACCELERATION_STRUCTURE_CREATE_INFO_KHR)
                .buffer(buffer[0])
                .offset(0)
                .size(size)
                .type(type);
        LongBuffer pStructure = stack.mallocLong(1);
        check(KHRAccelerationStructure.vkCreateAccelerationStructureKHR(device(), info, null, pStructure),
                "vkCreateAccelerationStructureKHR");
        out[0] = pStructure.get(0);
        out[1] = buffer[0];
        out[2] = buffer[1];
    }

    /**
     * Scratch buffers replaced while a command buffer was still being recorded.
     *
     * This is what took the device down, three times, over two days. Builds are
     * recorded one after another into one command buffer, and each names the
     * scratch address it will write to. A later chunk in the same batch can be
     * bigger than an earlier one — which is ordinary while chunks are flooding
     * in — and growing the buffer used to free the old one on the spot. The
     * commands already recorded went on naming it, and a build writes to
     * scratch: a write to freed memory, which is exactly what the fault said.
     *
     * Intermittent for the same reason it was hard to see: it needs a bigger
     * chunk to arrive later in a batch than an earlier one, so it happens while
     * the world is filling in and never while standing still.
     *
     * The buffer is kept until the submission that names it has finished, which
     * is the wait at the top of the next update. Nothing is freed early and
     * nothing leaks.
     */
    private final java.util.List<long[]> retiredScratch = new java.util.ArrayList<long[]>();

    private void releaseRetiredScratch() {
        for (int i = 0; i < retiredScratch.size(); i++) {
            long[] pair = retiredScratch.get(i);
            vkDestroyBuffer(device(), pair[0], null);
            vkFreeMemory(device(), pair[1], null);
        }
        retiredScratch.clear();
    }

    private void ensureScratch(long size) {
        long want = size + scratchAlignment;
        if (scratchBuffer != 0 && scratchCapacity >= want) {
            return;
        }
        if (scratchBuffer != 0) {
            // Not destroyed: commands already recorded in this batch write here.
            retiredScratch.add(new long[]{scratchBuffer, scratchMemory});
            scratchBuffer = 0;
            scratchMemory = 0;
            scratchCapacity = 0;
            scratchAddress = 0;
        }
        try (MemoryStack stack = stackPush()) {
            long[] buffer = new long[2];
            createBuffer(stack, want,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                    VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, buffer);
            scratchBuffer = buffer[0];
            scratchMemory = buffer[1];
            scratchCapacity = want;
            long base = bufferAddress(scratchBuffer);
            // Rounded up rather than assumed: the alignment a driver demands of
            // scratch is its own number, and a buffer's address only happens to
            // satisfy it.
            scratchAddress = (base + scratchAlignment - 1) / scratchAlignment * scratchAlignment;
        }
    }

    private void ensureMetaCapacity(int slot, int count) {
        if (metaBuffer == null || metaBuffer.length < slotCount) {
            metaBuffer = metaBuffer == null ? new long[slotCount] : java.util.Arrays.copyOf(metaBuffer, slotCount);
            metaMemory = metaMemory == null ? new long[slotCount] : java.util.Arrays.copyOf(metaMemory, slotCount);
            metaMapped = metaMapped == null ? new long[slotCount] : java.util.Arrays.copyOf(metaMapped, slotCount);
            metaCapacity = metaCapacity == null ? new int[slotCount] : java.util.Arrays.copyOf(metaCapacity, slotCount);
            metaVersion = metaVersion == null ? new int[slotCount] : java.util.Arrays.copyOf(metaVersion, slotCount);
        }
        if (metaBuffer[slot] != 0 && metaCapacity[slot] >= count) {
            return;
        }
        if (metaBuffer[slot] != 0) {
            vkUnmapMemory(device(), metaMemory[slot]);
            vkDestroyBuffer(device(), metaBuffer[slot], null);
            vkFreeMemory(device(), metaMemory[slot], null);
            metaBuffer[slot] = 0;
            metaMemory[slot] = 0;
            metaMapped[slot] = 0;
            metaCapacity[slot] = 0;
        }
        int want = Math.max(256, Integer.highestOneBit(count) * 2);
        try (MemoryStack stack = stackPush()) {
            long[] buffer = new long[2];
            createBuffer(stack, (long) want * 32L,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, buffer);
            metaBuffer[slot] = buffer[0];
            metaMemory[slot] = buffer[1];
            metaCapacity[slot] = want;
            metaVersion[slot]++;
            PointerBuffer ppData = stack.mallocPointer(1);
            check(vkMapMemory(device(), metaMemory[slot], 0, (long) want * 32L, 0, ppData),
                    "vkMapMemory(rt meta)");
            metaMapped[slot] = ppData.get(0);
        }
    }

    private void destroyMeta() {
        if (metaBuffer == null) {
            return;
        }
        for (int i = 0; i < metaBuffer.length; i++) {
            if (metaBuffer[i] == 0) {
                continue;
            }
            vkUnmapMemory(device(), metaMemory[i]);
            vkDestroyBuffer(device(), metaBuffer[i], null);
            vkFreeMemory(device(), metaMemory[i], null);
            metaBuffer[i] = 0;
            metaMemory[i] = 0;
            metaMapped[i] = 0;
            metaCapacity[i] = 0;
        }
    }

    private void ensureInstanceCapacity(int count) {
        if (instanceBuffer != 0 && instanceCapacity >= count) {
            return;
        }
        destroyInstances();
        int want = Math.max(256, Integer.highestOneBit(count) * 2);
        try (MemoryStack stack = stackPush()) {
            long[] buffer = new long[2];
            createBuffer(stack, (long) want * 64,
                    KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR
                            | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, buffer);
            instanceBuffer = buffer[0];
            instanceMemory = buffer[1];
            instanceCapacity = want;
            PointerBuffer ppData = stack.mallocPointer(1);
            check(vkMapMemory(device(), instanceMemory, 0, (long) want * 64, 0, ppData),
                    "vkMapMemory(rt instances)");
            instanceMapped = ppData.get(0);
            instanceAddress = bufferAddress(instanceBuffer);
        }
    }

    private void createBuffer(MemoryStack stack, long size, int usage, int properties, long[] out) {
        VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                .size(size)
                .usage(usage)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
        LongBuffer pBuffer = stack.mallocLong(1);
        check(vkCreateBuffer(device(), info, null, pBuffer), "vkCreateBuffer(rt)");
        long buffer = pBuffer.get(0);
        VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
        vkGetBufferMemoryRequirements(device(), buffer, req);
        VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                .allocationSize(req.size())
                .memoryTypeIndex(memoryType(stack, req.memoryTypeBits(), properties))
                .pNext(VkMemoryAllocateFlagsInfo.calloc(stack)
                        .sType(org.lwjgl.vulkan.VK11.VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_FLAGS_INFO)
                        .flags(VK12.VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT)
                        .address());
        LongBuffer pMemory = stack.mallocLong(1);
        check(vkAllocateMemory(device(), alloc, null, pMemory), "vkAllocateMemory(rt)");
        check(vkBindBufferMemory(device(), buffer, pMemory.get(0), 0), "vkBindBufferMemory(rt)");
        out[0] = buffer;
        out[1] = pMemory.get(0);
    }

    private int memoryType(MemoryStack stack, int typeBits, int properties) {
        VkPhysicalDeviceMemoryProperties memProps = VkPhysicalDeviceMemoryProperties.malloc(stack);
        vkGetPhysicalDeviceMemoryProperties(ctx.getPhysicalDevice(), memProps);
        for (int i = 0; i < memProps.memoryTypeCount(); i++) {
            if ((typeBits & (1 << i)) != 0
                    && (memProps.memoryTypes(i).propertyFlags() & properties) == properties) {
                return i;
            }
        }
        if ((properties & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) != 0) {
            int fallback = properties & ~VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
            for (int i = 0; i < memProps.memoryTypeCount(); i++) {
                if ((typeBits & (1 << i)) != 0
                        && (memProps.memoryTypes(i).propertyFlags() & fallback) == fallback) {
                    return i;
                }
            }
        }
        throw new IllegalStateException("No memory type for ray tracing buffer");
    }

    private long bufferAddress(long buffer) {
        if (buffer == 0) {
            return 0;
        }
        try (MemoryStack stack = stackPush()) {
            VkBufferDeviceAddressInfo info = VkBufferDeviceAddressInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_BUFFER_DEVICE_ADDRESS_INFO)
                    .buffer(buffer);
            return VK12.vkGetBufferDeviceAddress(device(), info);
        }
    }

    /**
     * The creatures of the frame, as one structure over one run of vertices.
     *
     * A mob is animated, so this is rebuilt every frame — and that is the whole
     * cost, because it is one build for every creature on screen rather than
     * one each. The geometry is already there: the same twenty-eight bytes a
     * vertex the sprite pass draws from, positions first, in world axes
     * relative to the camera, which is the space the chunk structures are in
     * too. So the instance needs no transform of its own.
     *
     * What this buys is the shadow. Vanilla draws a round blur under every
     * creature because it has no shadows at all; with the creature in the
     * structure the sun casts a real one, shaped like the animal, from the same
     * ray the terrain already uses. Nothing in the shader changes.
     */
    private static final int CREATURE_RING_SIZE = 4;
    private long creatureAddress;
    private long creatureOffset;
    private int creatureVertices;
    private volatile boolean creaturesInStructure;
    private final Blas[] creatureRing = new Blas[CREATURE_RING_SIZE];
    {
        for (int i = 0; i < CREATURE_RING_SIZE; i++) {
            creatureRing[i] = new Blas();
        }
    }

    /** Whether this frame's build actually put the creatures in a structure. */
    boolean creaturesInStructure() {
        return creaturesInStructure;
    }

    private float creatureShiftX;
    private float creatureShiftY;
    private float creatureShiftZ;

    /** From where the creatures were drawn to where the view is now. */
    void setCreatureShift(float x, float y, float z) {
        creatureShiftX = x;
        creatureShiftY = y;
        creatureShiftZ = z;
    }

    void setCreatureGeometry(long buffer, long byteOffset, int vertexCount) {
        this.creatureAddress = buffer == 0 ? 0L : bufferAddress(buffer);
        this.creatureOffset = byteOffset;
        this.creatureVertices = this.creatureAddress == 0 ? 0 : vertexCount;
    }

    private long indexBufferAddress;

    /** Supplied by the terrain renderer, which owns the shared quad indices. */
    void setIndexBuffer(long buffer) {
        this.indexBufferAddress = bufferAddress(buffer);
    }

    private long indexAddress() {
        return indexBufferAddress;
    }

    // ------------------------------------------------------------------
    // Reporting and teardown
    // ------------------------------------------------------------------

    void appendDiagnostics(StringBuilder sb) {
        sb.append("  ray tracing: ").append(ctx.rayTracingStatus());
        if (broken) {
            sb.append(", FAILED and disabled");
        }
        if (ctx.isRayTracingEnabled()) {
            sb.append("; ").append(structures.size()).append(" chunk structures (")
                    .append(structureBytes / (1024 * 1024)).append(" MiB), ")
                    .append(lastInstances).append(" in the scene, ")
                    .append(lastBuilt).append(" rebuilt last frame of ").append(totalBuilt)
                    .append(" total, ")
                    .append(String.format("%.2f", lastBuildNanos / 1e6)).append(" ms to record, ")
                    .append(String.format("%.2f", lastWaitNanos / 1e6))
                    .append(" ms waiting for the card to finish the last batch");
            // Named separately from the chunks, because it answers a different
            // question: whether creatures are in the structure at all. A
            // shadow that is missing under a cow and a structure that was never
            // built look identical from outside, and this is the line that
            // tells them apart.
            sb.append("; creatures ")
                    .append(creatureVertices > 0
                            ? creatureVertices / 4 + " quads in one structure"
                            : "not in the structure");
        }
        sb.append('\n');
    }

    int effectiveRadiusBlocks() {
        return radiusBlocks();
    }

    static int radiusBlocks() {
        return intProperty("vulkanmodnext.rayTracingRadius", 96);
    }

    private int buildsPerFrame() {
        int base = intProperty("vulkanmodnext.rayTracingBuilds", 32);
        return pathTracingActive ? Math.max(base, 512) : base;
    }

    private int maxStructures() {
        int base = intProperty("vulkanmodnext.rayTracingChunks", 2048);
        return pathTracingActive ? Math.max(base, 4096) : base;
    }

    private static int intProperty(String name, int fallback) {
        try {
            return Integer.parseInt(System.getProperty(name, Integer.toString(fallback)));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private void destroyBlas(Blas blas) {
        if (blas.structure == 0) {
            return;
        }
        KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device(), blas.structure, null);
        vkDestroyBuffer(device(), blas.buffer, null);
        vkFreeMemory(device(), blas.memory, null);
        structureBytes -= blas.bytes;
        blas.structure = 0;
        blas.buffer = 0;
        blas.memory = 0;
        blas.address = 0;
        blas.bytes = 0;
        blas.sourceSize = 0;
    }

    private void ensureTopLevelSlots() {
        if (tlas != null && tlas.length >= slotCount) {
            return;
        }
        // Grown rather than replaced: the structures already in the old
        // arrays are still live, and dropping them would leak them.
        if (tlas == null) {
            tlas = new long[slotCount];
            tlasBuffer = new long[slotCount];
            tlasMemory = new long[slotCount];
            tlasCapacity = new long[slotCount];
            return;
        }
        tlas = java.util.Arrays.copyOf(tlas, slotCount);
        tlasBuffer = java.util.Arrays.copyOf(tlasBuffer, slotCount);
        tlasMemory = java.util.Arrays.copyOf(tlasMemory, slotCount);
        tlasCapacity = java.util.Arrays.copyOf(tlasCapacity, slotCount);
    }

    private void retireTopLevel(int slot) {
        if (tlas[slot] == 0) {
            return;
        }
        Retired entry = new Retired();
        entry.structure = tlas[slot];
        entry.buffer = tlasBuffer[slot];
        entry.memory = tlasMemory[slot];
        entry.frame = buildFrameIndex;
        retired.add(entry);
        tlas[slot] = 0;
        tlasBuffer[slot] = 0;
        tlasMemory[slot] = 0;
        tlasCapacity[slot] = 0;
    }

    private void retire(Blas blas, long frameIndex) {
        if (blas.structure == 0) {
            return;
        }
        Retired entry = new Retired();
        entry.structure = blas.structure;
        entry.buffer = blas.buffer;
        entry.memory = blas.memory;
        entry.bytes = blas.bytes;
        entry.frame = frameIndex;
        retired.add(entry);
        // sourceOffset/Size/Version are left alone: buildOne retires the old
        // structure after they were set for the new build, and clearing the
        // size here made every chunk look stale again the following frame.
        // A zero structure already marks a Blas as needing a build.
        blas.structure = 0;
        blas.buffer = 0;
        blas.memory = 0;
        blas.address = 0;
        blas.bytes = 0;
    }

    /**
     * Frees what no frame can still be reading.
     *
     * The margin is the number of frames the renderer runs ahead plus two: one
     * because a frame is submitted before the next begins, one because this
     * class submits its own work on a queue of its own reckoning. Cheap
     * insurance against the only failure mode here that is fatal rather than
     * visible.
     */
    private void releaseRetired(long frameIndex) {
        if (retired.isEmpty()) {
            return;
        }
        long safe = frameIndex - (slotCount + 2);
        java.util.Iterator<Retired> it = retired.iterator();
        while (it.hasNext()) {
            Retired entry = it.next();
            if (entry.frame > safe) {
                continue;
            }
            KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device(), entry.structure, null);
            vkDestroyBuffer(device(), entry.buffer, null);
            vkFreeMemory(device(), entry.memory, null);
            structureBytes -= entry.bytes;
            it.remove();
        }
    }

    private void destroyTopLevel() {
        if (tlas == null) {
            return;
        }
        for (int slot = 0; slot < tlas.length; slot++) {
            if (tlas[slot] == 0) {
                continue;
            }
            KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device(), tlas[slot], null);
            vkDestroyBuffer(device(), tlasBuffer[slot], null);
            vkFreeMemory(device(), tlasMemory[slot], null);
            tlas[slot] = 0;
        }
    }

    private void destroyScratch() {
        if (scratchBuffer == 0) {
            return;
        }
        vkDestroyBuffer(device(), scratchBuffer, null);
        vkFreeMemory(device(), scratchMemory, null);
        scratchBuffer = 0;
        scratchMemory = 0;
        scratchCapacity = 0;
        scratchAddress = 0;
    }

    private void destroyInstances() {
        if (instanceBuffer == 0) {
            return;
        }
        vkUnmapMemory(device(), instanceMemory);
        vkDestroyBuffer(device(), instanceBuffer, null);
        vkFreeMemory(device(), instanceMemory, null);
        instanceBuffer = 0;
        instanceMemory = 0;
        instanceMapped = 0;
        instanceCapacity = 0;
        instanceAddress = 0;
    }

    /** Said once, because it repeats every frame for as long as the entry stays. */
    private boolean outOfBoundsWarned;

    void clearWorld() {
        if (!ready) {
            return;
        }
        waitForPreviousBuild();
        for (Blas blas : structures.values()) {
            destroyBlas(blas);
        }
        structures.clear();
        for (int i = 0; i < CREATURE_RING_SIZE; i++) {
            destroyBlas(creatureRing[i]);
        }
        releaseRetiredScratch();
        releaseRetired(Long.MAX_VALUE);
        live.clear();
        destroyTopLevel();
        creaturesInStructure = false;
        creatureVertices = 0;
        lastInstances = 0;
        lastBuilt = 0;
    }

    void destroy() {
        if (!ready) {
            return;
        }
        if (!VkTerrainRenderer.cardStoppedAnswering) {
            vkDeviceWaitIdle(device());
        }
        for (Blas blas : structures.values()) {
            destroyBlas(blas);
        }
        structures.clear();
        for (int i = 0; i < CREATURE_RING_SIZE; i++) {
            destroyBlas(creatureRing[i]);
        }
        // The device is idle here, so nothing can still be reading these.
        for (Retired entry : retired) {
            KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device(), entry.structure, null);
            vkDestroyBuffer(device(), entry.buffer, null);
            vkFreeMemory(device(), entry.memory, null);
        }
        retired.clear();
        live.clear();
        destroyTopLevel();
        releaseRetiredScratch();
        destroyScratch();
        destroyInstances();
        destroyMeta();
        vkDestroyFence(device(), fence, null);
        vkDestroyCommandPool(device(), commandPool, null);
        ready = false;
        submitted = false;
    }

    private static void check(int result, String call) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(call + " failed with VkResult " + result);
        }
    }
}
