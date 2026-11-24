package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TerrainCapturePressureTest {
    @Test
    void boundsTheQueueButLetsAnOversizedSectionProgressOnItsOwn() {
        var pressure = new TerrainCapturePressure();
        long overBudget = 100L * 1024 * 1024;
        assertTrue(pressure.fits(1, overBudget));
        assertFalse(pressure.fits(2, overBudget));
        assertFalse(pressure.fits(769, 0));
    }

    @Test
    void retriesLiveSectionsWhenTheQueueDrainsAndDiscardsOldBuilds() {
        var pressure = new TerrainCapturePressure();
        var active = new TerrainScene.Section(0, 0, 0, new Object(), () -> false);
        var disposed = new TerrainScene.Section(16, 0, 0, new Object(), () -> true);
        pressure.defer(active, 10);
        pressure.defer(disposed, 1);
        assertTrue(pressure.hasNewerBuild(active, 9));
        assertFalse(pressure.hasNewerBuild(active, 10));

        var rebuilt = new ArrayList<TerrainScene.Section>();
        pressure.drain(400, 0, true, rebuilt::add);
        assertEquals(1, pressure.size());
        pressure.drain(0, 0, false, rebuilt::add);
        assertTrue(rebuilt.isEmpty());
        pressure.drain(0, 0, true, rebuilt::add);
        assertEquals(List.of(active), rebuilt);
        assertEquals(0, pressure.size());
    }

    @Test
    void aNormalCaptureCancelsItsDeferredRebuildAndRetriesArePaced() {
        var pressure = new TerrainCapturePressure();
        for (int i = 0; i < 6; i++) {
            pressure.defer(new TerrainScene.Section(i * 16, 0, 0, new Object(), () -> false), 1);
        }
        pressure.accepted(new TerrainScene.Section(0, 0, 0, new Object(), () -> false).key());
        var rebuilt = new ArrayList<Integer>();
        pressure.drain(0, 0, true, section -> rebuilt.add(section.x()));
        assertEquals(List.of(16, 32, 48, 64), rebuilt);
        assertEquals(1, pressure.size());
        pressure.clear();
        assertEquals(0, pressure.size());
    }
}
