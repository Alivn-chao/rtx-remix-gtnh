package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelChest;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.VanillaModelMeshes", remap = false)
public abstract class AngelicaChestMeshMixin {
    @WrapMethod(method = "renderChest", require = 0)
    private static void remixGtnh$captureCachedChest(ModelChest model, ResourceLocation texture,
            boolean largeChest, Operation<Void> original) {
        RemixClient.renderCachedChest(model, texture, () -> original.call(model, texture, largeChest));
    }
}
