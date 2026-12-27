package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.api.tesr.TesrMaterial;
import com.gtnewhorizons.angelica.rendering.tesr.TemplateBuffer;
import com.gtnewhorizons.angelica.rendering.tesr.TesrBatchRenderer;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.TesrBatchRenderer", remap = false)
public abstract class AngelicaTesrBatchMixin {
    @WrapMethod(method = "queue", require = 0)
    private void remixGtnh$captureTemplate(TemplateBuffer template, ResourceLocation texture, TesrMaterial material,
            Operation<Void> original) {
        var renderer = (TesrBatchRenderer) (Object) this;
        if (RemixClient.isCaptureOnlyActive()) {
            RemixClient.captureCachedTesr(template, texture, material, true);
            return;
        }
        Object effective = RemixClient.captureCachedTesr(template, texture, material,
                renderer.hasActivePass());
        if (RemixClient.isSkipHostTemplateDraw(effective)) return;
        original.call(template, texture, effective instanceof TesrMaterial m ? m : material);
    }
}
