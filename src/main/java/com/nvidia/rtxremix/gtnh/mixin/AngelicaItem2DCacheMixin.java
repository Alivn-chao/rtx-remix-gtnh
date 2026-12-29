package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Captures 2D extruded items when Angelica's {@code @Surround} cache on
 * {@code ItemRenderer.renderItemIn2D} diverts the call into
 * {@code ItemRenderListManager.pre(...)}, bypassing standard Mixin wrappers on
 * {@code renderItemIn2D}.
 */
@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.items.ItemRenderListManager", remap = false)
public abstract class AngelicaItem2DCacheMixin {
    @Inject(method = "pre(FFFFIIF)Lcom/gtnewhorizons/angelica/rendering/items/ItemRenderListManager$CachedVBO;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void remixGtnh$captureCachedItemIn2D(float u1, float v1, float u2, float v2,
            int iconWidth, int iconHeight, float thickness, CallbackInfoReturnable<Object> ci) {
        if (RemixClient.captureCachedItemIn2D(u1, v1, u2, v2, iconWidth, iconHeight, thickness)) {
            ci.setReturnValue(null);
        }
    }
}
