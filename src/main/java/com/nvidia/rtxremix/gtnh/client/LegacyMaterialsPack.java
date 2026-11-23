package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.util.ResourceLocation;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;

/** Presents the optional NVIDIA material archive to the legacy texture stitcher. */
public final class LegacyMaterialsPack extends FileResourcePack {
    private static final Map<String, String> VANILLA_ALIASES = Map.ofEntries(
            Map.entry("stonebrick", "stone_bricks"),
            Map.entry("stonebrick_mossy", "mossy_stone_bricks"),
            Map.entry("stonebrick_cracked", "cracked_stone_bricks"),
            Map.entry("stonebrick_carved", "chiseled_stone_bricks"),
            Map.entry("stone_slab_top", "smooth_stone"),
            Map.entry("stone_slab_side", "smooth_stone_slab_side"),
            Map.entry("quartz_block_chiseled", "chiseled_quartz_block"),
            Map.entry("quartz_block_lines", "quartz_pillar"),
            Map.entry("planks_oak", "oak_planks"),
            Map.entry("log_oak", "oak_log"),
            Map.entry("log_oak_top", "oak_log_top"));

    public LegacyMaterialsPack(File archive) {
        super(archive);
    }

    @Override
    public Set<String> getResourceDomains() {
        return Set.of("minecraft");
    }

    @Override
    public boolean resourceExists(ResourceLocation resource) {
        String path = path(resource);
        return path != null && super.hasResourceName(path);
    }

    @Override
    public InputStream getInputStream(ResourceLocation resource) throws IOException {
        String path = path(resource);
        if (path == null) throw new FileNotFoundException(resource.toString());
        return super.getInputStreamByName(path);
    }

    private static String path(ResourceLocation id) {
        String legacy = id.getResourcePath();
        if (!"minecraft".equals(id.getResourceDomain()) || !legacy.startsWith("textures/blocks/")) return null;
        String file = legacy.substring("textures/blocks/".length());
        int suffix = file.indexOf(".png");
        if (suffix <= 0 || !(file.endsWith(".png") || file.endsWith(".png.mcmeta"))) return null;
        String stem = file.substring(0, suffix);
        if (stem.endsWith("_n") || stem.endsWith("_s")) suffix -= 2;
        String sprite = file.substring(0, suffix);
        return "assets/minecraft/textures/block/" + VANILLA_ALIASES.getOrDefault(sprite, sprite) + file.substring(suffix);
    }
}
