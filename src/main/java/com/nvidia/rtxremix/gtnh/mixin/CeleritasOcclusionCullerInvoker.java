package com.nvidia.rtxremix.gtnh.mixin;

import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Invoker;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionCuller", remap = false)
public interface CeleritasOcclusionCullerInvoker {
    @Invoker("isWithinRenderDistance")
    static boolean remixGtnh$isWithinRenderDistance(CameraTransform camera, int x, int y, int z, float distance) {
        throw new AssertionError();
    }
}
