package com.nvidia.rtxremix.core;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Position and lifetime supplied by a loader's render section. */
public record TerrainSection(int x, int y, int z, Object owner, BooleanSupplier discarded, boolean opaqueComplete,
                             boolean translucentComplete) {
    @FunctionalInterface
    public interface OpaqueCoverage {
        boolean covers(int x, int y, int z, Object owner, int buildTime);
    }

    /** A true result certifies a recognized pass visited in full, including an empty pass. */
    @FunctionalInterface
    public interface TranslucentDraw {
        boolean visit(Predicate<Build> visitor);
    }

    public TerrainSection(int x, int y, int z, Object owner, BooleanSupplier discarded) {
        this(x, y, z, owner, discarded, false);
    }

    public TerrainSection(int x, int y, int z, Object owner, BooleanSupplier discarded, boolean opaqueComplete) {
        this(x, y, z, owner, discarded, opaqueComplete, false);
    }

    public record Build(int x, int y, int z, Object owner, int version) {}

    public long key() { return key(x, y, z); }

    static long key(int x, int y, int z) {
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
