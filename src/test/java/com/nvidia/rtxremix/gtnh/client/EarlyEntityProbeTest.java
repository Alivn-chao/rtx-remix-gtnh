package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EarlyEntityProbeTest {
    @Test
    void followsShortestYawAcrossWrap() {
        assertEquals(180f, EarlyEntityProbe.yaw(179f, -179f, 0.5f));
        assertEquals(-180f, EarlyEntityProbe.yaw(-179f, 179f, 0.5f));
        assertEquals(-90f, EarlyEntityProbe.yaw(0f, 180f, 0.5f));
    }

    @Test
    void interpolatesBeforeApplyingChestEasing() {
        float open = -(float) Math.PI / 2;
        assertEquals(0f, EarlyEntityProbe.lidRotation(0, 1, 0), 1e-6f);
        assertEquals(open, EarlyEntityProbe.lidRotation(0, 1, 1));
        assertEquals(open * 0.875f, EarlyEntityProbe.lidRotation(0, 1, 0.5f), 1e-6f);
        assertEquals(open * 0.875f, EarlyEntityProbe.lidRotation(1, 0, 0.5f), 1e-6f);
    }
}
