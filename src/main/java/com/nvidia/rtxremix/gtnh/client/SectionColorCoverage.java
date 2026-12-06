package com.nvidia.rtxremix.gtnh.client;

import java.util.Arrays;

/** One column per entry in a camera-centered grid of 1.7.10 terrain sections. */
final class SectionColorCoverage {
    static final int SIZE = 128;
    // Low 16 bits are ready sections, high 16 bits are visible sections waiting for RTX.
    private final int[] columns = new int[SIZE * SIZE];
    private int firstX;
    private int firstZ;

    void reset(double eyeX, double eyeZ) {
        firstX = (int) Math.floor(eyeX / 16) - SIZE / 2;
        firstZ = (int) Math.floor(eyeZ / 16) - SIZE / 2;
        Arrays.fill(columns, 0);
    }

    void mark(int blockX, int blockY, int blockZ, boolean ready) {
        int x = (blockX >> 4) - firstX, y = blockY >> 4, z = (blockZ >> 4) - firstZ;
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= 16) return;
        columns[z * SIZE + x] |= 1 << (ready ? y : y + 16);
    }

    boolean ready(int blockX, int blockY, int blockZ) {
        int x = (blockX >> 4) - firstX, y = blockY >> 4, z = (blockZ >> 4) - firstZ;
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= 16) return false;
        int mask = (1 << y) | (1 << (y + 16));
        return (columns[z * SIZE + x] & mask) == (1 << y);
    }

    int[] columns() { return columns; }
    int firstX() { return firstX; }
    int firstZ() { return firstZ; }
}
