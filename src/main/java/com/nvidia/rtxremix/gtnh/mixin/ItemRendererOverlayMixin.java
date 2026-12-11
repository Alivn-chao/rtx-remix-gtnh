package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemRenderer.class)
public abstract class ItemRendererOverlayMixin {
    @WrapOperation(method = "renderOverlays", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemRenderer;renderWarpedTextureOverlay(F)V"), require = 0)
    private void remixGtnh$waterOverlay(ItemRenderer renderer, float partialTicks, Operation<Void> original) {
        if (!RemixClient.drewUnderwater()) original.call(renderer, partialTicks);
    }
}
