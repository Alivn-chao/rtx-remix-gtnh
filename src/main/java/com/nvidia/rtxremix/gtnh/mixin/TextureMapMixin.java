package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.texture.TextureMap;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(TextureMap.class)
public abstract class TextureMapMixin {
    @WrapMethod(method = "updateAnimations")
    private void remixGtnh$trackAtlasUpdates(Operation<Void> original) {
        RemixClient.animateAtlas((TextureMap) (Object) this, () -> original.call());
    }
}
