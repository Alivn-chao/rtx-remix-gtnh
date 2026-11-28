package com.nvidia.rtxremix.gtnh.terrain;

public interface ForgeTerrainBuild {
    int EMPTY_DISPLAY_LIST = 0;
    int STALE_DISPLAY_LIST = -1;

    int remixGtnh$terrainBuildVersion();

    int remixGtnh$opaqueDisplayListVersion();

    int remixGtnh$translucentDisplayListVersion();

    static boolean coversEmptyCustomTranslucentDraw(String blockClass, boolean drew, int start, int end) {
        // The GT ore renderer submits through the Tessellator and reports its aggregate hasVertices state.
        // A different custom renderer may emit GL commands even when it returns false and adds no vertices.
        return start == end && (!drew || start > 0) && "gregtech.common.blocks.GTBlockOre".equals(blockClass);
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
