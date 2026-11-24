package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainReloadBarrierTest {
    @Test
    void rejectsAHostReloadThatStartedBeforeTheAtlasChanged() {
        var barrier = new TerrainReloadBarrier();
        long old = barrier.beginHostReload();
        barrier.atlasChanged();
        barrier.endHostReload(old);
        assertTrue(barrier.pending());
        barrier.endHostReload(barrier.beginHostReload());
        assertFalse(barrier.pending());
    }

    @Test
    void coalescesStitchesAndKeepsASecondStitchPendingDuringARebuild() {
        var barrier = new TerrainReloadBarrier();
        barrier.atlasChanged();
        barrier.atlasChanged();
        long rebuilding = barrier.beginHostReload();
        barrier.atlasChanged();
        barrier.endHostReload(rebuilding);
        assertTrue(barrier.pending());
        barrier.endHostReload(barrier.beginHostReload());
        barrier.endHostReload(rebuilding);
        assertFalse(barrier.pending());
    }

    @Test
    void cancelAllowsLaterReloadsToUseFreshTickets() {
        var barrier = new TerrainReloadBarrier();
        barrier.atlasChanged();
        long old = barrier.beginHostReload();
        barrier.cancel();
        assertFalse(barrier.pending());
        barrier.atlasChanged();
        barrier.endHostReload(old);
        assertTrue(barrier.pending());
    }
}
