package com.nvidia.rtxremix.core;

import java.util.function.BooleanSupplier;

/** Position and lifetime supplied by a loader's render section. */
public record TerrainSection(int x, int y, int z, Object owner, BooleanSupplier discarded) {
    public long key() {
        return ((long) x & 0x3ffffffL) << 38 | ((long) z & 0x3ffffffL) << 12 | (y & 0xfffL);
    }

    public boolean isDisposed() { return discarded.getAsBoolean(); }

    double distanceSquared(double x, double y, double z) {
        double dx = this.x + 8 - x;
        double dy = this.y + 8 - y;
        double dz = this.z + 8 - z;
        return dx * dx + dy * dy + dz * dz;
    }
}
