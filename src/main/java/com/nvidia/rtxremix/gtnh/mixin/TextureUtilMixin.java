package com.nvidia.rtxremix.gtnh.mixin;

import java.awt.image.BufferedImage;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.texture.TextureUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(TextureUtil.class)
public abstract class TextureUtilMixin {
    @Inject(method = "uploadTextureMipmap", at = @At("RETURN"), require = 0)
    private static void remixGtnh$atlasPixels(int[][] levels, int width, int height, int x, int y,
            boolean blur, boolean clamp, CallbackInfo ci) {
        RemixClient.atlasPixelsUploaded(levels, width, height, x, y);
    }

    @Inject(method = "deleteTexture", at = @At("HEAD"), require = 0)
    private static void remixGtnh$onDeleteTexture(int textureId, CallbackInfo ci) {
        RemixClient.glTextureModified(textureId);
    }

    @Inject(method = "uploadTextureImageAllocate", at = @At("RETURN"), require = 0)
    private static void remixGtnh$onUploadTextureImageAllocate(int textureId, BufferedImage image,
            boolean blur, boolean clamp, CallbackInfoReturnable<Integer> ci) {
        RemixClient.glTextureModified(textureId);
    }

    @Inject(method = "uploadTexture", at = @At("RETURN"), require = 0)
    private static void remixGtnh$onUploadTexture(int textureId, int[] pixels, int width, int height,
            CallbackInfo ci) {
        RemixClient.glTextureModified(textureId);
    }
}
