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
        assertTrue(entries.stageable());
        entries.collect(models.iterator(), 1, tile -> OPAQUE_MODEL);
        assertTrue(entries.complete());
        assertFalse(entries.stageable());
        assertTrue(entries.models().isEmpty());
        assertFalse(entries.needsBackground());
        assertEquals(BlockEntityCandidates.Stop.NONE, entries.stop());
    }

    @Test void oversizedChestListsUseOnlyTheLatePassAndStillCheckTheTail() {
        var entries = new BlockEntityCandidates<Integer>();
        int limit = EarlyEntityProbe.LIMIT;
        for (var tail : List.of(OPAQUE_MODEL, HOST_OPAQUE, TERRAIN_ONLY, MODEL, UNKNOWN)) {
            entries.collect(visit -> {
                for (int i = 0; i < 606 + limit + 2 && visit.test(i); i++) {}
            }, limit, EarlyEntityProbe.MAX_INSPECT,
                    i -> i < 606 ? TERRAIN_ONLY : i <= 606 + limit ? OPAQUE_MODEL : tail);
            assertFalse(entries.stageable());
            assertTrue(entries.models().isEmpty(), "cannot publish a partial early list");
            assertEquals(tail == UNKNOWN || tail == MODEL, entries.needsBackground(), tail.name());
            assertEquals(tail != UNKNOWN, entries.complete(), tail.name());
            var stats = new FramePathStats();
            stats.tiles(entries);
            assertTrue(stats.status().contains("largeOpaqueLists=" + (entries.needsBackground() ? 0 : 1)));
        }
        entries.collect(visit -> {
            for (int i = 0; i <= EarlyEntityProbe.MAX_INSPECT && visit.test(i); i++) {}
        }, limit, EarlyEntityProbe.MAX_INSPECT, i -> OPAQUE_MODEL);
        assertEquals(BlockEntityCandidates.Stop.INSPECT_LIMIT, entries.stop());
        assertTrue(entries.needsBackground());
        entries.collect(List.of(1, 2).iterator(), limit, i -> OPAQUE_MODEL);
        assertTrue(entries.stageable());
        assertEquals(List.of(1, 2), entries.models());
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
        assertTrue(status.contains("opaqueModelLists=1 hostOpaqueLists=0 backgroundReleased=1"));
    }

    @Test void hostOpaqueSignsReleaseTerrainBackgroundWithoutEnablingPass0Staging() {
        var entries = new BlockEntityCandidates<Object>();
        entries.collect(List.<Object>of("sign", "chest1", "chest2").iterator(), 1,
                tile -> "sign".equals(tile) ? HOST_OPAQUE : OPAQUE_MODEL);
        assertTrue(entries.complete());
        assertFalse(entries.stageable());
        assertFalse(entries.needsBackground());
        assertEquals(1, entries.hostOpaque());
        assertEquals(2, entries.opaqueModels());

        entries.collect(List.<Object>of("sign", 99).iterator(), 0,
                tile -> "sign".equals(tile) ? HOST_OPAQUE : UNKNOWN);
        assertFalse(entries.complete());
        assertFalse(entries.stageable());
        assertTrue(entries.needsBackground());
        assertEquals(BlockEntityCandidates.Stop.UNKNOWN, entries.stop());
        assertEquals(Integer.class, entries.blocker());

        var stats = new FramePathStats();
        entries.collect(List.<Object>of("sign").iterator(), 0, tile -> HOST_OPAQUE);
        stats.tiles(entries);
        assertTrue(stats.status().contains("hostOpaqueLists=1 backgroundReleased=1"));
    }

    @Test void signTextHelperDetectsVisibleLinesOnly() {
        assertFalse(RemixClient.hasSignText(null));
        var blank = new net.minecraft.tileentity.TileEntitySign();
        blank.signText = new String[]{"", "   ", null, ""};
        assertFalse(RemixClient.hasSignText(blank));
        blank.signText[1] = "TEST";
        assertTrue(RemixClient.hasSignText(blank));
        blank.signText = null;
        assertFalse(RemixClient.hasSignText(blank));
    }
}
