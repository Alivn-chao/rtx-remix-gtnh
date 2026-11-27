package com.nvidia.rtxremix.core;

/**
 * Optical surface classification used to route terrain, entity, and modded geometry
 * between opaque PBR, alpha-tested cutout, non-physical alpha blend, and native
 * path-traced dielectric transmission.
 */
public enum MaterialClass {
    /** Standard opaque PBR surface using {@code MaterialInfoOpaqueEXT}. */
    OPAQUE,

    /** Alpha-tested opaque surface (leaves, grates, foliage) with binary alpha discard. */
    CUTOUT,

    /** Non-physical raster or instance alpha blending ({@code EntitySurface} / decals). */
    ALPHA_BLEND,

    /**
     * Volumetric physical dielectric ({@code MaterialInfoTranslucentEXT}, {@code thinWallThickness_hasvalue == 0}).
     * Requires closed entry/exit surfaces so the path tracer measures real propagation distance.
     */
    PHYSICAL_TRANSLUCENT,

    /**
     * Thin-walled physical dielectric ({@code MaterialInfoTranslucentEXT}, {@code thinWallThickness_hasvalue == 1}).
     * Supported by the pinned C API 0.16.1 runtime for single-sheet translucent surfaces.
     */
    THIN_TRANSLUCENT;

    public boolean isPhysicalTranslucent() {
        return this == PHYSICAL_TRANSLUCENT || this == THIN_TRANSLUCENT;
    }

    public boolean requiresClosedVolume() {
        return this == PHYSICAL_TRANSLUCENT;
    }

    public boolean usesThinWall() {
        return this == THIN_TRANSLUCENT;
    }
}
