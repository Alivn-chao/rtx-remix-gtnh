package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeDisplayListStateTest {
    @Test
    void onlyAuditedEmptyOreDrawsKeepTranslucentCoverage() {
        String ore = "gregtech.common.blocks.GTBlockOre";
        assertTrue(ForgeTerrainBuild.coversEmptyCustomTranslucentDraw(ore, false, 0, 0));
        assertTrue(ForgeTerrainBuild.coversEmptyCustomTranslucentDraw(ore, true, 32, 32));
        assertFalse(ForgeTerrainBuild.coversEmptyCustomTranslucentDraw(ore, true, 0, 0));
        assertFalse(ForgeTerrainBuild.coversEmptyCustomTranslucentDraw(ore, false, 32, 64));
        assertFalse(ForgeTerrainBuild.coversEmptyCustomTranslucentDraw("unknown.BlockWithGl", false, 0, 0));
    }

    @Test
    void uninitializedRendererReportsEmptyDisplayListsEvenWhenDirty() {
        var state = new ForgeTerrainBuild.DisplayListState();
        assertEquals(0, state.buildVersion());
        assertFalse(state.hasAnyCompiledPass());
        assertEquals(ForgeTerrainBuild.EMPTY_DISPLAY_LIST, state.opaqueDisplayListVersion());
        assertEquals(ForgeTerrainBuild.EMPTY_DISPLAY_LIST, state.translucentDisplayListVersion());
    }

    @Test
    void opaqueOnlyBuildKeepsPass1EmptyAndTracksPass0Version() {
        var state = new ForgeTerrainBuild.DisplayListState();
        int v1 = state.beginBuild();
        assertEquals(1, v1);
        state.finishBuild(true, false);

        assertTrue(state.hasAnyCompiledPass());
        assertEquals(1, state.opaqueDisplayListVersion());
        assertEquals(ForgeTerrainBuild.EMPTY_DISPLAY_LIST, state.translucentDisplayListVersion());
    }

    @Test
    void translucentBuildTracksVersionAndMarksEmptiedPassStaleUntilReset() {
        var state = new ForgeTerrainBuild.DisplayListState();
        assertEquals(1, state.beginBuild());
        state.finishBuild(true, true);
        assertEquals(1, state.opaqueDisplayListVersion());
        assertEquals(1, state.translucentDisplayListVersion());

        // Breaking all translucent blocks leaves pass 1 uncompiled while its old GL display list can remain non-empty
        // if another mod forces skipRenderPass[1] = false on markDirty().
        assertEquals(2, state.beginBuild());
        state.finishBuild(true, false);
        assertTrue(state.hasAnyCompiledPass());
        assertEquals(2, state.opaqueDisplayListVersion());
        assertEquals(ForgeTerrainBuild.STALE_DISPLAY_LIST, state.translucentDisplayListVersion());

        // Breaking all blocks leaves no compiled pass, so discarded() can retire the section.
        assertEquals(3, state.beginBuild());
        state.finishBuild(false, false);
        assertFalse(state.hasAnyCompiledPass());
        assertEquals(ForgeTerrainBuild.STALE_DISPLAY_LIST, state.opaqueDisplayListVersion());
        assertEquals(ForgeTerrainBuild.STALE_DISPLAY_LIST, state.translucentDisplayListVersion());

        // The adapter calls reset after clearing the retired GL lists. Their build version stays monotonic.
        state.reset();
        assertFalse(state.hasAnyCompiledPass());
        assertEquals(3, state.buildVersion());
        assertEquals(ForgeTerrainBuild.EMPTY_DISPLAY_LIST, state.opaqueDisplayListVersion());
        assertEquals(ForgeTerrainBuild.EMPTY_DISPLAY_LIST, state.translucentDisplayListVersion());

        assertEquals(4, state.beginBuild());
        state.finishBuild(false, true);
        assertTrue(state.hasAnyCompiledPass());
        assertEquals(ForgeTerrainBuild.EMPTY_DISPLAY_LIST, state.opaqueDisplayListVersion());
        assertEquals(4, state.translucentDisplayListVersion());
    }
}
