package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.api.tesr.ModelPartMeshBuilder;
import com.gtnewhorizons.angelica.api.tesr.TesrMaterial;
import com.gtnewhorizons.angelica.rendering.tesr.TemplateBuffer;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.ModelPartBatcher", remap = false)
public abstract class AngelicaModelPartMixin {
    @Shadow private static ResourceLocation lastBoundLocation;

    @Inject(method = "partDraw", at = @At("HEAD"), require = 0)
    private static void remixGtnh$capturePart(ModelRenderer model, float scale, ModelPartMeshBuilder builder,
            CallbackInfoReturnable<Boolean> cir) {
        if (builder == null) RemixClient.captureWorldModel(model, scale);
    }

    // The two public queue methods submit cached item geometry. Vanilla ModelRenderer uses the private overload.
    @Inject(method = "queueTemplate(Lcom/gtnewhorizons/angelica/rendering/tesr/TemplateBuffer;Lcom/gtnewhorizons/angelica/api/tesr/TesrMaterial;)Z",
            at = @At("RETURN"), require = 0)
    private void remixGtnh$captureTemplate(TemplateBuffer template, TesrMaterial material,
            CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) RemixClient.captureInstancedTemplate(template, lastBoundLocation, material);
    }

    @Inject(method = "queueTemplate(Lcom/gtnewhorizons/angelica/rendering/tesr/TemplateBuffer;Lcom/gtnewhorizons/angelica/api/tesr/TesrMaterial;Z)Z",
            at = @At("RETURN"), require = 0)
    private void remixGtnh$captureTemplateWithOrdering(TemplateBuffer template, TesrMaterial material, boolean flushBefore,
            CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) RemixClient.captureInstancedTemplate(template, lastBoundLocation, material);
    }
}
