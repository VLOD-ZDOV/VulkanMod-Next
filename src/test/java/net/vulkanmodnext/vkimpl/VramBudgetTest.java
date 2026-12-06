package net.vulkanmodnext.vkimpl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Tests geometry budget sizing across zero, low, auto, and explicit VRAM caps. */
class VramBudgetTest {

    @Test
    void zeroVramFallsBackTo512MiB() {
        assertEquals(512L, VkChunkMirror.computeBudgetMiB(0L, 0L));
        assertEquals(128L, VkChunkMirror.computeInitialMiB(512L));
    }

    @Test
    void smallVramClampsTo256MiBFloor() {
        assertEquals(256L, VkChunkMirror.computeBudgetMiB(0L, 128L));
        assertEquals(256L, VkChunkMirror.computeBudgetMiB(0L, 512L));
        assertEquals(64L, VkChunkMirror.computeInitialMiB(256L));
    }

    @Test
    void midAndHighVramScaleToQuarterAndCapAt2GiB() {
        assertEquals(1024L, VkChunkMirror.computeBudgetMiB(0L, 4096L));
        assertEquals(256L, VkChunkMirror.computeInitialMiB(1024L));
        assertEquals(2048L, VkChunkMirror.computeBudgetMiB(0L, 16384L));
        assertEquals(512L, VkChunkMirror.computeInitialMiB(2048L));
    }

    @Test
    void explicitBudgetOverridesVramWith64MiBFloor() {
        assertEquals(256L, VkChunkMirror.computeBudgetMiB(256L, 16384L));
        assertEquals(1024L, VkChunkMirror.computeBudgetMiB(1024L, 0L));
        assertEquals(64L, VkChunkMirror.computeBudgetMiB(16L, 4096L));
        assertEquals(64L, VkChunkMirror.computeInitialMiB(64L));
    }
}
