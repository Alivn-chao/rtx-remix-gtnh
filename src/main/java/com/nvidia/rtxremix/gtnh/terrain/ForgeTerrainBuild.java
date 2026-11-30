package com.nvidia.rtxremix.gtnh.terrain;

public interface ForgeTerrainBuild {
    int EMPTY_DISPLAY_LIST = 0;
    int STALE_DISPLAY_LIST = -1;

    int remixGtnh$terrainBuildVersion();

    int remixGtnh$opaqueDisplayListVersion();

    int remixGtnh$translucentDisplayListVersion();

    static boolean coversEmptyCustomTranslucentDraw(String blockClass, boolean drew, int start, int end) {
        return coversCustomTranslucentDraw(blockClass, -1, -2, start, end, 7, true) && start == end;
    }

    static boolean coversCustomTranslucentDraw(String blockClass, int renderType, int fluidRenderType,
            int start, int end, int primitive, boolean hasTexture) {
        if (end < start) return false;
        boolean tessellatorQuads = end == start
                || (start % 32 == 0 && end % 32 == 0 && primitive == 7 && hasTexture);
        if (!tessellatorQuads) return false;
        // Forge's RenderBlockFluid and GregTech's GTRendererBlock world pass submit exclusively via
        // Tessellator quads (never direct GL commands), so any Pass 1 vertices they emit are captured
        // into TRANSLUCENT_FALLBACK for exact per-pixel host fallback without invalidating water in the section.
        if (fluidRenderType >= 0 && renderType == fluidRenderType) return true;
        return "gregtech.common.blocks.GTBlockOre".equals(blockClass);
    }

    /** Tracks which Forge pass display lists actually hold compiled geometry despite dirty-flag overrides. */
    final class DisplayListState {
        private int buildVersion;
        private boolean compiledPass0;
        private boolean compiledPass1;
        private boolean pass0ListNonEmpty;
        private boolean pass1ListNonEmpty;

        public int beginBuild() {
            buildVersion = buildVersion == Integer.MAX_VALUE ? 1 : buildVersion + 1;
            return buildVersion;
        }

        public void finishBuild(boolean hasPass0, boolean hasPass1) {
            compiledPass0 = hasPass0;
            compiledPass1 = hasPass1;
            if (hasPass0) pass0ListNonEmpty = true;
            if (hasPass1) pass1ListNonEmpty = true;
        }

        public void reset() {
            compiledPass0 = false;
            compiledPass1 = false;
            pass0ListNonEmpty = false;
            pass1ListNonEmpty = false;
        }

        public int buildVersion() { return buildVersion; }

        public boolean hasAnyCompiledPass() { return compiledPass0 || compiledPass1; }

        public int opaqueDisplayListVersion() {
            if (!pass0ListNonEmpty) return EMPTY_DISPLAY_LIST;
            return compiledPass0 ? buildVersion : STALE_DISPLAY_LIST;
        }

        public int translucentDisplayListVersion() {
            if (!pass1ListNonEmpty) return EMPTY_DISPLAY_LIST;
            return compiledPass1 ? buildVersion : STALE_DISPLAY_LIST;
        }
    }
}
