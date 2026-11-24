package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.util.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(RenderGlobal.class)
public abstract class RenderGlobalMixin {
    @Shadow private WorldClient theWorld;

    @WrapMethod(method = "loadRenderers")
    private void remixGtnh$acknowledgeTerrainReload(Operation<Void> original) {
        long atlasGeneration = RemixClient.beginTerrainRendererReload((RenderGlobal) (Object) this, theWorld);
        original.call();
        RemixClient.endTerrainRendererReload(atlasGeneration);
    }

    @ModifyExpressionValue(method = {"renderClouds", "renderCloudsFancy"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/WorldClient;getCloudColour(F)Lnet/minecraft/util/Vec3;"), require = 0)
    private Vec3 remixGtnh$tintClouds(Vec3 original, float partialTicks) {
        return RemixClient.cloudColor(original, partialTicks);
    }
}
