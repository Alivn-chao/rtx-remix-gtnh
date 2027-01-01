package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainBuild;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.compile.tasks.ChunkBuilderSortTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager", remap = false)
public abstract class CeleritasTranslucentSortMixin {
    @Shadow public abstract boolean isInShadowPass();

    @Inject(method = "createSortTask", at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$skipOwnedTranslucentSort(RenderSection section, int frame,
            CallbackInfoReturnable<ChunkBuilderSortTask> cir) {
        if (!this.isInShadowPass() && section instanceof CeleritasTerrainBuild version
                && RemixClient.shouldSkipTranslucentSort(section.getOriginX(), section.getOriginY(),
                        section.getOriginZ(), section, version.remixGtnh$translucentVersion())) {
            cir.setReturnValue(null);
        }
    }
}
