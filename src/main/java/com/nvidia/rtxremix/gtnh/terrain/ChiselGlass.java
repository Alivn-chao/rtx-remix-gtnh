package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;

import java.util.List;

/** Chisel stained glass cubes and connected panes pack multiple styles and dyes per block. */
final class ChiselGlass {
    static final List<String> BLOCKS = List.of("chisel:stained_glass_white", "chisel:stained_glass_yellow",
            "chisel:stained_glass_lightgray", "chisel:stained_glass_brown", "chisel:stained_glass_forestry");
    static final String BLOCK_CLASS = "team.chisel.block.BlockCarvableGlass";
    static final List<Layer> STYLES = List.of(Layer.CHISEL_BUBBLE_GLASS, Layer.CHISEL_PANEL_GLASS,
            Layer.CHISEL_FANCY_GLASS, Layer.CHISEL_BORDERLESS_GLASS, Layer.CHISEL_FORESTRY_GLASS);
    static final int FORESTRY = 4;

    // Features.GLASS_STAINED_PANE packs 6 styles (0..5) per dye and 2 dyes (0..5, 8..13) per block.
    static final List<String> PANE_BLOCKS = List.of(
            "chisel:stained_glass_pane_white", "chisel:stained_glass_pane_magenta",
            "chisel:stained_glass_pane_yellow", "chisel:stained_glass_pane_pink",
            "chisel:stained_glass_pane_lightgray", "chisel:stained_glass_pane_purple",
            "chisel:stained_glass_pane_brown", "chisel:stained_glass_pane_red");
    static final String PANE_CLASS = "team.chisel.block.BlockCarvablePane";
    static final int PANE_STYLES = 6;

    private ChiselGlass() {}

    static Layer layer(int family, int meta) { return STYLES.get(family == FORESTRY ? FORESTRY : meta & 3); }

    static int dye(int family, int meta) { return family == FORESTRY ? meta & 15 : family * 4 + (meta & 15) / 4; }

    static boolean isValidPaneMeta(int meta) { return (meta & 7) < PANE_STYLES; }

    static int paneDye(int family, int meta) { return family * 2 + ((meta & 15) >= 8 ? 1 : 0); }
}
