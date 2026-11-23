package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.util.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(RenderGlobal.class)
public abstract class RenderGlobalMixin {
    @ModifyExpressionValue(method = {"renderClouds", "renderCloudsFancy"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/WorldClient;getCloudColour(F)Lnet/minecraft/util/Vec3;"), require = 0)
    private Vec3 remixGtnh$tintClouds(Vec3 original, float partialTicks) {
        return RemixClient.cloudColor(original, partialTicks);
    }
}
