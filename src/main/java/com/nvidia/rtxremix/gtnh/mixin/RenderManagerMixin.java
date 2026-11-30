package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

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

    @WrapOperation(method = "func_147939_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/Render;doRender(Lnet/minecraft/entity/Entity;DDDFF)V"),
            require = 0)
    private void remixGtnh$renderWorldEntity(Render renderer, Entity entity, double x, double y, double z,
            float yaw, float partialTicks, Operation<Void> original) {
        RemixClient.renderWorldEntity(entity, () -> original.call(renderer, entity, x, y, z, yaw, partialTicks));
    }

    @WrapOperation(method = "func_147939_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/Render;doRenderShadowAndFire(Lnet/minecraft/entity/Entity;DDDFF)V"),
            require = 0)
    private void remixGtnh$suppressOwnedEntityShadow(Render renderer, Entity entity, double x, double y, double z,
            float yaw, float partialTicks, Operation<Void> original) {
        if (!RemixClient.suppressEntityShadowAndFire(entity)) {
            original.call(renderer, entity, x, y, z, yaw, partialTicks);
        }
    }
}
