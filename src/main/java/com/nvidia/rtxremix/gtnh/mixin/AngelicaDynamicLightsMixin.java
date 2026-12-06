package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Suppresses Angelica's CPU dynamic-light chunk rebuilds while RTX Remix owns the world scene,
 * matching Angelica's own Iris shader-pack suppression so moving light sources do not trigger
 * continuous per-step chunk remeshing and whole-chunk flicker.
 */
@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.dynamiclights.DynamicLights", remap = false)
public abstract class AngelicaDynamicLightsMixin {
    @Inject(method = "isEnabled", at = @At("HEAD"), cancellable = true, require = 0)
    private static void remixGtnh$disableDynamicLightsForRtx(CallbackInfoReturnable<Boolean> cir) {
        if (RemixClient.wantsTerrain()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "processChunkRebuilds", at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$skipDynamicLightChunkRebuildsForRtx(Viewport viewport, CallbackInfo ci) {
        if (RemixClient.wantsTerrain()) {
            ci.cancel();
        }
    }
}
