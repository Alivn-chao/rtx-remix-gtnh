package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.api.tesr.ModelPartMeshBuilder;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.ModelPartBatcher", remap = false)
public abstract class AngelicaModelPartMixin {
    @Inject(method = "partDraw", at = @At("HEAD"), require = 0)
    private static void remixGtnh$capturePart(ModelRenderer model, float scale, ModelPartMeshBuilder builder,
            CallbackInfoReturnable<Boolean> cir) {
        if (builder == null) RemixClient.captureWorldModel(model, scale);
    }
}
