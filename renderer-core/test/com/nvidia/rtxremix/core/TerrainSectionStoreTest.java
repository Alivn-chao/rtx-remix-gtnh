package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class TerrainSectionStoreTest {
    @Test
    void publishesUpdatesPrunesAndClearsAcrossRehashesAndBackwardShiftDeletions() {
        var retired = new ArrayList<String>();
        var cleared = new ArrayList<String>();
        var store = new TerrainSectionStore<String>(retired::add, ignored -> {}, cleared::add, (prev, next) -> {});
        var disposed = new AtomicBoolean[300];
        var sections = new TerrainSection[300];
        var owner = new Object();

        for (int i = 0; i < 300; i++) {
            disposed[i] = new AtomicBoolean(false);
            sections[i] = new TerrainSection((i % 20) * 16, ((i / 20) % 5) * 16, (i / 100) * 16,
                    owner, disposed[i]::get);
            String asset = "v1-" + i;
            store.publish(sections[i], 1, () -> asset);
        }
        assertEquals(300, store.size());

        // Update every 5th section in place.
        for (int i = 0; i < 300; i += 5) {
            String asset = "v2-" + i;
            store.publish(sections[i], 2, () -> asset);
        }
        assertEquals(300, store.size());
        assertEquals(60, retired.size());

        // Dispose 200 sections across hash chains and prune them.
        for (int i = 0; i < 300; i++) {
            if (i % 3 != 0) disposed[i].set(true);
        }
        store.pruneDisposed();
        assertEquals(100, store.size());
        assertEquals(260, retired.size());

        // Verify all 100 surviving entries are still reachable by key and in residents().
        var seen = new HashSet<String>();
        for (var resident : store.residents()) seen.add(resident.assets());
        assertEquals(100, seen.size());
        for (int i = 0; i < 300; i++) {
            var r = store.resident(sections[i].key());
            if (i % 3 == 0) {
                assertNotNull(r, "Missing surviving section " + i);
                String expected = (i % 5 == 0 ? "v2-" : "v1-") + i;
                assertEquals(expected, r.assets());
                assertTrue(seen.contains(expected));
            } else {
                assertNull(r, "Pruned section still present " + i);
            }
        }

        // Clear remaining host resources cleanly.
        store.clearHostResources();
        assertEquals(0, store.size());
        assertEquals(100, cleared.size());
    }

    @Test
    void pacedRetirementCannotRemoveAReplacementAtTheSameCoordinates() {
        var retired = new ArrayList<String>();
        var store = new TerrainSectionStore<String>(retired::add, ignored -> fail(), ignored -> {}, (a, b) -> {});
        var queue = new PacedUnloadQueue();
        var disposed = new AtomicBoolean();
        for (int x = 0; x < 3; x++) {
            var section = new TerrainSection(x * 16, 32, 0, new Object(), disposed::get);
            String asset = "old-" + x;
            store.publish(section, 100, () -> asset);
        }
        disposed.set(true);
        assertEquals(1, store.pruneDisposedPaced(queue, 1));
        assertEquals(2, queue.size());
        var replacement = new TerrainSection(16, 32, 0, new Object(), () -> false);
        store.publish(replacement, 1, () -> "new");
        store.pruneDisposedPaced(queue, 8);
        assertEquals(0, queue.size());
        assertEquals(1, store.size());
        assertSame(replacement, store.resident(replacement.key()).section());
        assertEquals("new", store.resident(replacement.key()).assets());
        assertEquals(3, retired.size());
        assertFalse(retired.contains("new"));
    }
}
