package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.coderbot.iris.pipeline.DeferredWorldRenderingPipeline;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

/** Angelica 2.2.46+ weather batch hook (replaces WeatherRenderer#drawRange). */
@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.render.WeatherRenderer$WeatherBatch", remap = false)
public abstract class AngelicaWeatherBatchMixin {
    @Shadow private ResourceLocation[] textures;
    @Shadow private int[] firsts;
    @Shadow private int layers;
    @Shadow private int count;
    @Shadow private int buffer;

    @WrapMethod(method = "draw", require = 0)
    private int remixGtnh$captureWeatherBatch(Minecraft mc, DeferredWorldRenderingPipeline deferred,
            Operation<Integer> draw) {
        if (deferred == null && buffer != 0 && layers > 0 && count > 0) {
            int captured = RemixClient.captureInstancedWeatherBatch(textures, firsts, layers, count, buffer);
            if (captured >= 0) return captured;
        }
        return draw.call(mc, deferred);
    }
}
