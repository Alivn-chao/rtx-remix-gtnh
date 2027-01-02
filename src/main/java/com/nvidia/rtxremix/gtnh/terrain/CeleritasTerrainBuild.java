package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;

public interface CeleritasTerrainBuild {
    TerrainSection.Build remixGtnh$build(int x, int y, int z);
    int remixGtnh$meshVersion();
    default int remixGtnh$translucentVersion() { return remixGtnh$meshVersion(); }
    default int remixGtnh$prepareTranslucentUpload(int version, boolean hasTranslucent, long signature) {
        return version;
    }
    void remixGtnh$meshUploaded(int version);
}
