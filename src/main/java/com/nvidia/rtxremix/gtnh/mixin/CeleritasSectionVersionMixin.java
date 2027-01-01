package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainBuild;
import com.nvidia.rtxremix.core.TerrainSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSection", remap = false)
public abstract class CeleritasSectionVersionMixin implements CeleritasTerrainBuild {
    @Unique private int remixGtnh$geometryBuild = Integer.MIN_VALUE;
    @Unique private int remixGtnh$translucentBuild = Integer.MIN_VALUE;
    @Unique private long remixGtnh$translucentSignature;
    @Unique private boolean remixGtnh$hasTranslucentSignature;
    @Unique private int remixGtnh$pendingBuild = Integer.MIN_VALUE;
    @Unique private int remixGtnh$pendingTranslucentBuild = Integer.MIN_VALUE;
    @Unique private long remixGtnh$pendingTranslucentSignature;
    @Unique private boolean remixGtnh$pendingHasTranslucent;

    @Unique private TerrainSection.Build remixGtnh$cachedBuild;

    @Override
    public TerrainSection.Build remixGtnh$build(int x, int y, int z) {
        var build = remixGtnh$cachedBuild;
        if (build == null || build.version() != remixGtnh$translucentBuild
                || build.x() != x || build.y() != y || build.z() != z) {
            remixGtnh$cachedBuild = build = new TerrainSection.Build(x, y, z, this, remixGtnh$translucentBuild);
        }
        return build;
    }

    @Override
    public int remixGtnh$meshVersion() { return remixGtnh$geometryBuild; }

    @Override
    public int remixGtnh$translucentVersion() { return remixGtnh$translucentBuild; }

    @Override
    public int remixGtnh$prepareTranslucentUpload(int version, boolean hasTranslucent, long signature) {
        int nextTranslucent = (hasTranslucent && remixGtnh$hasTranslucentSignature
                && remixGtnh$translucentSignature == signature)
                ? remixGtnh$translucentBuild : version;
        remixGtnh$pendingBuild = version;
        remixGtnh$pendingTranslucentBuild = nextTranslucent;
        remixGtnh$pendingHasTranslucent = hasTranslucent;
        remixGtnh$pendingTranslucentSignature = signature;
        return nextTranslucent;
    }

    @Override
    public void remixGtnh$meshUploaded(int version) {
        remixGtnh$geometryBuild = version;
        if (remixGtnh$pendingBuild == version) {
            remixGtnh$translucentBuild = remixGtnh$pendingTranslucentBuild;
            remixGtnh$hasTranslucentSignature = remixGtnh$pendingHasTranslucent;
            remixGtnh$translucentSignature = remixGtnh$pendingTranslucentSignature;
        } else {
            remixGtnh$translucentBuild = version;
            remixGtnh$hasTranslucentSignature = false;
            remixGtnh$translucentSignature = 0L;
        }
        remixGtnh$pendingBuild = Integer.MIN_VALUE;
    }
}
