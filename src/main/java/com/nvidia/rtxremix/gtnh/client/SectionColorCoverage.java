package com.nvidia.rtxremix.gtnh.client;

import java.util.Arrays;

/** One column per entry in a camera-centered grid of 1.7.10 terrain sections. */
final class SectionColorCoverage {
    static final int SIZE = 128;
    private final short[] columns = new short[SIZE * SIZE];
    private int firstX;
    private int firstZ;
    private boolean empty;

    void reset(double eyeX, double eyeZ) {
        firstX = (int) Math.floor(eyeX / 16) - SIZE / 2;
        firstZ = (int) Math.floor(eyeZ / 16) - SIZE / 2;
        Arrays.fill(columns, (short) 0);
        empty = true;
    }

    void mark(int blockX, int blockY, int blockZ) {
        int x = (blockX >> 4) - firstX, y = blockY >> 4, z = (blockZ >> 4) - firstZ;
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= 16) return;
        columns[z * SIZE + x] |= (short) (1 << y);
        empty = false;
    }

    boolean isEmpty() { return empty; }
    short[] columns() { return columns; }
    int firstX() { return firstX; }
    int firstZ() { return firstZ; }
}
