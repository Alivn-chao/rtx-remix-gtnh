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

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.render.WeatherRenderer", remap = false)
public abstract class AngelicaWeatherMixin {
    @Shadow private static int instanceBuffer;

    @WrapMethod(method = "drawRange", require = 0)
    private static int remixGtnh$captureWeatherRange(Minecraft game, DeferredWorldRenderingPipeline deferred,
            ResourceLocation texture, int first, int count, Operation<Integer> draw) {
        if (deferred == null && count > 0 && RemixClient.captureInstancedWeather(texture, instanceBuffer, first, count)) {
            return 1;
        }
        return draw.call(game, deferred, texture, first, count);
    }
}
