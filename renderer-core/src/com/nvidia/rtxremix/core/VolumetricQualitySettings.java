/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 RTX Remix for Minecraft Community Edition contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.function.BiConsumer;

/**
 * Resolution of the Remix volumetric froxel grid, which decides how sharp
 * sun shafts, beacon beams, and volumetric fog edges are.
 *
 * <p>Ported from upstream Community Edition {@code VolumetricQualitySettings}.</p>
 */
public final class VolumetricQualitySettings {
    public static final int STANDARD = 0;
    public static final int HIGH = 1;
    public static final int ULTRA = 2;
    public static final int DEFAULT_QUALITY = HIGH;

    public static final String GRID_SCALE_KEY = "rtx.volumetrics.froxelGridResolutionScale";
    public static final String DEPTH_SLICES_KEY = "rtx.volumetrics.froxelDepthSlices";
    public static final String RIS_SAMPLES_KEY = "rtx.volumetrics.initialRISSampleCount";

    private final BiConsumer<String, String> configWriter;
    private int quality = DEFAULT_QUALITY;
    private boolean rejected;

    public VolumetricQualitySettings(BiConsumer<String, String> configWriter) {
        this.configWriter = configWriter;
    }

    public int getQuality() {
        return quality;
    }

    public void setQuality(int value) {
        quality = Math.max(STANDARD, Math.min(ULTRA, value));
        apply();
    }

    /** Reapplies after a graphics preset overwrote the froxel options. */
    public void reapply() {
        apply();
    }

    public boolean wasRejected() {
        return rejected;
    }

    private void apply() {
        write(GRID_SCALE_KEY, gridScale(quality));
        write(DEPTH_SLICES_KEY, depthSlices(quality));
        write(RIS_SAMPLES_KEY, risSamples(quality));
    }

    private void write(String key, int value) {
        try {
            configWriter.accept(key, Integer.toString(value));
        } catch (RuntimeException ignored) {
            rejected = true;
        }
    }

    /** Pixels per froxel; Remix default is 16. */
    public static int gridScale(int quality) {
        return switch (quality) {
            case HIGH -> 12;
            case ULTRA -> 8;
            default -> 16;
        };
    }

    /** Depth slices out to froxel distance; Remix default is 48. */
    public static int depthSlices(int quality) {
        return quality == STANDARD ? 48 : 64;
    }

    /** Light candidates per froxel; Remix default is 8. */
    public static int risSamples(int quality) {
        return quality == ULTRA ? 16 : 8;
    }
}
