package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;

import java.util.List;

/** Chisel Features.GLASS_STAINED packs four styles per dye and four dyes per block. */
final class ChiselGlass {
    static final List<String> BLOCKS = List.of("chisel:stained_glass_white", "chisel:stained_glass_yellow",
            "chisel:stained_glass_lightgray", "chisel:stained_glass_brown", "chisel:stained_glass_forestry");
    static final String BLOCK_CLASS = "team.chisel.block.BlockCarvableGlass";
    static final List<Layer> STYLES = List.of(Layer.CHISEL_BUBBLE_GLASS, Layer.CHISEL_PANEL_GLASS,
            Layer.CHISEL_FANCY_GLASS, Layer.CHISEL_BORDERLESS_GLASS, Layer.CHISEL_FORESTRY_GLASS);
    static final int FORESTRY = 4;

    private ChiselGlass() {}

    static Layer layer(int family, int meta) { return STYLES.get(family == FORESTRY ? FORESTRY : meta & 3); }

    static int dye(int family, int meta) { return family == FORESTRY ? meta & 15 : family * 4 + (meta & 15) / 4; }
}
