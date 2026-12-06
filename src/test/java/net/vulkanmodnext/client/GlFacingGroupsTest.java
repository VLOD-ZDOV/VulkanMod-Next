package net.vulkanmodnext.client;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class GlFacingGroupsTest {

    private static ByteBuffer buildQuads(float[][][] quads) {
        ByteBuffer buf = ByteBuffer.allocateDirect(quads.length * GlFacingGroups.QUAD_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        for (int q = 0; q < quads.length; q++) {
            for (int v = 0; v < 4; v++) {
                float[] pos = quads[q][v];
                buf.putFloat(pos[0]);
                buf.putFloat(pos[1]);
                buf.putFloat(pos[2]);
                // Unique 16-byte payload per quad+vertex to verify exact byte preservation.
                buf.putInt(0xAA000000 | (q << 8) | v);
                buf.putFloat((q + 1) * 0.125f + v * 0.01f);
                buf.putFloat((q + 2) * 0.25f + v * 0.02f);
                buf.putShort((short) (q * 16 + v));
                buf.putShort((short) (v + 32));
            }
        }
        buf.flip();
        return buf;
    }

    private static float[][] quadFromOriginAndAxes(
            float ox, float oy, float oz,
            float ax, float ay, float az,
            float bx, float by, float bz) {
        return new float[][]{
                {ox, oy, oz},
                {ox + ax, oy + ay, oz + az},
                {ox + bx, oy + by, oz + bz},
                {ox + ax + bx, oy + ay + by, oz + az + bz}
        };
    }

    private static int quadTag(ByteBuffer buf, int quadIndex) {
        return buf.getInt(quadIndex * GlFacingGroups.QUAD_BYTES + 12);
    }

    @Test
    void sortsAllSevenGroupsPreservingBytes() {
        float[][] downLevel2 = quadFromOriginAndAxes(2, 2, 2, 1, 0, 0, 0, 0, 1);   // -Y @ level 2
        float[][] downOutside = quadFromOriginAndAxes(2, 18, 2, 1, 0, 0, 0, 0, 1); // -Y @ level 18
        float[][] negX = quadFromOriginAndAxes(4, 5, 4, 0, 0, 1, 0, 1, 0);         // -X
        float[][] negZ = quadFromOriginAndAxes(4, 5, 4, 0, 1, 0, 1, 0, 0);         // -Z
        float[][] posX = quadFromOriginAndAxes(4, 5, 4, 0, 1, 0, 0, 0, 1);         // +X
        float[][] posZ = quadFromOriginAndAxes(4, 5, 4, 1, 0, 0, 0, 1, 0);         // +Z
        float[][] middle = quadFromOriginAndAxes(4, 5, 4, 1, 0, 1, 0, 1, 0);       // crossed
        float[][] upOutside = quadFromOriginAndAxes(2, -1, 2, 0, 0, 1, 1, 0, 0);   // +Y @ level -1
        float[][] upLevel10 = quadFromOriginAndAxes(2, 10, 2, 0, 0, 1, 1, 0, 0);   // +Y @ level 10

        ByteBuffer src = buildQuads(new float[][][]{
                upLevel10, middle, posZ, negX, downOutside, posX, upOutside, negZ, downLevel2
        });
        int initialPos = src.position();
        int initialLimit = src.limit();

        GlFacingGroups.SortedResult sorted = GlFacingGroups.sortQuads(src);
        assertNotNull(sorted);
        assertEquals(initialPos, src.position());
        assertEquals(initialLimit, src.limit());
        assertEquals(9 * 4, sorted.groups.totalVertices());

        // Expected shelf order:
        // 2 (downLevel2: orig q=8), 16 (downOutside: q=4),
        // 17 (-X: q=3), 18 (-Z: q=7), 19 (+X: q=5), 20 (+Z: q=2),
        // 21 (middle: q=1), 22 (upOutside: q=6), 33 (upLevel10: q=0).
        int[] expectedOrigOrder = {8, 4, 3, 7, 5, 2, 1, 6, 0};
        for (int sortedQuad = 0; sortedQuad < expectedOrigOrder.length; sortedQuad++) {
            int expectedTag = 0xAA000000 | (expectedOrigOrder[sortedQuad] << 8);
            assertEquals(expectedTag, quadTag(sorted.buffer, sortedQuad));
            assertEquals(sorted.buffer.getFloat(sortedQuad * GlFacingGroups.QUAD_BYTES + 16),
                    (expectedOrigOrder[sortedQuad] + 1) * 0.125f);
        }
    }

    @Test
    void visibleRunsCullBackFacingShelves() {
        ByteBuffer src = buildQuads(new float[][][]{
                quadFromOriginAndAxes(2, 2, 2, 1, 0, 0, 0, 0, 1),   // q0: -Y @ level 2 (shelf 2)
                quadFromOriginAndAxes(4, 5, 4, 0, 0, 1, 0, 1, 0),   // q1: -X (shelf 17)
                quadFromOriginAndAxes(4, 5, 4, 0, 1, 0, 1, 0, 0),   // q2: -Z (shelf 18)
                quadFromOriginAndAxes(4, 5, 4, 0, 1, 0, 0, 0, 1),   // q3: +X (shelf 19)
                quadFromOriginAndAxes(4, 5, 4, 1, 0, 0, 0, 1, 0),   // q4: +Z (shelf 20)
                quadFromOriginAndAxes(4, 5, 4, 1, 0, 1, 0, 1, 0),   // q5: middle (shelf 21)
                quadFromOriginAndAxes(2, 10, 2, 0, 0, 1, 1, 0, 0)   // q6: +Y @ level 10 (shelf 33)
        });
        GlFacingGroups.SortedResult sorted = GlFacingGroups.sortQuads(src);
        assertNotNull(sorted);

        int[] firsts = new int[4];
        int[] counts = new int[4];

        // Camera above chunk at corner (+X >= 16, -Z <= 0):
        // level >= 16 -> skips -Y @ 2; keeps +Y @ 10.
        // camX >= 16 -> skips -X (shelf 17); camZ <= 0 -> skips +Z (shelf 20).
        // Adjacent? No (0 and 3 -> two holes!): keeps -Z (8..12), +X (12..16), middle + up (20..28).
        int runs = GlFacingGroups.visibleRuns(sorted.groups, 20.0, 20.0, -4.0, firsts, counts);
        assertEquals(2, runs);
        assertArrayEquals(new int[]{8, 20}, new int[]{firsts[0], firsts[1]});
        assertArrayEquals(new int[]{8, 8}, new int[]{counts[0], counts[1]});

        // Camera below chunk at (-X <= 0, -Z <= 0):
        // camY = -2 -> level = -2 -> skips +Y @ 10, keeps -Y @ 2.
        // camX <= 0 -> skips +X (19), camZ <= 0 -> skips +Z (20): single adjacent hole!
        runs = GlFacingGroups.visibleRuns(sorted.groups, -2.0, -2.0, -2.0, firsts, counts);
        assertEquals(2, runs);
        assertEquals(0, firsts[0]);
        assertEquals(12, counts[0]); // -Y(4) + -X(4) + -Z(4)
        assertEquals(20, firsts[1]);
        assertEquals(4, counts[1]);  // middle(4)
    }

    @Test
    void emptyChunkReturnsZeroRuns() {
        int[] starts = new int[GlFacingGroups.SHELVES + 1];
        GlFacingGroups.ChunkGroups empty = new GlFacingGroups.ChunkGroups(starts);
        int[] firsts = new int[4];
        int[] counts = new int[4];
        assertEquals(0, GlFacingGroups.visibleRuns(empty, 8.0, 8.0, 8.0, firsts, counts));
    }
}
