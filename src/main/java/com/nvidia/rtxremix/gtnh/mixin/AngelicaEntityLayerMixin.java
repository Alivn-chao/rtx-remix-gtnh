package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.compat.mojang.RenderLayer;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.coderbot.batchedentityrendering.impl.AngelicaBufferSource;
import net.coderbot.batchedentityrendering.impl.TransparencyType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "net.coderbot.batchedentityrendering.impl.AngelicaBufferSource", remap = false)
public abstract class AngelicaEntityLayerMixin {
    @WrapMethod(method = "drawLayer", require = 0)
    private void remixGtnh$drawLayer(RenderLayer layer, AngelicaBufferSource.LayerDrawHook hook,
            Operation<Void> original) {
        if (RemixClient.checkEntityLayers() && layer.getTransparencyType() == TransparencyType.OPAQUE
                && RemixClient.drawEntityFallback(layer.getTextureId(), layer, () -> original.call(layer, hook))) return;
        original.call(layer, hook);
    }
}
