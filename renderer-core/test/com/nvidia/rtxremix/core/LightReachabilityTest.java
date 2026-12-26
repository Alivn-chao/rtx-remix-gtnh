package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.core.light.TerrainLightReach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LightReachabilityTest {
    @Test void unknownSeedMissingNeighborAndPendingUploadsFailOpen() {
        var reach = new LightReachability();
        assertFalse(reach.ensureReachabilityOnce(-1, 4, 3, false));
        var left = corridor(-16, false);
        reach.replace(null, left);
        assertFalse(reach.ensureReachabilityOnce(-1, 4, 3, false));
        assertTrue(reach.reachable(4, 4, 8));
        var right = corridor(0, false);
        reach.replace(null, right);
        assertTrue(reach.ensureReachabilityOnce(-1, 4, 3, false));
        assertTrue(reach.complete());
        assertTrue(reach.reachable(4, 4, 3));
        assertFalse(reach.reachable(4, 4, 8));
        assertFalse(reach.ensureReachabilityOnce(4, 4, 3, false));
        assertFalse(reach.ensureReachabilityOnce(4, 4, 3, true));
        assertFalse(reach.reachable(4, 4, 8));
        var door = corridor(0, true);
        reach.replace(right, door);
        assertTrue(reach.ensureReachabilityOnce(4, 4, 3, true));
        assertTrue(reach.reachable(4, 4, 8));
        reach.replace(door, right);
        assertTrue(reach.ensureReachabilityOnce(4, 4, 3, false));
        reach.replace(left, null);
        assertTrue(reach.ensureReachabilityOnce(4, 4, 3, false));
        assertFalse(reach.complete());
        assertTrue(reach.reachable(4, 4, 8));
    }

    @Test void unchangedOpacityReusesFloodAndOpeningOrMovingThroughPartitionReseeds() {
        var reach = new LightReachability();
        var left = corridor(-16, false);
        var right = corridor(0, false);
        reach.replace(null, left);
        reach.replace(null, right);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, false));
        assertFalse(reach.reachable(-5, 4, 8));
        reach.replace(right, corridor(0, false));
        assertFalse(reach.ensureReachabilityOnce(1, 4, 3, false));
        assertTrue(reach.ensureReachabilityOnce(1, 4, 8, false));
        assertFalse(reach.reachable(1, 4, 3));
        var open = corridor(0, true);
        reach.replace(right, open);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 8, false));
        assertTrue(reach.reachable(-5, 4, 3));
        reach.replace(open, right);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 8, false));
        assertFalse(reach.reachable(-5, 4, 3));
        assertTrue(reach.ensureReachabilityOnce(1, 4, 5, false));
        assertTrue(reach.reachable(-5, 4, 3));
        reach.clear();
        assertFalse(reach.ensureReachabilityOnce(1, 4, 8, false));
    }

    @Test void partiallyBuiltFloodNeverRejectsAndSubsequentFramesFinish() {
        var reach = new LightReachability();
        for (int y = 0; y < 64; y += 16) {
            var section = new LightReachability.Section(0, y, 0);
            for (int j = 0; j < 16; j++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                if (j + y == 0 || j + y == 62 || x == 0 || z == 0 || x == 15 || z == 15) {
                    section.markSolid(x, j, z);
                }
            }
            reach.replace(null, section);
        }
        assertFalse(reach.ensureReachabilityOnce(4, 1, 4, false));
        assertTrue(reach.reachable(4, 63, 4));
        assertTrue(reach.ensureReachabilityOnce(4, 1, 4, false));
        assertTrue(reach.reachable(4, 61, 4));
        assertFalse(reach.reachable(4, 63, 4));
    }

    @Test void powerThresholdScalesWithAreaAndPreviousSelection() {
        float threshold = TerrainLightReach.thresholdFor(128, 10);
        assertTrue(TerrainLightReach.shouldDraw(10, 127 * 127, threshold, false));
        assertFalse(TerrainLightReach.shouldDraw(10, 140 * 140, threshold, false));
        assertTrue(TerrainLightReach.shouldDraw(10, 140 * 140, threshold, true));
        assertFalse(TerrainLightReach.shouldDraw(10, 158 * 158, threshold, true));
        assertTrue(TerrainLightReach.shouldDraw(40, 245 * 245, threshold, false));
    }

    private static LightReachability.Section corridor(int x0, boolean open) {
        var s = new LightReachability.Section(x0, 0, 0);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            if (y != 4 || x + x0 == -16 || x + x0 == 15 || z == 0 || z == 15 || z == 5 && !open) {
                s.markSolid(x, y, z);
            }
        }
        return s;
    }
}
