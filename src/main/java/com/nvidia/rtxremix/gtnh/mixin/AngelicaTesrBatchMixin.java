package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.api.tesr.TesrMaterial;
import com.gtnewhorizons.angelica.rendering.tesr.TemplateBuffer;
import com.gtnewhorizons.angelica.rendering.tesr.TesrBatchRenderer;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.TesrBatchRenderer", remap = false)
public abstract class AngelicaTesrBatchMixin {
    @Inject(method = "queue", at = @At("HEAD"), require = 0)
    private void remixGtnh$captureTemplate(TemplateBuffer template, ResourceLocation texture, TesrMaterial material,
            CallbackInfo ci) {
        var renderer = (TesrBatchRenderer) (Object) this;
        RemixClient.captureCachedTesr(template, texture, material, renderer.hasActivePass());
    }
}
