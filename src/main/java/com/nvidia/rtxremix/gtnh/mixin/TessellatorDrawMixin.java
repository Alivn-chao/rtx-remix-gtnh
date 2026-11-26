package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.Tessellator;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = Tessellator.class, priority = 1100)
public abstract class TessellatorDrawMixin {
    @WrapMethod(method = "draw")
    private int remixGtnh$drawWorldBatch(Operation<Integer> original) {
        return RemixClient.drawWorldTessellator((TessellatorAccessor) this, original::call);
    }
}
