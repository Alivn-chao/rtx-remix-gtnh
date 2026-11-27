package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.RemixAPI;

/**
 * Verified native translucent material capabilities for the pinned RTX Remix C API and JNI bridge.
 *
 * <p>Do not assume runtime features that are not exposed by the pinned C header ({@code remix_c.h})
 * and JNI bridge ({@code remixbridge.cpp}). Each flag reflects what can actually be marshaled
 * through {@link com.nvidia.rtxremix.MaterialInfo} and {@link com.nvidia.rtxremix.MaterialInfoTranslucentEXT}.
 */
public record TranslucentRuntimeCapabilities(
        int apiMajor,
        int apiMinor,
        int apiPatch,
        boolean refractiveIndex,
        boolean transmittanceColor,
        boolean transmittanceMeasurementDistance,
        boolean transmittanceTexture,
        boolean thinWalledMode,
        boolean diffuseOverlayLayer,
        boolean surfaceNormalMap,
        boolean emissiveOverlay,
        boolean roughTransmission) {

    /**
     * Capabilities verified against pinned NVIDIA {@code v0.1.1} ({@code 7d2ba9f}),
     * C API {@code 0.16.1}, and {@code minecraft-rtx2-a00da12a-win64-release}.
     *
     * <p>Specifically, {@code remixapi_MaterialInfoTranslucentEXT} exposes:
     * {@code transmittanceTexture}, {@code refractiveIndex}, {@code transmittanceColor},
     * {@code transmittanceMeasurementDistance}, {@code thinWallThickness_hasvalue/value},
     * and {@code useDiffuseLayer}. It does <em>not</em> expose a roughness constant or
     * roughness texture for rough dielectric transmission.
     */
    public static final TranslucentRuntimeCapabilities PINNED_0_16_1 = new TranslucentRuntimeCapabilities(
            RemixAPI.VERSION_MAJOR,
            RemixAPI.VERSION_MINOR,
            RemixAPI.VERSION_PATCH,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            false);

    public static TranslucentRuntimeCapabilities current() {
        return PINNED_0_16_1;
    }

    public String apiVersionString() {
        return apiMajor + "." + apiMinor + "." + apiPatch;
    }
}
