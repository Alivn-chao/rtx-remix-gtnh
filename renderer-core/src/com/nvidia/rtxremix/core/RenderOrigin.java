/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.ErrorCode;

/**
 * Coordinates the Remix scene world origin on a 512-block grid using
 * {@code remixapi_SetWorldOrigin} (C API 0.18+/0.19.0), matching upstream
 * commit {@code 40b5ca4}.
 *
 * <p>Calling {@code SetWorldOrigin} at the start of a frame shifts all retained
 * instances, lights, and temporal denoiser/DLSS history inside the runtime so
 * crossing a grid boundary produces zero flash and preserves double-precision
 * placement even millions of blocks from world zero.</p>
 */
public final class RenderOrigin {
    public static final int GRID = 512;

    @FunctionalInterface
    public interface Mover {
        /**
         * Calls {@code api.setWorldOrigin(x, y, z)} and returns {@link ErrorCode#SUCCESS}
         * or the Remix error code if the runtime refused the move.
         */
        int move(double x, double y, double z);
    }

    private final Mover mover;
    private boolean enabled;
    private boolean refused;
    private Object world;
    private int x;
    private int y;
    private int z;
    private int moveCount;

    public RenderOrigin(Mover mover) {
        this(mover, Boolean.parseBoolean(System.getProperty("rtxremix.renderOrigin", "true")));
    }

    public RenderOrigin(Mover mover, boolean enabled) {
        this.mover = mover;
        this.enabled = enabled;
    }

    /**
     * Moves the origin to the camera's nearest {@link #GRID} multiple when a new
     * world is entered or the camera exceeds {@link #GRID} blocks from the
     * current origin on any axis. Must be called before anything of the frame
     * is submitted to Remix.
     */
    public boolean update(Object currentWorld, double cameraX, double cameraY, double cameraZ) {
        boolean newWorld = currentWorld != this.world;
        this.world = currentWorld;
        if (!enabled || (!newWorld && near(cameraX, cameraY, cameraZ))) {
            return false;
        }
        int newX = snap(cameraX);
        int newY = snap(cameraY);
        int newZ = snap(cameraZ);
        if (newX == x && newY == y && newZ == z) {
            return false;
        }
        int result = mover.move(newX, newY, newZ);
        if (result != ErrorCode.SUCCESS) {
            enabled = false;
            refused = true;
            return false;
        }
        x = newX;
        y = newY;
        z = newZ;
        moveCount++;
        return true;
    }

    public void reset() {
        world = null;
    }

    public int x() { return x; }
    public int y() { return y; }
    public int z() { return z; }
    public boolean enabled() { return enabled; }
    public boolean refused() { return refused; }
    public int moveCount() { return moveCount; }

    public float relativeX(double worldX) { return (float) (worldX - x); }
    public float relativeY(double worldY) { return (float) (worldY - y); }
    public float relativeZ(double worldZ) { return (float) (worldZ - z); }

    public static int snap(double coordinate) {
        return (int) Math.floor(coordinate / GRID + 0.5) * GRID;
    }

    private boolean near(double cameraX, double cameraY, double cameraZ) {
        return Math.abs(cameraX - x) <= GRID
                && Math.abs(cameraY - y) <= GRID
                && Math.abs(cameraZ - z) <= GRID;
    }
}
