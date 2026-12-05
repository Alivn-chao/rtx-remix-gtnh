package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainRange;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager", remap = false)
public abstract class CeleritasTerrainRangeMixin implements CeleritasTerrainRange {
    @Unique private float remixGtnh$searchDistance = Float.POSITIVE_INFINITY;

    @ModifyArg(method = "createTerrainRenderList", at = @At(value = "INVOKE",
            target = "Lorg/embeddedt/embeddium/impl/render/chunk/lists/RenderListManager;startGraphUpdate(Lorg/embeddedt/embeddium/impl/render/viewport/Viewport;IIFZI)V"),
            index = 3, require = 0)
    private float remixGtnh$captureSearchDistance(float distance) {
        this.remixGtnh$searchDistance = distance;
        return distance;
    }

    @Override
    public float remixGtnh$searchDistance() {
        return this.remixGtnh$searchDistance;
    }
}
