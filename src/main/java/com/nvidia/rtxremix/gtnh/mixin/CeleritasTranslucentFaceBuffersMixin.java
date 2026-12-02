package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentFaces;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildBuffers", remap = false)
public abstract class CeleritasTranslucentFaceBuffersMixin implements CeleritasTranslucentFaces.Carrier {
    @Unique private final CeleritasTranslucentFaces.Builder remixGtnh$faces = new CeleritasTranslucentFaces.Builder();

    @Inject(method = "init", at = @At("HEAD"), require = 0)
    private void remixGtnh$beginTranslucentFaces(CallbackInfo ci) {
        remixGtnh$faces.reset();
    }

    @Override
    public CeleritasTranslucentFaces.Builder remixGtnh$translucentFaces() { return remixGtnh$faces; }
}
