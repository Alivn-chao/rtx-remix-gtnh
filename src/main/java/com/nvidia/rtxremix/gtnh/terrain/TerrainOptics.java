package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import com.nvidia.rtxremix.core.TranslucentSurface;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import com.nvidia.rtxremix.gtnh.terrain.TranslucentMaterialRegistry.GeometryKind;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/** Optical rules shared by capture and the atlas for the lifetime of a terrain build. */
public final class TerrainOptics {
    private final TranslucentMaterialRegistry registry;
    private final boolean glass;
    private final boolean pane;
    private final boolean ice;
    private final boolean[] water = new boolean[16];
    private final boolean[] flowingWater = new boolean[16];
    private final boolean[] stainedGlass = new boolean[16];
    private final boolean[] stainedPanes = new boolean[16];

    TerrainOptics(TranslucentMaterialRegistry registry) {
        this.registry = registry;
        glass = supports("minecraft:glass", 0, Layer.CLEAR_GLASS, GeometryKind.FULL_CUBE, 0);
        pane = supports("minecraft:glass_pane", 0, Layer.CLEAR_GLASS_PANE, GeometryKind.CONNECTED_PANE, 0);
        ice = supports("minecraft:ice", 0, Layer.ICE, GeometryKind.FULL_CUBE, 1);
        for (int meta = 0; meta < stainedGlass.length; meta++) {
            stainedGlass[meta] = supports("minecraft:stained_glass", meta, Layer.STAINED_GLASS, GeometryKind.FULL_CUBE, 1);
            stainedPanes[meta] = supports("minecraft:stained_glass_pane", meta, Layer.STAINED_GLASS_PANE, GeometryKind.CONNECTED_PANE, 1);
            water[meta] = supports("minecraft:water", meta, Layer.WATER, GeometryKind.FLUID_SURFACE, 1);
            flowingWater[meta] = supports("minecraft:flowing_water", meta, Layer.WATER, GeometryKind.FLUID_SURFACE, 1);
        }
    }

    boolean supports(String block, int meta, Layer layer, GeometryKind geometry, int pass) {
        var match = registry.resolve(block, meta);
        if (match == null || !match.isEligibleForNativeCapture() || match.expectedRenderPass() != pass
                || match.geometryKind() != geometry) return false;
        String id = layer.profileId();
        return id.equals(match.profile().id()) || (geometry == GeometryKind.CONNECTED_PANE
                && registry.usesThinWallGlassPanes() && (id + ":thin").equals(match.profile().id()));
    }

    TranslucentMaterialProfile volumeProfile(Layer layer) {
        var profile = registry.profile(layer.profileId());
        if (profile.materialClass() == MaterialClass.PHYSICAL_TRANSLUCENT) return profile;
        // The captured topology has separate entry and exit surfaces, including the connected panes.
        var surface = profile.surface();
        var volume = new TranslucentSurface(surface.refractiveIndex(), surface.red(), surface.green(), surface.blue(),
                surface.measurementDistance(), 0f, surface.diffuseLayer());
        return new TranslucentMaterialProfile(profile.id(), MaterialClass.PHYSICAL_TRANSLUCENT, volume,
                profile.sampleAtlasTransmittance(), profile.sampleAtlasNormal(), profile.sampleAtlasEmission(),
                profile.requestedRoughness(), profile.filterMode(), profile.fallbackPolicy());
    }

    public boolean waterEnabled(Block block, int meta) {
        return block == Blocks.water ? water[meta] : block == Blocks.flowing_water && flowingWater[meta];
    }

    public Layer glassLayer(Block block, int meta) {
        if (block == Blocks.glass) return glass ? Layer.CLEAR_GLASS : Layer.HOST_CUTOUT;
        if (block == Blocks.glass_pane) return pane ? Layer.CLEAR_GLASS_PANE : Layer.HOST_CUTOUT;
        if (block == Blocks.ice) return ice ? Layer.ICE : null;
        if (block == Blocks.stained_glass) return stainedGlass[meta] ? Layer.STAINED_GLASS : null;
        if (block == Blocks.stained_glass_pane) return stainedPanes[meta] ? Layer.STAINED_GLASS_PANE : null;
        return null;
    }
}
