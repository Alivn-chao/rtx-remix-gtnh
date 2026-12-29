/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/** Named fixed-camera still shot (position, view angles, dimension, time of day, and FOV). */
public record StillShot(
        String name,
        int dimensionId,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        long timeOfDay,
        float fov) {
    public StillShot {
        CameraNames.requireValid(name);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(fov)) {
            throw new IllegalArgumentException("StillShot coordinates, angles, and FOV must be finite");
        }
        pitch = Math.max(-90f, Math.min(90f, pitch));
        fov = Math.max(10f, Math.min(150f, fov));
        timeOfDay = Math.floorMod(timeOfDay, 24000L);
    }
}
