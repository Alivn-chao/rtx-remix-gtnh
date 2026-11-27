package com.nvidia.rtxremix.core;

/**
 * Fallback strategy when a translucent surface cannot be submitted to the native
 * physical transmission path (for example, CTM sprite mismatch, custom ISBRH/TESR,
 * missing depth coverage, or disabled physical glass).
 */
public enum TranslucentFallbackPolicy {
    /** Retain host OpenGL rasterization and mark the surface in the translucent fallback mask. */
    HOST_RASTER,

    /** Downgrade to standard non-physical alpha blending via {@link EntitySurface}. */
    ALPHA_BLEND,

    /** Downgrade to alpha-tested cutout (used for pass-0 clear glass when physical glass is disabled). */
    CUTOUT
}
