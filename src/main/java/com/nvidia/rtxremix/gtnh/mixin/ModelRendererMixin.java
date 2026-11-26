package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelRenderer.class)
public abstract class ModelRendererMixin {
    @Unique private float remixGtnh$compiledScale;
    @Unique private boolean remixGtnh$capturedScale;

    @Inject(method = "compileDisplayList", at = @At("RETURN"), require = 0)
    private void remixGtnh$rememberDisplayListScale(float scale, CallbackInfo ci) {
        remixGtnh$compiledScale = scale;
        remixGtnh$capturedScale = true;
    }

    @Inject(method = {"render", "renderWithRotation"}, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL11;glCallList(I)V", remap = false), require = 0)
    private void remixGtnh$captureDisplayListPart(float scale, CallbackInfo ci) {
        if (!RemixClient.angelicaLoaded()) {
            RemixClient.captureWorldModel((ModelRenderer) (Object) this,
                    remixGtnh$capturedScale ? remixGtnh$compiledScale : scale);
        }
    }
}
