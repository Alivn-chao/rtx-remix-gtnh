package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture.SectionSnapshot;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasAe2Build;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildOutput", remap = false)
public abstract class CeleritasAe2BuildMixin implements CeleritasAe2Build {
    @Unique private SectionSnapshot remixGtnh$ae2Snapshot;

    @Override
    public SectionSnapshot remixGtnh$ae2Snapshot() { return remixGtnh$ae2Snapshot; }

    @Override
    public void remixGtnh$setAe2Snapshot(SectionSnapshot snapshot) { remixGtnh$ae2Snapshot = snapshot; }
}
