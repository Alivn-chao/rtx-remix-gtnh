package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

class TerrainSectionPreparerTest {
    @Test
    void onlyPublishesTheCurrentSnapshotAfterClearingAWorld() {
        try (var preparer = new TerrainSectionPreparer()) {
            var oldSurface = new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.CUTOUT, new byte[128]);
            var newSurface = new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.SOLID, new byte[128]);
            preparer.queue(1, 192, List.of(oldSurface));
            preparer.clear();
            assertFalse(preparer.isReady(1));

            preparer.queue(1, 192, List.of(newSurface));
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                while (!preparer.isReady(1) && !Thread.currentThread().isInterrupted()) {
                    LockSupport.parkNanos(1_000_000);
                }
            });
            assertEquals(TerrainScene.Layer.SOLID, preparer.take(1).get(0).layer());
            assertEquals(0, preparer.size());
        }
    }

    @Test
    void anOversizedJobCanDrainAloneAndReleasesItsBudgetOnCancellation() {
        long oversized = 64L * 1024 * 1024;
        try (var preparer = new TerrainSectionPreparer()) {
            assertTrue(preparer.canQueue(oversized));
            preparer.queue(1, oversized, List.of());
            assertFalse(preparer.canQueue(1));
            preparer.cancel(1);
            assertTrue(preparer.canQueue(1));
        }
    }
}
