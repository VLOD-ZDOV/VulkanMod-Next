package net.vulkanmodnext.client;

import net.minecraft.client.renderer.GlStateManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Sorts OpenGL fallback chunk geometry ({@code DefaultVertexFormats.BLOCK},
 * 28-byte vertices) into 39 facing-and-height shelves so back-facing ranges of
 * a section can be skipped before vertex shading via {@code glDrawArrays} /
 * {@code glMultiDrawArrays}.
 */
public final class GlFacingGroups {

    public static final int STRIDE_BYTES = 28;
    public static final int QUAD_BYTES = STRIDE_BYTES * 4;

    public static final int GROUP_DOWN = 0;
    public static final int GROUP_MIDDLE = 1;
    public static final int GROUP_UP = 2;
    public static final int GROUP_NEG_X = 3;
    public static final int GROUP_NEG_Z = 4;
    public static final int GROUP_POS_X = 5;
    public static final int GROUP_POS_Z = 6;

    public static final int DOWN_OUTSIDE = 16;
    public static final int SIDE_SHELF = 17;
    public static final int MIDDLE_SHELF = 21;
    public static final int UP_OUTSIDE = 22;
    public static final int UP_BASE = 23;
    public static final int SHELVES = 39;

    private static final int SIDE_NEG_X = 0;
    private static final int SIDE_NEG_Z = 1;
    private static final int SIDE_POS_X = 2;
    private static final int SIDE_POS_Z = 3;

    private static final ThreadLocal<int[]> SHELF_TALLY = ThreadLocal.withInitial(() -> new int[SHELVES]);
    private static final ThreadLocal<int[]> SHELF_CURSOR = ThreadLocal.withInitial(() -> new int[SHELVES]);
    private static final ThreadLocal<byte[]> QUAD_SHELF = new ThreadLocal<>();
    private static final ThreadLocal<ByteBuffer> SORT_BUFFER = new ThreadLocal<>();

    private static final FloatBuffer MODELVIEW_SCRATCH = BufferUtils.createFloatBuffer(16);
    private static final float[] MODELVIEW_ARRAY = new float[16];
    private static final IntBuffer MULTI_FIRSTS = BufferUtils.createIntBuffer(4);
    private static final IntBuffer MULTI_COUNTS = BufferUtils.createIntBuffer(4);
    private static Boolean multiDrawSupported;

    private GlFacingGroups() {
    }

    /** Vertex start offsets per shelf ({@code shelfStarts[39] == totalVertices}). */
    public static final class ChunkGroups {
        public final int[] shelfStarts;

        public ChunkGroups(int[] shelfStarts) {
            this.shelfStarts = shelfStarts;
        }

        public int totalVertices() {
            return this.shelfStarts[SHELVES];
        }
    }

    /** Reusable sorted buffer plus its shelf metadata. */
    public static final class SortedResult {
        public final ByteBuffer buffer;
        public final ChunkGroups groups;

        public SortedResult(ByteBuffer buffer, ChunkGroups groups) {
            this.buffer = buffer;
            this.groups = groups;
        }
    }

