package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class AngelicaBackgroundTest {
    @Test
    void reducedDepthKeepsRasterBackgroundForBlockEntityBlending() {
        assertTrue(RemixSession.useSectionBackground(true, false, false, () -> true));
        assertFalse(RemixSession.useSectionBackground(true, false, false, () -> false));
    }

    @Test
    void otherPathsDoNotScanBlockEntityLists() {
        BooleanSupplier unexpected = () -> fail("unexpected block entity scan");
        assertFalse(RemixSession.useSectionBackground(true, false, true, unexpected));
        assertFalse(RemixSession.useSectionBackground(true, true, false, unexpected));
        assertFalse(RemixSession.useSectionBackground(false, false, false, unexpected));
    }
}
