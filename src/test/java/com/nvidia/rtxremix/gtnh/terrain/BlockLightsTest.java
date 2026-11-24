package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockLightsTest {
    @Test
    void emitterIdentityIsIndependentOfLightLevelAndTorchOrientation() {
        var wallTorch = new BlockLights.Source(16, 65, 0, 14, BlockLights.Emitter.TORCH, 1, false);
        var floorTorch = new BlockLights.Source(16, 65, 0, 11, BlockLights.Emitter.TORCH, 5, false);
        var lava = new BlockLights.Source(16, 65, 0, 15, BlockLights.Emitter.LAVA, 0, false);
        assertEquals(wallTorch.key(), floorTorch.key());
        assertNotEquals(wallTorch.key(), lava.key());
    }

    @Test
    void reservesNearbyLightsWithoutCrowdingOutTheDistantScene() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        for (int i = 0; i < 80; i++) candidates.add(light(i % 16, 64, i / 16, i));
        for (int column = 0; column < 50; column++) {
            for (int i = 0; i < 10; i++) candidates.add(light(96 + column * 32 + i, 64, 0, 900 + column * 100 + i));
        }
        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);

        assertEquals(256, selected.size());
        for (int i = 0; i < 64; i++) assertTrue(selected.contains(candidates.get(i).source()));
        for (int column = 0; column < 50; column++) {
            assertTrue(selected.contains(light(96 + column * 32, 64, 0, 0).source()));
            assertFalse(selected.contains(light(105 + column * 32, 64, 0, 0).source()));
        }
    }

    @Test
    void clearsUnloadedLightsEvenWhenNoLocalLightsRemain() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        var distant = light(-96, 64, 0, 9_216);
        var selected = new HashSet<BlockLights.Source>();
        candidates.add(distant);
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.contains(distant.source()));

        candidates.clear();
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.isEmpty());
    }

    private static BlockLights.Candidate light(int x, int y, int z, double distanceSquared) {
        return new BlockLights.Candidate(new BlockLights.Source(x, y, z, 14, BlockLights.Emitter.TORCH, 5, false),
                distanceSquared);
    }
}