    /**
     * Copies {@code src} into a thread-local direct buffer sorted into the 39
     * facing/level shelves. Does not mutate {@code src}'s position or limit.
     *
     * @return sorted result, or {@code null} when empty or not quad-aligned
     */
    public static SortedResult sortQuads(ByteBuffer src) {
        if (src == null) {
            return null;
        }
        int basePos = src.position();
        int totalBytes = src.limit() - basePos;
        if (totalBytes < QUAD_BYTES || (totalBytes % QUAD_BYTES) != 0) {
            return null;
        }
        int quads = totalBytes / QUAD_BYTES;

        byte[] quadShelf = QUAD_SHELF.get();
        if (quadShelf == null || quadShelf.length < quads) {
            quadShelf = new byte[Math.max(quads, 1024)];
            QUAD_SHELF.set(quadShelf);
        }
        int[] tally = SHELF_TALLY.get();
        Arrays.fill(tally, 0);

        for (int q = 0; q < quads; q++) {
            int qb = basePos + q * QUAD_BYTES;
            int shelf = classifyShelf(src, qb);
            quadShelf[q] = (byte) shelf;
            tally[shelf]++;
        }

        int[] cursor = SHELF_CURSOR.get();
        int[] shelfStarts = new int[SHELVES + 1];
        int atQuads = 0;
        for (int s = 0; s < SHELVES; s++) {
            cursor[s] = atQuads;
            shelfStarts[s] = atQuads * 4;
            atQuads += tally[s];
        }
        shelfStarts[SHELVES] = atQuads * 4;

        ByteBuffer dst = SORT_BUFFER.get();
        if (dst == null || dst.capacity() < totalBytes) {
            dst = ByteBuffer.allocateDirect(Math.max(totalBytes, 64 * 1024));
            SORT_BUFFER.set(dst);
        }
        dst.order(src.order());
        dst.clear();
        dst.limit(totalBytes);

        // Bulk-copy each quad through reusable array or ByteBuffer put/get.
        ByteBuffer srcRead = src.duplicate();
        byte[] quadBytes = new byte[QUAD_BYTES];
        for (int q = 0; q < quads; q++) {
            int targetQuad = cursor[quadShelf[q] & 0xFF]++;
            srcRead.position(basePos + q * QUAD_BYTES);
            srcRead.get(quadBytes, 0, QUAD_BYTES);
            dst.position(targetQuad * QUAD_BYTES);
            dst.put(quadBytes, 0, QUAD_BYTES);
        }
        dst.position(0);
        dst.limit(totalBytes);
        return new SortedResult(dst, new ChunkGroups(shelfStarts));
    }

    static int classifyShelf(ByteBuffer buf, int qb) {
        int group = classifyFacing(buf, qb);
        if (group == GROUP_MIDDLE) {
            return MIDDLE_SHELF;
        }
        if (group == GROUP_DOWN || group == GROUP_UP) {
            int level = (int) Math.floor(buf.getFloat(qb + 4));
            boolean inside = level >= 0 && level < 16;
            return group == GROUP_DOWN
                    ? (inside ? level : DOWN_OUTSIDE)
                    : (inside ? UP_BASE + level : UP_OUTSIDE);
        }
        boolean alongX = group == GROUP_NEG_X || group == GROUP_POS_X;
        float on = buf.getFloat(qb + (alongX ? 0 : 8));
        return on >= 0.0f && on <= 16.0f
                ? SIDE_SHELF + (group - GROUP_NEG_X)
                : MIDDLE_SHELF;
    }

    static int classifyFacing(ByteBuffer buf, int qb) {
        float x0 = buf.getFloat(qb);
        float y0 = buf.getFloat(qb + 4);
        float z0 = buf.getFloat(qb + 8);
        float ax = buf.getFloat(qb + STRIDE_BYTES) - x0;
        float ay = buf.getFloat(qb + STRIDE_BYTES + 4) - y0;
        float az = buf.getFloat(qb + STRIDE_BYTES + 8) - z0;
        int v2 = qb + STRIDE_BYTES * 2;
        float bx = buf.getFloat(v2) - x0;
        float by = buf.getFloat(v2 + 4) - y0;
        float bz = buf.getFloat(v2 + 8) - z0;
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float square = nx * nx + ny * ny + nz * nz;
        if (square <= 1.0e-18f) {
            return GROUP_MIDDLE;
        }
        if (ny * ny / square >= 0.998f) {
            return ny > 0.0f ? GROUP_UP : GROUP_DOWN;
        }
        if (nx * nx / square >= 0.998f) {
            return nx > 0.0f ? GROUP_POS_X : GROUP_NEG_X;
        }
        if (nz * nz / square >= 0.998f) {
            return nz > 0.0f ? GROUP_POS_Z : GROUP_NEG_Z;
        }
        return GROUP_MIDDLE;
    }

