package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainBuild;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSection", remap = false)
public abstract class CeleritasSectionVersionMixin implements CeleritasTerrainBuild {
    @Unique private int remixGtnh$geometryBuild = Integer.MIN_VALUE;

    @Override
    public int remixGtnh$meshVersion() { return remixGtnh$geometryBuild; }

    @Override
    public void remixGtnh$meshUploaded(int version) { remixGtnh$geometryBuild = version; }
}
