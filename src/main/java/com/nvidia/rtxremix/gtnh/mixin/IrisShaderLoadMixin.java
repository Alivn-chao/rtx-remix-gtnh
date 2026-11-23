package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.coderbot.iris.Iris", remap = false)
public abstract class IrisShaderLoadMixin {
    @ModifyExpressionValue(method = "loadShaderpack", at = @At(value = "INVOKE",
            target = "Lnet/coderbot/iris/config/IrisConfig;areShadersEnabled()Z"), require = 0)
    private static boolean remixGtnh$useConfiguredShaders(boolean enabled) {
        // Apply the override to this pipeline load only. Iris still owns its saved preference.
        return enabled && !RemixClient.suppressesIrisShaders();
    }
}
