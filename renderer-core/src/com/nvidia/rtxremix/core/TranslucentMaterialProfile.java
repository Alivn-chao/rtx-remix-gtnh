package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;

import java.util.Objects;

/**
 * Reusable, validated description of a physical translucent material profile.
 *
 * <p>Wraps {@link TranslucentSurface} with texture binding policy (atlas transmittance vs.
 * constant clear transmission with diffuse frame overlay), normal/emissive bindings,
 * forward-compatible roughness metadata, and fallback policy.
 */
public record TranslucentMaterialProfile(
        String id,
        MaterialClass materialClass,
        TranslucentSurface surface,
        boolean sampleAtlasTransmittance,
        boolean sampleAtlasNormal,
        boolean sampleAtlasEmission,
        float requestedRoughness,
        int filterMode,
        TranslucentFallbackPolicy fallbackPolicy) {

    /** Standard air index of refraction at STP. */
    public static final float AIR_IOR = 1.0f;
    /** Soda-lime / architectural glass index of refraction. */
    public static final float GLASS_IOR = 1.50f;
    /** Borosilicate (Pyrex / Borofloat) laboratory glass index of refraction. */
    public static final float BOROSILICATE_IOR = 1.47f;
    /** Fused quartz / silica glass index of refraction. */
    public static final float QUARTZ_GLASS_IOR = 1.544f;
    /** Liquid water index of refraction. */
    public static final float WATER_IOR = 1.33f;
    /** Water ice index of refraction. */
    public static final float ICE_IOR = 1.31f;
    /** Heavy crude oil index of refraction (asphaltic petroleum range ~1.48-1.58). */
    public static final float CRUDE_OIL_IOR = 1.55f;

    public TranslucentMaterialProfile {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Translucent material profile id must not be blank");
        }
        Objects.requireNonNull(materialClass, "materialClass");
        Objects.requireNonNull(surface, "surface");
        Objects.requireNonNull(fallbackPolicy, "fallbackPolicy");
        if (!materialClass.isPhysicalTranslucent()) {
            throw new IllegalArgumentException("Profile requires a physical translucent MaterialClass: " + materialClass);
        }
        if (materialClass == MaterialClass.THIN_TRANSLUCENT && surface.thinWallThickness() <= 0f) {
            throw new IllegalArgumentException("THIN_TRANSLUCENT profile requires thinWallThickness > 0");
        }
        if (materialClass == MaterialClass.PHYSICAL_TRANSLUCENT && surface.thinWallThickness() > 0f) {
            throw new IllegalArgumentException("Volumetric PHYSICAL_TRANSLUCENT profile must use thinWallThickness == 0");
        }
        if (!Float.isFinite(requestedRoughness) || requestedRoughness < 0f || requestedRoughness > 1f) {
            throw new IllegalArgumentException("requestedRoughness must be within [0, 1]: " + requestedRoughness);
        }
        if (filterMode != 0 && filterMode != 1) {
            throw new IllegalArgumentException("filterMode must be 0 (nearest) or 1 (linear): " + filterMode);
        }
    }

    /**
     * Builds the native {@link MaterialInfo} for the pinned C API 0.16.1 runtime.
     *
     * <p>When {@link #sampleAtlasTransmittance()} is {@code false} (e.g. clear glass with a
     * diffuse frame overlay or procedural water), {@code transmittanceTexture} is set to {@code 0}
     * so alpha-0 texels in the color atlas cannot darken transmission.
     */
    public MaterialInfo toMaterialInfo(long hash, long albedoTexture, long normalTexture,
            long emissiveTexture, float emissiveIntensity) {
        long transmittanceHandle = sampleAtlasTransmittance ? albedoTexture : 0L;
        var builder = MaterialInfo.builder()
                .hash(hash)
                .albedoTexture(albedoTexture)
                .filterMode(filterMode)
                .translucentExt(surface.nativeExtension(transmittanceHandle));
        if (sampleAtlasNormal && normalTexture != 0L) {
            builder.normalTexture(normalTexture);
        }
        if (sampleAtlasEmission && emissiveTexture != 0L && emissiveIntensity > 0f) {
            builder.emissiveTexture(emissiveTexture).emissiveIntensity(emissiveIntensity);
        }
        return builder.build();
    }

    /**
     * Whether this profile follows NVIDIA's clear-glass diffuse overlay pattern:
     * constant near-clear volumetric transmission with the block texture composited
     * as an alpha-blended diffuse frame on top.
     */
    public boolean isClearDiffuseOverlay() {
        return surface.diffuseLayer() && !sampleAtlasTransmittance;
    }

    /**
     * Whether {@link #requestedRoughness()} is actually applied by the given runtime.
     * On pinned C API 0.16.1, rough transmission is unsupported and returns {@code false}.
     */
    public boolean appliesRoughness(TranslucentRuntimeCapabilities capabilities) {
        return requestedRoughness > 0f && capabilities.roughTransmission();
    }

    /**
     * Returns a thin-walled variant of this profile for single-sheet or fallback thin geometry.
     */
    public TranslucentMaterialProfile asThinWall(String thinId, float thickness) {
        var thinSurface = new TranslucentSurface(
                surface.refractiveIndex(),
                surface.red(), surface.green(), surface.blue(),
                surface.measurementDistance(),
                thickness,
                surface.diffuseLayer());
        return new TranslucentMaterialProfile(
                thinId,
                MaterialClass.THIN_TRANSLUCENT,
                thinSurface,
                sampleAtlasTransmittance,
                sampleAtlasNormal,
                sampleAtlasEmission,
                requestedRoughness,
                filterMode,
                fallbackPolicy);
    }

    /**
     * Evaluates Beer-Lambert spectral transmittance for one channel after traversing {@code pathLength} blocks:
     * {@code T(d) = c^(d / d_0)}.
     */
    public static float beerLambert(float transmittanceColor, float measurementDistance, float pathLength) {
        if (!Float.isFinite(transmittanceColor) || transmittanceColor < 0f || transmittanceColor > 1f
                || !Float.isFinite(measurementDistance) || measurementDistance <= 0f
                || !Float.isFinite(pathLength) || pathLength < 0f) {
            throw new IllegalArgumentException("Invalid Beer-Lambert parameters");
        }
        if (pathLength == 0f || transmittanceColor == 1f) return 1f;
        if (transmittanceColor == 0f) return 0f;
        return (float) Math.pow(transmittanceColor, pathLength / measurementDistance);
    }

    /**
     * Evaluates Beer-Lambert transmittance of this profile's base color for a given optical path length.
     */
    public float[] transmittanceOverDistance(float pathLength) {
        return new float[] {
                beerLambert(surface.red(), surface.measurementDistance(), pathLength),
                beerLambert(surface.green(), surface.measurementDistance(), pathLength),
                beerLambert(surface.blue(), surface.measurementDistance(), pathLength)
        };
    }

    /**
     * Exact unpolarized dielectric Fresnel reflectance for an interface from {@code iorFrom}
     * to {@code iorTo} at incident cosine {@code cosThetaI} in {@code [0, 1]}.
     * Returns {@code 1.0f} under total internal reflection.
     */
    public static float fresnelDielectric(float iorFrom, float iorTo, float cosThetaI) {
        if (!Float.isFinite(iorFrom) || iorFrom < 1f || !Float.isFinite(iorTo) || iorTo < 1f
                || !Float.isFinite(cosThetaI) || cosThetaI < 0f || cosThetaI > 1f) {
            throw new IllegalArgumentException("Invalid Fresnel parameters");
        }
        double eta = (double) iorFrom / iorTo;
        double sin2I = Math.max(0.0, 1.0 - (double) cosThetaI * cosThetaI);
        double sin2T = eta * eta * sin2I;
        if (sin2T >= 1.0) return 1.0f; // Total internal reflection
        double cosT = Math.sqrt(Math.max(0.0, 1.0 - sin2T));
        double rs = (iorFrom * cosThetaI - iorTo * cosT) / (iorFrom * cosThetaI + iorTo * cosT);
        double rp = (iorTo * cosThetaI - iorFrom * cosT) / (iorTo * cosThetaI + iorFrom * cosT);
        return (float) (0.5 * (rs * rs + rp * rp));
    }

    /**
     * Critical angle in degrees for total internal reflection from a denser medium {@code iorFrom}
     * to a rarer medium {@code iorTo}, or {@link Float#NaN} when {@code iorFrom <= iorTo}.
     */
    public static float criticalAngleDegrees(float iorFrom, float iorTo) {
        if (iorFrom <= iorTo || iorTo < 1f) return Float.NaN;
        return (float) Math.toDegrees(Math.asin(iorTo / iorFrom));
    }

    /** Converts an sRGB channel in {@code [0, 1]} to linear optical radiance/transmittance. */
    public static float srgbToLinear(float srgb) {
        if (!Float.isFinite(srgb) || srgb < 0f || srgb > 1f) {
            throw new IllegalArgumentException("sRGB channel out of range [0, 1]: " + srgb);
        }
        return srgb <= 0.04045f ? srgb / 12.92f : (float) Math.pow((srgb + 0.055) / 1.055, 2.4);
    }

    /** Converts a linear optical channel in {@code [0, 1]} to sRGB. */
    public static float linearToSrgb(float linear) {
        if (!Float.isFinite(linear) || linear < 0f || linear > 1f) {
            throw new IllegalArgumentException("Linear channel out of range [0, 1]: " + linear);
        }
        return linear <= 0.0031308f ? linear * 12.92f : (float) (1.055 * Math.pow(linear, 1.0 / 2.4) - 0.055);
    }
}
