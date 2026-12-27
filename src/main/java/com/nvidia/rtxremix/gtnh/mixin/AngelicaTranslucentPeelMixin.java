package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Bypasses Angelica's offscreen {@code TranslucentPeel} TESR depth-peeling pass while RTX Remix
 * owns the terrain frame (matching Iris's active shader-pipeline behavior).
 */
@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.TranslucentPeel", remap = false)
public abstract class AngelicaTranslucentPeelMixin {
    @Inject(method = "enabled", at = @At("HEAD"), cancellable = true, require = 0)
    private static void remixGtnh$bypassWhileRtxActive(CallbackInfoReturnable<Boolean> cir) {
        if (RemixClient.wantsTerrain()) {
            cir.setReturnValue(false);
        }
    }
}
