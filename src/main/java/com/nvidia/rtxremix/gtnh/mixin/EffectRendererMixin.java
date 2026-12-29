package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.particle.EffectRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(EffectRenderer.class)
public abstract class EffectRendererMixin {
    @WrapMethod(method = "renderParticles")
    private void remixGtnh$captureWorldParticles(Entity viewer, float partialTicks, Operation<Void> original) {
        RemixClient.renderWorldParticles((EffectRenderer) (Object) this, viewer, partialTicks,
                () -> original.call(viewer, partialTicks));
    }
}
