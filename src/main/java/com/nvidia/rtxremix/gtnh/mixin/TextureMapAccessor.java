package com.nvidia.rtxremix.gtnh.mixin;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(TextureMap.class)
public interface TextureMapAccessor {
    @Accessor("mapUploadedSprites")
    Map<String, TextureAtlasSprite> remixGtnh$sprites();

    @Accessor("mapRegisteredSprites")
    Map<String, TextureAtlasSprite> remixGtnh$registeredSprites();

    @Accessor("basePath")
    String remixGtnh$basePath();
}
