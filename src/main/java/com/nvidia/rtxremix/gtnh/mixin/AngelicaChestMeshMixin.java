package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelChest;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.VanillaModelMeshes", remap = false)
public abstract class AngelicaChestMeshMixin {
    @Inject(method = "renderChest", at = @At("HEAD"), require = 0)
    private static void remixGtnh$captureCachedChest(ModelChest model, ResourceLocation texture,
            boolean largeChest, CallbackInfo ci) {
        RemixClient.captureChest(model, texture);
    }
}
