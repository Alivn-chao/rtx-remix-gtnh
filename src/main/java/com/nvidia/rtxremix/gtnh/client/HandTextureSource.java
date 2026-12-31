package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.mixin.AbstractTextureAccessor;
import com.nvidia.rtxremix.gtnh.mixin.TextureManagerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.util.ResourceLocation;

import java.util.Map;

/** Resolve an already bound 1.7.10 texture without calling getGlTextureId on unrelated resources. */
record HandTextureSource(ResourceLocation location, boolean skin) {
    static HandTextureSource find(Minecraft game, int glName) {
        if (glName <= 0) return null;
        var manager = game.getTextureManager();
        if (game.thePlayer != null) {
            var skin = game.thePlayer.getLocationSkin();
            var host = manager.getTexture(skin);
            if (host instanceof SimpleTexture && host instanceof AbstractTextureAccessor raw
                    && raw.remixGtnh$textureId() == glName) {
                return new HandTextureSource(skin, true);
            }
        }
        if (!(manager instanceof TextureManagerAccessor access)) return null;
        return model(access.remixGtnh$textureObjects(), glName);
    }

    // Only resolve on a first-person material cache miss.
    static HandTextureSource model(Map<ResourceLocation, ITextureObject> textures, int glName) {
        ResourceLocation found = null;
        for (var entry : textures.entrySet()) {
            var texture = entry.getValue();
            if (!(texture instanceof AbstractTextureAccessor raw) || raw.remixGtnh$textureId() != glName) continue;
            // Dynamic maps, missing-texture placeholders and aliases don't prove which asset was drawn.
            if (found != null || texture.getClass() != SimpleTexture.class || !modelPath(entry.getKey())) return null;
            found = entry.getKey();
        }
        return found == null ? null : new HandTextureSource(found, false);
    }

    static boolean modelPath(ResourceLocation location) {
        if (location == null) return false;
        String path = location.getResourcePath();
        return path.endsWith(".png") && (path.startsWith("textures/items/") || path.startsWith("textures/item/")
                || path.startsWith("textures/models/") || path.startsWith("textures/model/")
                || path.startsWith("textures/tools/"));
    }
}
