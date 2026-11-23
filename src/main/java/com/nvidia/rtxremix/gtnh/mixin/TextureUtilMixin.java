package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.texture.TextureUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureUtil.class)
public abstract class TextureUtilMixin {
    @Inject(method = "uploadTextureMipmap", at = @At("RETURN"), require = 0)
    private static void remixGtnh$atlasPixels(int[][] levels, int width, int height, int x, int y,
            boolean blur, boolean clamp, CallbackInfo ci) {
        RemixClient.atlasPixelsUploaded(levels, width, height, x, y);
    }
}
