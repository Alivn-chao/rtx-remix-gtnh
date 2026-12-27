package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(Render.class)
public abstract class RenderNameplateMixin {
    @Shadow protected RenderManager renderManager;
    @Shadow public abstract FontRenderer getFontRendererFromRenderManager();

    @WrapMethod(method = "func_147906_a")
    private void remixGtnh$captureNameplate(Entity entity, String label, double x, double y, double z, int maxDistance,
            Operation<Void> original) {
        if (RemixClient.captureEntityNameplate(renderManager, getFontRendererFromRenderManager(),
                entity, label, x, y, z, maxDistance)) {
            return;
        }
        original.call(entity, label, x, y, z, maxDistance);
    }
}
