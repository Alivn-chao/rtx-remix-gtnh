package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static com.nvidia.rtxremix.gtnh.client.TerrainComposite.RasterAccess.*;
import static org.junit.jupiter.api.Assertions.*;

final class P0DHybridColorPolicyTest {
    @Test
    void handTileColorHonorsDefaultsAndAllSafetyGuards() {
        assertTrue(TerrainComposite.allowsHandTileColor(
                true, false, false, true, false, true, true, LIVE_COLOR_AND_DEPTH, false));
        assertTrue(TerrainComposite.allowsHandTileColor(
                true, false, false, true, false, true, true, WEATHER, true));

        assertFalse(TerrainComposite.allowsHandTileColor(
                false, false, false, true, false, true, true, LIVE_COLOR_AND_DEPTH, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, true, false, true, false, true, true, LIVE_COLOR_AND_DEPTH, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, true, true, false, true, true, LIVE_COLOR_AND_DEPTH, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, false, false, false, true, true, LIVE_COLOR_AND_DEPTH, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, false, true, true, true, true, LIVE_COLOR_AND_DEPTH, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, false, true, false, false, true, LIVE_COLOR_AND_DEPTH, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, false, true, false, true, false, LIVE_COLOR_AND_DEPTH, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, false, true, false, true, true, WEATHER, false));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, false, true, false, true, true, COPIES, true));
        assertFalse(TerrainComposite.allowsHandTileColor(
                true, false, false, true, false, true, true, LIVE_DEPTH, true));
    }

    @Test
    void colorReferenceValidationMatchesBoundUnitsAndRejectsUnsafeTargets() {
        assertTrue(DirectFrameProof.validColorReference(false, false, false, false, 0, 0, 0, 100, 10, false));

        assertTrue(DirectFrameProof.validColorReference(true, true, true, false, 1, 2, 15, 4, 16, true));
        assertTrue(DirectFrameProof.validColorReference(true, false, true, false, 1, 2, 15, 4, 16, true));
        assertTrue(DirectFrameProof.validColorReference(true, false, true, true, 1, 2, 15, 4, 16, true));
        assertTrue(DirectFrameProof.validColorReference(true, false, false, true, 1, 2, 13, 4, 16, true));
        assertTrue(DirectFrameProof.validColorReference(true, false, false, false, 1, 2, 10, 4, 16, true));

        assertFalse(DirectFrameProof.validColorReference(true, true, true, false, 1, 0, 15, 4, 16, true));
        assertFalse(DirectFrameProof.validColorReference(true, true, true, false, 1, 1, 15, 4, 16, true));
        assertFalse(DirectFrameProof.validColorReference(true, true, true, false, 1, 2, 15, 17, 16, true));
        assertFalse(DirectFrameProof.validColorReference(true, true, true, false, 1, 2, 15, 4, 16, false));
        assertFalse(DirectFrameProof.validColorReference(true, true, true, false, 1, 2, 10, 4, 16, true));
        assertFalse(DirectFrameProof.validColorReference(true, false, true, false, 1, 2, 13, 4, 16, true));
        assertFalse(DirectFrameProof.validColorReference(true, false, false, true, 1, 2, 10, 4, 16, true));
        assertFalse(DirectFrameProof.validColorReference(true, false, false, false, 1, 2, 13, 4, 16, true));
    }

    @Test
    void weatherOnlyBorrowsDepthWhenPreHandWorldSnapshotExists() {
        assertFalse(COPIES.canBorrowDepth(false));
        assertFalse(COPIES.canBorrowDepth(true));
        assertTrue(LIVE_DEPTH.canBorrowDepth(false));
        assertTrue(LIVE_COLOR_AND_DEPTH.canBorrowDepth(false));
        assertFalse(WEATHER.canBorrowDepth(false));
        assertTrue(WEATHER.canBorrowDepth(true));
    }

    @Test
    void groupCountHandlesPartialCornerTiles() {
        assertEquals(4, DirectFrameProof.groupCount(17, 17));
        assertEquals(9, DirectFrameProof.groupCount(33, 33));
        assertEquals(8, DirectFrameProof.groupCount(49, 17));
        assertEquals(21 * 9, DirectFrameProof.groupCount(321, 137));
    }
}
