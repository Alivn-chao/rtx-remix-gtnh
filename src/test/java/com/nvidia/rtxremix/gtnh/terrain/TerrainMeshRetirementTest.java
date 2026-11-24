package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TerrainMeshRetirementTest {
    @Test
    void eachDetachedMeshWaitsForItsOwnNativeFrameBoundary() {
        var released = new ArrayList<Long>();
        var retirement = new TerrainMeshRetirement(released::add);
        retirement.retire(1, 1);
        retirement.releaseReady();
        assertTrue(retirement.needsFrame());
        assertTrue(released.isEmpty());

        retirement.framePresented();
        retirement.retire(2, 1);
        retirement.releaseReady();
        assertEquals(List.of(1L), released);
        retirement.framePresented();
        retirement.releaseReady();
        assertEquals(List.of(1L, 2L), released);
        assertFalse(retirement.needsFrame());
    }

    @Test
    void transitionDrainClearsBackpressureWithoutWaitingForAWorldDraw() {
        var released = new ArrayList<Long>();
        var retirement = new TerrainMeshRetirement(released::add);
        retirement.retire(1, 128L * 1024 * 1024);
        assertFalse(retirement.hasUploadBudget());
        retirement.releaseAll();
        assertEquals(List.of(1L), released);
        assertTrue(retirement.hasUploadBudget());
        assertEquals(0, retirement.size());
    }
}
