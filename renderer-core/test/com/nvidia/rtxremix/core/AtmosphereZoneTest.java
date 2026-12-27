/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class AtmosphereZoneTest {
    @Test
    void sphereAndBoxZonesEvaluateSmoothstepAndDimensionFilter() {
        var sphere = ZoneDefinition.parseArgs(
                new String[]{"reactor", "--center", "10", "64", "20", "--inner", "5", "--outer", "15",
                        "--dim", "0", "--channel", "reactor"},
                0, 0, 0, 0, 0);
        assertEquals("mc.zone.reactor", sphere.channel());
        assertEquals(1.0f, sphere.weight(0, 10, 64, 20), 1e-5f);
        assertEquals(1.0f, sphere.weight(0, 15, 64, 20), 1e-5f);
        assertEquals(0.5f, sphere.weight(0, 20, 64, 20), 1e-5f);
        assertEquals(0.0f, sphere.weight(0, 25, 64, 20), 1e-5f);
        assertEquals(0.0f, sphere.weight(-1, 10, 64, 20), 1e-5f);

        var box = ZoneDefinition.parseArgs(
                new String[]{"hall", "--box", "0", "60", "0", "10", "70", "10", "--fade", "10", "--dim", "any"},
                0, 0, 0, 0, 0);
        assertEquals("mc.zone.hall", box.channel());
        assertEquals(1.0f, box.weight(-1, 5, 65, 5), 1e-5f);
        assertEquals(0.5f, box.weight(-1, 15, 65, 5), 1e-5f);
        assertEquals(0.0f, box.weight(-1, 20, 65, 5), 1e-5f);

        // Reject invalid flag combinations.
        assertThrows(IllegalArgumentException.class, () -> ZoneDefinition.parseArgs(
                new String[]{"bad", "--box", "0", "0", "0", "5", "5", "5", "--inner", "3"},
                0, 0, 0, 0, 0));
    }

    @Test
    void registryMergesOverlappingChannelsAndRoundTripsPersistence(@TempDir Path tempDir) throws Exception {
        var reg = new ZoneRegistry();
        reg.define(ZoneDefinition.sphere("a", "mc.zone.reactor", 0, 0, 64, 0, 5, 15));
        reg.define(ZoneDefinition.sphere("b", "mc.zone.reactor", 0, 12, 64, 0, 4, 14));

        // Midpoint x=10: zone 'a' has weight 0.5, zone 'b' is inside inner radius (weight 1.0) -> max = 1.0.
        var weights = reg.channelWeights(0, 10, 64, 0);
        assertEquals(1.0f, weights.get("mc.zone.reactor"), 1e-5f);

        Path cfg = tempDir.resolve("zones.cfg");
        reg.saveToFile(cfg);

        var reloaded = new ZoneRegistry();
        assertEquals(2, reloaded.loadFromFile(cfg));
        assertEquals(1.0f, reloaded.channelWeights(0, 10, 64, 0).get("mc.zone.reactor"), 1e-5f);
        assertEquals(0.5f, reloaded.channelWeights(0, -10, 64, 0).get("mc.zone.reactor"), 1e-5f);
    }
}
