package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.LabPBRSidecarFilter;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureMap.class)
public abstract class TextureMapMixin {
    @WrapMethod(method = "updateAnimations")
    private void remixGtnh$trackAtlasUpdates(Operation<Void> original) {
        RemixClient.animateAtlas((TextureMap) (Object) this, () -> original.call());
    }

    @Inject(method = "loadTextureAtlas", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/client/ForgeHooksClient;onTextureStitchedPre(Lnet/minecraft/client/renderer/texture/TextureMap;)V",
            shift = At.Shift.AFTER, remap = false), require = 0)
    private void remixGtnh$filterLabPbrSidecars(IResourceManager resourceManager, CallbackInfo ci) {
        var accessor = (TextureMapAccessor) this;
        LabPBRSidecarFilter.filterRegisteredSprites(
                accessor.remixGtnh$registeredSprites(), accessor.remixGtnh$basePath(), resourceManager);
    }
}
