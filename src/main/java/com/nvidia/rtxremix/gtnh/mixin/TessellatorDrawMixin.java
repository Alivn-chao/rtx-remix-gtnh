package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Tessellator.class, priority = 1100)
public abstract class TessellatorDrawMixin {
    @Inject(method = "draw", at = @At("HEAD"), require = 0)
    private void remixGtnh$captureWorldBatch(CallbackInfoReturnable<Integer> cir) {
        RemixClient.captureWorldTessellator((TessellatorAccessor) this);
    }
}