    /**
     * Computes 0..3 contiguous {@code (firstVertex, vertexCount)} draw ranges
     * visible from {@code (camX, camY, camZ)} relative to the chunk origin.
     */
    public static int visibleRuns(
            ChunkGroups groups,
            double camX,
            double camY,
            double camZ,
            int[] outFirsts,
            int[] outCounts) {
        int[] starts = groups.shelfStarts;
        int level = (int) Math.floor(camY);
        int below = level < 0 ? 0 : Math.min(16, level);
        int above = level + 1 < 0 ? 0 : Math.min(16, level + 1);
        int begin = starts[below];
        int end = starts[UP_BASE + above];

        int first = camX >= 16.0 ? SIDE_NEG_X : camX <= 0.0 ? SIDE_POS_X : -1;
        int second = camZ >= 16.0 ? SIDE_NEG_Z : camZ <= 0.0 ? SIDE_POS_Z : -1;
        if (first > second) {
            int swap = first;
            first = second;
            second = swap;
        }

        int holeOneFrom = 0;
        int holeOneTo = 0;
        int holeTwoFrom = 0;
        int holeTwoTo = 0;
        if (first >= 0) {
            holeOneFrom = starts[SIDE_SHELF + first];
            holeOneTo = starts[SIDE_SHELF + (second == first + 1 ? second + 1 : first + 1)];
            if (second != first + 1) {
                holeTwoFrom = starts[SIDE_SHELF + second];
                holeTwoTo = starts[SIDE_SHELF + second + 1];
            }
        } else if (second >= 0) {
            holeOneFrom = starts[SIDE_SHELF + second];
            holeOneTo = starts[SIDE_SHELF + second + 1];
        }

        int runs = 0;
        int cursor = begin;
        if (holeOneTo > holeOneFrom) {
            if (holeOneFrom > cursor) {
                outFirsts[runs] = cursor;
                outCounts[runs++] = holeOneFrom - cursor;
            }
            cursor = holeOneTo;
        }
        if (holeTwoTo > holeTwoFrom) {
            if (holeTwoFrom > cursor) {
                outFirsts[runs] = cursor;
                outCounts[runs++] = holeTwoFrom - cursor;
            }
            cursor = holeTwoTo;
        }
        if (end > cursor) {
            outFirsts[runs] = cursor;
            outCounts[runs++] = end - cursor;
        }
        return runs;
    }

    /**
     * Reads camera eye offset relative to {@code ChunkRenderContainer}'s
     * {@code viewEntity} origin from the current {@code GL_MODELVIEW_MATRIX}.
     */
    public static void readCameraOffset(double[] outOffset) {
        MODELVIEW_SCRATCH.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MODELVIEW_SCRATCH);
        MODELVIEW_SCRATCH.get(MODELVIEW_ARRAY);
        MODELVIEW_SCRATCH.rewind();
        float[] m = MODELVIEW_ARRAY;
        outOffset[0] = -(m[0] * m[12] + m[1] * m[13] + m[2] * m[14]);
        outOffset[1] = -(m[4] * m[12] + m[5] * m[13] + m[6] * m[14]);
        outOffset[2] = -(m[8] * m[12] + m[9] * m[13] + m[10] * m[14]);
    }

    /** Submits {@code 1..3} quad ranges for the currently bound VBO. */
    public static void drawRuns(int runCount, int[] firsts, int[] counts) {
        if (runCount == 1) {
            GlStateManager.glDrawArrays(GL11.GL_QUADS, firsts[0], counts[0]);
            return;
        }
        if (hasMultiDraw()) {
            MULTI_FIRSTS.clear();
            MULTI_FIRSTS.put(firsts, 0, runCount);
            MULTI_FIRSTS.flip();
            MULTI_COUNTS.clear();
            MULTI_COUNTS.put(counts, 0, runCount);
            MULTI_COUNTS.flip();
            GL14.glMultiDrawArrays(GL11.GL_QUADS, MULTI_FIRSTS, MULTI_COUNTS);
            return;
        }
        for (int i = 0; i < runCount; i++) {
            GlStateManager.glDrawArrays(GL11.GL_QUADS, firsts[i], counts[i]);
        }
    }

    private static boolean hasMultiDraw() {
        if (multiDrawSupported == null) {
            multiDrawSupported = GLContext.getCapabilities().OpenGL14;
        }
        return multiDrawSupported;
    }
}
