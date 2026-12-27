/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Hemisphere octahedral normal encoding matching RTX Remix {@code TexturePurpose.NORMAL_OTH}
 * ({@code RG8_UNORM}) and upstream {@code water_normals.cpp}.
 *
 * <p>Remix {@code updateTextureFromMemory} rejects {@code NORMAL_DX}/{@code NORMAL_OGL}
 * handles and only accepts patches on {@code COLOR}, {@code DATA}, {@code NORMAL_OTH}, and
 * {@code HEIGHTMAP} memory textures. Encoding normals directly as {@code RG8_UNORM}
 * {@code NORMAL_OTH} enables live dynamic patching and halves normal-atlas VRAM usage.
 */
public final class OctahedralNormal {
    public static final byte FLAT_BYTE = (byte) 128;

    private OctahedralNormal() {}

    /**
     * Encodes a tangent-space normal {@code (nx, ny, nz)} into 2 unsigned bytes {@code (R, G)}
     * matching dxvk-remix octahedral hemisphere unpacking.
     */
    public static void encode(float nx, float ny, float nz, byte[] out, int offset) {
        float z = Math.max(0.0f, nz);
        float len = (float) Math.sqrt(nx * nx + ny * ny + z * z);
        if (len < 1e-6f) {
            out[offset] = FLAT_BYTE;
            out[offset + 1] = FLAT_BYTE;
            return;
        }
        float invLen = 1.0f / len;
        float ux = nx * invLen;
        float uy = ny * invLen;
        float uz = z * invLen;

        float l1 = Math.abs(ux) + Math.abs(uy) + uz;
        float px = ux / l1;
        float py = uy / l1;
        float r = (px + py) * 0.5f + 0.5f;
        float g = (px - py) * 0.5f + 0.5f;
        out[offset] = toUnormByte(r);
        out[offset + 1] = toUnormByte(g);
    }

    /**
     * Converts a DirectX/LabPBR normal texel {@code (r, g, b)} in {@code [0..255]}
     * into hemisphere octahedral {@code (R, G)} bytes.
     */
    public static void fromDxNormal(int rByte, int gByte, int bByte, byte[] out, int offset) {
        float nx = (rByte & 0xFF) / 127.5f - 1.0f;
        float ny = (gByte & 0xFF) / 127.5f - 1.0f;
        float nz = bByte >= 0 ? Math.max(0.0f, (bByte & 0xFF) / 127.5f - 1.0f)
                : (float) Math.sqrt(Math.max(0.0f, 1.0f - nx * nx - ny * ny));
        encode(nx, ny, nz, out, offset);
    }

    /** Inverse octahedral hemisphere decode for verification and testing. */
    public static void decode(int rByte, int gByte, float[] out3) {
        float r = (rByte & 0xFF) / 255.0f;
        float g = (gByte & 0xFF) / 255.0f;
        float a = r * 2.0f - 1.0f; // px + py
        float b = g * 2.0f - 1.0f; // px - py
        float px = (a + b) * 0.5f;
        float py = (a - b) * 0.5f;
        float pz = 1.0f - Math.abs(px) - Math.abs(py);
        float len = (float) Math.sqrt(px * px + py * py + pz * pz);
        if (len < 1e-6f) {
            out3[0] = 0f;
            out3[1] = 0f;
            out3[2] = 1f;
            return;
        }
        out3[0] = px / len;
        out3[1] = py / len;
        out3[2] = pz / len;
    }

    /**
     * Converts a scalar height map into a packed {@code RG8_UNORM} octahedral normal map
     * using central differences (wrapping or clamped at borders).
     */
    public static void fromHeightMap(float[] heights, int width, int height,
            float strength, boolean wrap, byte[] rgOut) {
        for (int y = 0; y < height; y++) {
            int yUp = wrap ? Math.floorMod(y - 1, height) : Math.max(0, y - 1);
            int yDn = wrap ? Math.floorMod(y + 1, height) : Math.min(height - 1, y + 1);
            int row = y * width;
            int rowUp = yUp * width;
            int rowDn = yDn * width;
            for (int x = 0; x < width; x++) {
                int xLt = wrap ? Math.floorMod(x - 1, width) : Math.max(0, x - 1);
                int xRt = wrap ? Math.floorMod(x + 1, width) : Math.min(width - 1, x + 1);
                float dx = heights[row + xRt] - heights[row + xLt];
                float dy = heights[rowDn + x] - heights[rowUp + x];
                encode(-dx * strength, dy * strength, 1.0f, rgOut, (row + x) * 2);
            }
        }
    }

    static byte toUnormByte(float v) {
        int clamped = Math.round(Math.max(0.0f, Math.min(1.0f, v)) * 255.0f);
        return (byte) clamped;
    }
}
