package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class UnderwaterLookTest {
    @Test
    void rotatingPastPendingSectionsKeepsTheSameWaterOverlayOwner() {
        for (boolean complete : new boolean[] {true, false, true, false, true}) {
            assertTrue(UnderwaterLook.ownsOverlay(true, 7, 80, true, complete, !complete));
        }
    }

    @Test
    void missingOrUnrecognizedTerrainLeavesTheHostOverlayAlone() {
        assertFalse(UnderwaterLook.ownsOverlay(true, 7, 80, true, false, false));
        assertFalse(UnderwaterLook.ownsOverlay(true, 7, 0, true, false, true));
        assertFalse(UnderwaterLook.ownsOverlay(true, 0, 80, true, true, false));
        assertFalse(UnderwaterLook.ownsOverlay(true, 7, 80, false, false, true));
    }

    @Test
    void leavingWaterOrLosingTheMediumImmediatelyRestoresHostOwnership() {
        assertTrue(UnderwaterLook.ownsOverlay(true, 7, 80, true, false, true));
        assertFalse(UnderwaterLook.ownsOverlay(false, 7, 80, true, false, true));
        assertFalse(UnderwaterLook.ownsOverlay(false, 7, 80, true, true, false));
    }
}
