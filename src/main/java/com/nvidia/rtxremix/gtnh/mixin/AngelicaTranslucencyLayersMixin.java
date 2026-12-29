package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Bypasses Angelica's offscreen {@code TranslucencyLayers} FBO compositor while RTX Remix
 * owns the terrain frame, matching how Angelica disables it for active Iris shader pipelines.
 * Otherwise {@code translucency_mode: FANCY} redirects Celeritas's translucent pass away from
 * Minecraft's main framebuffer, preventing RTX Remix from capturing deferred water/glass and
 * causing host-rasterized vanilla water to be composited over the RTX scene.
 */
@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.translucency.TranslucencyLayers", remap = false)
public abstract class AngelicaTranslucencyLayersMixin {
    @Inject(method = "active", at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$bypassWhileRtxActive(CallbackInfoReturnable<Boolean> cir) {
        if (RemixClient.wantsTerrain()) {
            cir.setReturnValue(false);
        }
    }
}
