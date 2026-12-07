package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelChest;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ModelChest.class)
public abstract class ModelChestMixin {
    @WrapMethod(method = "renderAll")
    private void remixGtnh$captureChest(Operation<Void> original) {
        RemixClient.renderChestModel((ModelChest) (Object) this, original::call);
    }
}
