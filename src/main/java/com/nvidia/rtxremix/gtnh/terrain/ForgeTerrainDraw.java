package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;

import java.util.List;

/** Reads the Forge display lists selected by the most recent terrain pass. */
public interface ForgeTerrainDraw {
    List<TerrainSection.Build> remixGtnh$translucentBuilds(int rendered);
}
