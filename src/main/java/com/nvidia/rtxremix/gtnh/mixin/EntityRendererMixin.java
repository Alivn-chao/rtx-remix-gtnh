package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
    @Shadow private double cameraZoom;
    @Shadow private int debugViewDirection;

    @WrapOperation(method = "updateCameraAndRender", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/entity/EntityClientPlayerMP;setAngles(FF)V"), require = 0)
    private void remixGtnh$suppressMouseDuringCameraPath(EntityClientPlayerMP player, float yaw, float pitch,
            Operation<Void> original) {
        if (!RemixClient.isCameraControllingView()) {
            original.call(player, yaw, pitch);
        }
    }

    @WrapMethod(method = "renderRainSnow")
    private void remixGtnh$captureWeather(float partialTicks, Operation<Void> original) {
        RemixClient.captureWeather(partialTicks, () -> original.call(partialTicks));
    }

    @WrapMethod(method = "renderWorld")
    private void remixGtnh$worldFrame(float partialTicks, long finishTimeNano, Operation<Void> original) {
        RemixClient.beginWorldFrame();
        boolean completed = false;
        try {
            original.call(partialTicks, finishTimeNano);
            completed = true;
        } finally {
            RemixClient.finishWorldFrame(completed);
        }
    }

    @WrapOperation(method = "renderWorld", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;sortAndRender(Lnet/minecraft/entity/EntityLivingBase;ID)I"),
            require = 0)
    private int remixGtnh$renderTerrainPass(RenderGlobal renderer, EntityLivingBase viewer, int pass,
            double partialTicks, Operation<Integer> original) {
        if (pass == 0) return RemixClient.renderOpaqueTerrain((float) partialTicks,
                () -> original.call(renderer, viewer, pass, partialTicks));
        if (pass != 1) return original.call(renderer, viewer, pass, partialTicks);
        return RemixClient.renderTranslucent(renderer, () -> original.call(renderer, viewer, pass, partialTicks));
    }

    @Inject(method = "renderWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/RenderGlobal;renderSky(F)V"), require = 0)
    private void remixGtnh$afterSky(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        RemixClient.afterSky(partialTicks);
    }

    @Inject(method = "renderCloudsCheck", at = @At("HEAD"), cancellable = true)
    private void remixGtnh$skipVanillaClouds(RenderGlobal renderer, float partialTicks, CallbackInfo ci) {
        if (RemixClient.shouldSuppressVanillaClouds(Minecraft.getMinecraft().theWorld)) ci.cancel();
    }

    @Inject(method = "renderWorld", at = @At(value = "INVOKE", ordinal = 0, shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/RenderGlobal;sortAndRender(Lnet/minecraft/entity/EntityLivingBase;ID)I"),
            require = 0)
    private void remixGtnh$afterOpaqueTerrain(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        RemixClient.afterOpaqueTerrain(partialTicks);
    }

    @WrapOperation(method = "renderWorld", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/renderer/RenderGlobal;renderEntities(Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/renderer/culling/ICamera;F)V"),
            require = 0)
    private void remixGtnh$renderOpaqueEntities(RenderGlobal renderer, EntityLivingBase viewer, ICamera camera,
            float partialTicks, Operation<Void> original) {
        RemixClient.renderOpaqueEntities(partialTicks, () -> original.call(renderer, viewer, camera, partialTicks));
    }

    @Inject(method = "renderWorld", at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraftforge/client/ForgeHooksClient;dispatchRenderLast(Lnet/minecraft/client/renderer/RenderGlobal;F)V"),
            require = 0)
    private void remixGtnh$beforeRenderLast(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        RemixClient.beforeRenderLast(cameraZoom == 1.0 && debugViewDirection <= 0);
    }

    @WrapOperation(method = "renderWorld", at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraftforge/client/ForgeHooksClient;renderFirstPersonHand(Lnet/minecraft/client/renderer/RenderGlobal;FI)Z"),
            require = 0)
    private boolean remixGtnh$afterForgeHand(RenderGlobal renderer, float partialTicks, int pass,
            Operation<Boolean> original) {
        RemixClient.beforeRenderLast(cameraZoom == 1.0 && debugViewDirection <= 0);
        boolean handled = original.call(renderer, partialTicks, pass);
        RemixClient.afterForgeHand(handled);
        return handled;
    }

    @WrapOperation(method = "renderHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemRenderer;renderItemInFirstPerson(F)V"), require = 0)
    private void remixGtnh$captureFirstPersonItem(ItemRenderer renderer, float partialTicks, Operation<Void> original) {
        RemixClient.renderFirstPersonItem(() -> original.call(renderer, partialTicks));
    }
}
