package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(RenderManager.class)
public abstract class RenderManagerMixin {
    @WrapMethod(method = "func_147939_a")
    private boolean remixGtnh$captureWorldEntity(Entity entity, double x, double y, double z,
            float yaw, float partialTicks, boolean skipShadows, Operation<Boolean> original) {
        var previous = RemixClient.beginWorldEntityRender(entity);
        try {
            return original.call(entity, x, y, z, yaw, partialTicks, skipShadows);
        } finally {
            RemixClient.endWorldEntityRender(previous);
        }
    }
}
