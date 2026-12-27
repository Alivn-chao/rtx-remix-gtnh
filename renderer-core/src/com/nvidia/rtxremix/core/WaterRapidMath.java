package com.nvidia.rtxremix.core;

/**
 * Pure math and per-tick budget helpers for procedural water-rapids foam and mist
 * particle spawning, matching upstream {@code WaterRapidParticleSpawner}.
 */
public final class WaterRapidMath {
    public static final int NEAR_ATTEMPTS = 192;
    public static final int FAR_ATTEMPTS = 96;
    public static final int DEFAULT_SPAWN_BUDGET_PER_TICK = 64;
    public static final int NEAR_RADIUS = 16;
    public static final int FAR_RADIUS = 32;
    public static final double MIN_FLOW_SPEED_SQUARED = 1.0E-4;
    public static final double BASE_SPEED = 0.17;
    public static final double VERTICAL_BASE_SPEED = 0.28;
    public static final double VERTICAL_DOWNWARD_SPEED = 0.24;
    public static final double JITTER_SPEED = 0.04;
    public static final double MIN_HORIZONTAL_FLOW_SQUARED = 0.02;
    public static final double MIN_VERTICAL_COLUMN_HORIZONTAL_SQUARED = 0.01;
    public static final double VERTICAL_COLUMN_SURFACE_RADIUS = 0.42;
    public static final double VERTICAL_COLUMN_OUTWARD_SPEED = 0.055;
    public static final int DEFAULT_WATER_COLOR_RGB = 0x3F76E4;

    private WaterRapidMath() {}

    public static float brightenTowardFoam(float channel) {
        return clamp(channel * 1.25f + 0.28f, 0.0f, 1.0f);
    }

    public static float[] foamColorFromRgb(int rgb) {
        float r = ((rgb >> 16) & 0xFF) / 255.0f;
        float g = ((rgb >> 8) & 0xFF) / 255.0f;
        float b = (rgb & 0xFF) / 255.0f;
        return new float[] {
                brightenTowardFoam(r),
                brightenTowardFoam(g),
                brightenTowardFoam(b)
        };
    }

    public static boolean isVerticalColumn(boolean falling, boolean waterBelow, double flowX, double flowZ) {
        if (!falling || !waterBelow) return false;
        return flowX * flowX + flowZ * flowZ < MIN_VERTICAL_COLUMN_HORIZONTAL_SQUARED;
    }

    public static int foamBurstCount(boolean verticalColumn, boolean falling, int random01) {
        if (verticalColumn) return 6;
        if (falling) return 4;
        return 2 + (random01 & 1);
    }

    public static int dotCountPerFoam(boolean falling) {
        return falling ? 3 : 2;
    }

    public static double spawnCoord(int blockCoord, double flowComponent, double rand01) {
        double center = 0.5 + flowComponent * 0.32 + (rand01 - 0.5) * 0.55;
        return blockCoord + clamp(center, 0.08, 0.92);
    }

    public static int downstreamOffset(double component, double horizontalLength) {
        if (!(horizontalLength > 0.0)) return 0;
        return (int) Math.floor(component / horizontalLength + 0.5);
    }

    public static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    public static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    public static final class SpawnBudget {
        private int remaining;

        public SpawnBudget(int limit) {
            this.remaining = Math.max(0, limit);
        }

        public boolean hasRemaining() {
            return remaining > 0;
        }

        public int remaining() {
            return remaining;
        }

        public boolean consume() {
            if (remaining <= 0) return false;
            remaining--;
            return true;
        }
    }
}
