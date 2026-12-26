package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static com.nvidia.rtxremix.gtnh.client.BlockEntityCandidates.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class TileBackgroundTest {
    @Test void opaqueModelsCanSkipTheBackgroundButNotStaging() {
        var entries = new BlockEntityCandidates<String>();
        var models = List.of("lid", "base");
        entries.collect(models.iterator(), 0, tile -> OPAQUE_MODEL);
        assertTrue(entries.complete());
        assertFalse(entries.needsBackground());
        assertFalse(entries.machines());
        assertEquals(2, entries.opaqueModels());
        assertTrue(entries.models().isEmpty());
        entries.collect(models.iterator(), 2, tile -> OPAQUE_MODEL);
        assertEquals(models, entries.models());
        assertFalse(entries.needsBackground());
        entries.collect(models.iterator(), 1, tile -> OPAQUE_MODEL);
        assertTrue(entries.needsBackground());
        assertEquals(BlockEntityCandidates.Stop.MODEL_LIMIT, entries.stop());
    }

    @Test void cachedChestNeverHidesALaterUnverifiedTileOrLimit() {
        var entries = new BlockEntityCandidates<Object>();
        entries.collect(List.<Object>of("chest", 42).iterator(), 0, tile -> tile instanceof String ? OPAQUE_MODEL : UNKNOWN);
        assertEquals(Integer.class, entries.blocker());
        assertEquals(BlockEntityCandidates.Stop.UNKNOWN, entries.stop());
        assertTrue(entries.needsBackground());
        entries.collect(visit -> {
            visit.test("chest");
            visit.test("later");
        }, 0, 1, tile -> OPAQUE_MODEL);
        assertEquals(BlockEntityCandidates.Stop.INSPECT_LIMIT, entries.stop());
        assertTrue(entries.needsBackground());
        entries.collect(List.<Object>of("other", "chest").iterator(), 2, tile -> "other".equals(tile) ? MODEL : OPAQUE_MODEL);
        assertTrue(entries.needsBackground());
        entries.collect(Collections.emptyIterator(), 0, tile -> UNKNOWN);
        assertFalse(entries.needsBackground());
        assertEquals(0, entries.opaqueModels());
        assertNull(entries.blocker());
    }

    @Test void doesNotAssumeOtherWorldEntitiesAreOpaque() {
        Object viewer = new Object();
        assertTrue(RemixSession.onlyViewer(List.of(viewer), viewer));
        assertFalse(RemixSession.onlyViewer(List.of(viewer, new Object()), viewer));
        assertFalse(RemixSession.onlyViewer(List.of(new Object()), viewer));
        assertFalse(RemixSession.onlyViewer(List.of(), viewer));
        assertFalse(RemixSession.onlyViewer(List.of(), null));
    }

    @Test void otherGtTypesNeedTheAuditedGenericRendererVersion() {
        assertTrue(BasicMachinePass.supportedDispatcher("5.09.54.265"));
        assertTrue(BasicMachinePass.supportedDispatcher("5.09.54.279"));
        assertFalse(BasicMachinePass.supportedDispatcher("5.09.54.280"));
        assertFalse(BasicMachinePass.supportedDispatcher(null));
    }

    @Test void reportsFirstBlockerAndSubsequentReleaseSeparately() {
        var stats = new FramePathStats();
        var tiles = new BlockEntityCandidates<String>();
        tiles.collect(List.of("sign").iterator(), 0, s -> UNKNOWN);
        stats.tiles(tiles);
        tiles.collect(List.of("chest").iterator(), 0, s -> OPAQUE_MODEL);
        stats.tiles(tiles);
        String status = stats.status();
        assertTrue(status.contains("UNKNOWN=1"));
        assertTrue(status.contains("lastTileBlocker=java.lang.String"));
        assertTrue(status.contains("opaqueModelLists=1 backgroundReleased=1"));
    }
}
