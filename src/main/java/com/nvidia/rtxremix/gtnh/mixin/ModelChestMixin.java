package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelChest;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelChest.class)
public abstract class ModelChestMixin {
    @Inject(method = "renderAll", at = @At("HEAD"))
    private void remixGtnh$captureChest(CallbackInfo ci) {
        RemixClient.captureChest((ModelChest) (Object) this, null);
    }
}
