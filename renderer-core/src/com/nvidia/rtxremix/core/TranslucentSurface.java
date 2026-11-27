package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfoTranslucentEXT;

/** Optical properties supported by the pinned native translucent-material interface. */
public record TranslucentSurface(float refractiveIndex, float red, float green, float blue,
                                 float measurementDistance, float thinWallThickness, boolean diffuseLayer) {
    public TranslucentSurface {
        if (!Float.isFinite(refractiveIndex) || refractiveIndex < 1f
                || !isTransmission(red) || !isTransmission(green) || !isTransmission(blue)
                || !Float.isFinite(measurementDistance) || measurementDistance <= 0f
                || !Float.isFinite(thinWallThickness) || thinWallThickness < 0f) {
            throw new IllegalArgumentException("Invalid physical transmission parameters");
        }
    }

    public MaterialInfoTranslucentEXT nativeExtension(long transmittanceTexture) {
        var material = MaterialInfoTranslucentEXT.builder().refractiveIndex(refractiveIndex)
                .transmittanceColor(red, green, blue).transmittanceMeasurementDistance(measurementDistance)
                .transmittanceTexture(transmittanceTexture).useDiffuseLayer(diffuseLayer);
        if (thinWallThickness > 0f) material.thinWall(thinWallThickness);
        return material.build();
    }

    private static boolean isTransmission(float value) { return value >= 0f && value <= 1f; }
}
