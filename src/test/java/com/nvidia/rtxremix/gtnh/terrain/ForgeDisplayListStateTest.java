package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeDisplayListStateTest {
    @Test
    void onlyAuditedTessellatorCustomPass1DrawsKeepTranslucentCoverage() {
        String ore = "gregtech.common.blocks.GTBlockOre";
        String oil = "buildcraft.core.lib.block.BlockBuildCraftFluid";
        // GTBlockOre renders exclusively through Tessellator quads (0 GL11 calls in world pass).
        assertTrue(ForgeTerrainBuild.coversCustomTranslucentDraw(ore, 480, 42, 0, 0, 7, true));
        assertTrue(ForgeTerrainBuild.coversCustomTranslucentDraw(ore, 480, 42, 32, 32, 7, true));
        assertTrue(ForgeTerrainBuild.coversCustomTranslucentDraw(ore, 480, 42, 0, 64, 7, true));
        assertTrue(ForgeTerrainBuild.coversEmptyCustomTranslucentDraw(ore, true, 0, 0));
        assertFalse(ForgeTerrainBuild.coversCustomTranslucentDraw(ore, 480, 42, 0, 64, 4, true));
        assertFalse(ForgeTerrainBuild.coversCustomTranslucentDraw(ore, 480, 42, 0, 64, 7, false));
        assertFalse(ForgeTerrainBuild.coversCustomTranslucentDraw(ore, 480, 42, 0, 48, 7, true));

        // Forge RenderBlockFluid (FluidRegistry.renderIdFluid) submits exclusively via Tessellator quads.
        assertTrue(ForgeTerrainBuild.coversCustomTranslucentDraw(oil, 42, 42, 0, 0, 7, true));
        assertTrue(ForgeTerrainBuild.coversCustomTranslucentDraw(oil, 42, 42, 32, 96, 7, true));
        assertFalse(ForgeTerrainBuild.coversCustomTranslucentDraw(oil, 42, 42, 32, 96, 7, false));

        // Unknown custom Pass 1 renderers and GT glass still force conservative host fallback.
        assertFalse(ForgeTerrainBuild.coversCustomTranslucentDraw("gregtech.common.blocks.GTBlockGlass1", 480, 42, 0, 0, 7, true));
        assertFalse(ForgeTerrainBuild.coversCustomTranslucentDraw("unknown.BlockWithGl", 99, 42, 0, 0, 7, true));
        assertFalse(ForgeTerrainBuild.coversCustomTranslucentDraw("unknown.BlockWithGl", 99, 42, 0, 64, 7, true));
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
