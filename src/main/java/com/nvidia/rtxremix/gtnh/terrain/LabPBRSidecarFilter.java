package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Keeps LabPBR sidecar textures ({@code _n}, {@code _s}, {@code _sss}) out of
 * stitched color atlases while preserving color aliases that have no backing
 * sidecar texture file (matching upstream commits {@code e88eb50} and {@code 347c394}).
 */
public final class LabPBRSidecarFilter {
    public static final List<String> VARIANT_SUFFIXES = List.of("_n", "_s", "_sss");

    private LabPBRSidecarFilter() {}

    /**
     * Filters LabPBR sidecars out of a 1.7.10 {@code TextureMap}'s registered
     * sprite map before stitching.
     *
     * @return the number of removed sidecar sprites
     */
    public static int filterRegisteredSprites(Map<String, ?> registeredSprites, String basePath,
            IResourceManager resourceManager) {
        if (registeredSprites == null || registeredSprites.isEmpty() || resourceManager == null) return 0;
        String normalizedBase = basePath == null ? "" : (basePath.endsWith("/") ? basePath : basePath + "/");
        int removed = filterRegisteredSprites(registeredSprites, name -> hasBackingTexture(name, normalizedBase, resourceManager));
        if (removed > 0) {
            LogManager.getLogger("RTXRemixGTNH").info(
                    "Filtered {} LabPBR sidecar sprites out of atlas '{}' before stitching.", removed, basePath);
        }
        return removed;
    }

    static int filterRegisteredSprites(Map<String, ?> registeredSprites, Predicate<String> hasBackingFile) {
        if (registeredSprites == null || registeredSprites.isEmpty()) return 0;
        Set<String> keys = registeredSprites.keySet();
        List<String> toRemove = null;
        for (String name : keys) {
            if (isSidecarSprite(name, keys, hasBackingFile)) {
                if (toRemove == null) toRemove = new ArrayList<>();
                toRemove.add(name);
            }
        }
        if (toRemove == null) return 0;
        for (String name : toRemove) registeredSprites.remove(name);
        return toRemove.size();
    }

    public static boolean isSidecarSprite(String spriteName, Set<String> atlasSprites, Predicate<String> hasBackingFile) {
        if (spriteName == null || atlasSprites == null) return false;
        String base = baseNameIfSidecar(spriteName, atlasSprites);
        return base != null && hasBackingFile.test(spriteName);
    }

    static String baseNameIfSidecar(String spriteName, Set<String> atlasSprites) {
        for (int i = 0; i < VARIANT_SUFFIXES.size(); i++) {
            String suffix = VARIANT_SUFFIXES.get(i);
            if (spriteName.length() > suffix.length() && spriteName.endsWith(suffix)) {
                String base = spriteName.substring(0, spriteName.length() - suffix.length());
                if (atlasSprites.contains(base)) return base;
            }
        }
        return null;
    }

    private static boolean hasBackingTexture(String spriteName, String basePath, IResourceManager resourceManager) {
        ResourceLocation id = new ResourceLocation(spriteName);
        String path = id.getResourcePath();
        ResourceLocation file = new ResourceLocation(id.getResourceDomain(), basePath + path + ".png");
        try {
            return resourceManager.getResource(file) != null;
        } catch (IOException missing) {
            return false;
        }
    }
}
