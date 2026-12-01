package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentBuild;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentProvenance.SectionSnapshot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildOutput", remap = false)
public abstract class CeleritasTranslucentBuildMixin implements CeleritasTranslucentBuild {
    @Unique private SectionSnapshot remixGtnh$translucentProvenance;

    @Override
    public SectionSnapshot remixGtnh$translucentProvenance() { return remixGtnh$translucentProvenance; }

    @Override
    public void remixGtnh$setTranslucentProvenance(SectionSnapshot snapshot) { remixGtnh$translucentProvenance = snapshot; }
}
