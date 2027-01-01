/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;

import java.nio.ByteBuffer;

/**
 * Pure-Java geometry, texture packing, and area-light color math for native RTX
 * coverage of GT-Simple-Wireless-Network ({@code gtswn}) hexagonal wireless link
 * node panels, 3D honeycomb relief walls, and floating glowing energy/quantum cubes.
 */
public final class GtswnWirelessVisualMath {
    public static final int HEX_TEX_SIZE = 64;
    public static final int HEX_TEX_PIXELS = HEX_TEX_SIZE * HEX_TEX_SIZE;
    public static final double TICKS_PER_SECOND = 20.0;
    public static final int ENERGY_OUTER_RGB = 0xFFB523;
    public static final int DYNAMO_OUTER_RGB = 0xDE4AFF;
    public static final float HEX_CAP_EMISSIVE_INTENSITY = 7.5f;
    public static final float RELIEF_WALL_EMISSIVE_INTENSITY = 5.0f;
    public static final float PARTICLE_CORE_EMISSIVE_INTENSITY = 5.5f;
    public static final float PARTICLE_HALO_EMISSIVE_INTENSITY = 3.8f;
    public static final float PARTICLE_HALO_SCALE = 1.75f;
    public static final float NODE_LIGHT_SIZE = 0.62f;
    public static final float NODE_LIGHT_NORMAL_OFFSET = 0.54f;
    public static final float NODE_LIGHT_BASE_RADIANCE = 72.0f;
    public static final float NODE_LIGHT_VOLUMETRIC_SCALE = 0.35f;

    /** ForgeDirection side (0..5) -> {nx, ny, nz, ux, uy, uz, vx, vy, vz}. */
    private static final float[][] FACE_AXES = {
            // 0 = DOWN  (0,-1,0)
            {0f, -1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f},
            // 1 = UP    (0,+1,0)
            {0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, -1f},
            // 2 = NORTH (0,0,-1)
            {0f, 0f, -1f, -1f, 0f, 0f, 0f, 1f, 0f},
            // 3 = SOUTH (0,0,+1)
            {0f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 0f},
            // 4 = WEST  (-1,0,0)
            {-1f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f},
            // 5 = EAST  (+1,0,0)
            {1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f}
    };

    /** Default per-face shading multipliers matching gtswn VoxelGeometry (D, U, N, S, W, E). */
    public static final float[] DEFAULT_CUBE_SHADE = {0.72f, 1.00f, 0.86f, 0.86f, 0.78f, 0.92f};

    private GtswnWirelessVisualMath() {}

    /**
     * Combines total world ticks and {@code partialTicks} in {@code double} precision before
     * any addition, matching NVIDIA {@code HeldItemFlame.worldTicks} and avoiding 24-bit
     * {@code float} mantissa quantization in long-running worlds (&gt; 16.7M ticks).
     */
    public static double worldTicks(long worldTime, float partialTicks) {
        return worldTime + (double) partialTicks;
    }

    /**
     * Returns continuous world animation time in seconds using the same {@code double}
     * time base for both relief-wall pulse brightness and 64x64 hex texture refreshes.
     */
    public static double worldTimeSeconds(long worldTime, float partialTicks) {
        return worldTicks(worldTime, partialTicks) / TICKS_PER_SECOND;
    }

    /** Returns {nx, ny, nz, ux, uy, uz, vx, vy, vz} for a ForgeDirection ordinal (0..5). */
    public static float[] faceAxes(int side) {
        if (side < 0 || side >= FACE_AXES.length) return FACE_AXES[3];
        return FACE_AXES[side];
    }

    /**
     * Combines GTSWN's 64x64 ARGB {@code base} and {@code glow} buffers into paired
     * RTX {@code albedoOut} (RGBA8) and {@code emissiveOut} (RGBA8) textures.
     *
     * <p>Transparent inter-cell gaps remain zero-alpha so machine casings stay crisp
     * behind the hologram, while hex borders emit steady colored glow and animated
     * pulsing cells boost strongly into the emissive channel.</p>
     *
     * @return average normalized pulse activity in [0, 1] across lit pixels
     */
    public static float packCombinedHexFrame(int[] baseArgb, int[] glowArgb, float opacity,
            ByteBuffer albedoOut, ByteBuffer emissiveOut) {
        if (baseArgb == null || glowArgb == null
                || baseArgb.length < HEX_TEX_PIXELS || glowArgb.length < HEX_TEX_PIXELS) {
            throw new IllegalArgumentException("Expected 64x64 ARGB hex buffers");
        }
        float clampedOpacity = clamp01(opacity);
        albedoOut.clear();
        emissiveOut.clear();
        double glowSum = 0.0;
        int litCount = 0;

        for (int i = 0; i < HEX_TEX_PIXELS; i++) {
            int base = baseArgb[i];
            int glow = glowArgb[i];
            float ba = ((base >>> 24) & 0xFF) * (1.0f / 255.0f) * clampedOpacity;
            float ga = ((glow >>> 24) & 0xFF) * (1.0f / 255.0f);
            if (ba <= 0.002f && ga <= 0.002f) {
                albedoOut.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
                emissiveOut.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
                continue;
            }
            float br = ((base >>> 16) & 0xFF) * (1.0f / 255.0f);
            float bg = ((base >>> 8) & 0xFF) * (1.0f / 255.0f);
            float bb = (base & 0xFF) * (1.0f / 255.0f);

            float gr = ((glow >>> 16) & 0xFF) * (1.0f / 255.0f);
            float gg = ((glow >>> 8) & 0xFF) * (1.0f / 255.0f);
            float gb = (glow & 0xFF) * (1.0f / 255.0f);

            // Composite translucent base + additive animated glow for primary albedo/alpha.
            float outA = clamp01(ba + ga * (1.0f - ba * 0.45f));
            float outR = clamp01(br * ba + gr * ga) / Math.max(0.05f, outA);
            float outG = clamp01(bg * ba + gg * ga) / Math.max(0.05f, outA);
            float outB = clamp01(bb * ba + gb * ga) / Math.max(0.05f, outA);

            albedoOut.put(toByte(outR)).put(toByte(outG)).put(toByte(outB)).put(toByte(outA));

            // Emissive map: hex borders always glow cleanly (even in daylight at 0.48 opacity),
            // while animated pulse cells drive full 100% emissive radiance for RTX bloom & reflections.
            float baseGlow = ba > 0.05f ? clamp01(ba * 0.85f + 0.10f) : ba * 0.50f;
            float emR = clamp01(br * baseGlow + gr * ga * 1.15f);
            float emG = clamp01(bg * baseGlow + gg * ga * 1.15f);
            float emB = clamp01(bb * baseGlow + gb * ga * 1.15f);
            emissiveOut.put(toByte(emR)).put(toByte(emG)).put(toByte(emB)).put((byte) 0xFF);

            glowSum += ga;
            litCount++;
        }
        albedoOut.flip();
        emissiveOut.flip();
        return litCount == 0 ? 0.0f : clamp01((float) (glowSum / litCount));
    }

    /**
     * Computes the blended RGB tint for a wireless link node's RTX rect area light,
     * combining the node's energy/dynamo outer ring color with its voltage-tier inner rings.
     */
    public static void computeNodeLightColor(boolean energy, int voltageRgb, int voltagePercent, float[] outRgb) {
        int outerRgb = energy ? ENERGY_OUTER_RGB : DYNAMO_OUTER_RGB;
        float or = ((outerRgb >>> 16) & 0xFF) * (1.0f / 255.0f);
        float og = ((outerRgb >>> 8) & 0xFF) * (1.0f / 255.0f);
        float ob = (outerRgb & 0xFF) * (1.0f / 255.0f);

        if (voltageRgb < 0 || voltagePercent <= 0) {
            outRgb[0] = or;
            outRgb[1] = og;
            outRgb[2] = ob;
            return;
        }
        float vr = ((voltageRgb >>> 16) & 0xFF) * (1.0f / 255.0f);
        float vg = ((voltageRgb >>> 8) & 0xFF) * (1.0f / 255.0f);
        float vb = (voltageRgb & 0xFF) * (1.0f / 255.0f);
        float weight = clamp01(voltagePercent / 100.0f) * 0.62f;
        float inv = 1.0f - weight;
        outRgb[0] = clamp01(or * inv + vr * weight);
        outRgb[1] = clamp01(og * inv + vg * weight);
        outRgb[2] = clamp01(ob * inv + vb * weight);
    }

    /**
     * Appends a 6-face (24-vertex, 6-quad) world-space cube to {@code out} in
     * {@link HardcodedVertex} layout.
     */
    public static void writeCubeQuads(ByteBuffer out, float cx, float cy, float cz, float radius,
            float r, float g, float b, float a, float[] faceShade) {
        float[] shade = (faceShade != null && faceShade.length >= 6) ? faceShade : DEFAULT_CUBE_SHADE;
        float x0 = cx - radius, x1 = cx + radius;
        float y0 = cy - radius, y1 = cy + radius;
        float z0 = cz - radius, z1 = cz + radius;

        // 0: DOWN (-Y)
        int c0 = packAbgr(r * shade[0], g * shade[0], b * shade[0], a);
        writeQuad(out, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, -1f, 0f, c0);
        // 1: UP (+Y)
        int c1 = packAbgr(r * shade[1], g * shade[1], b * shade[1], a);
        writeQuad(out, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0f, 1f, 0f, c1);
        // 2: NORTH (-Z)
        int c2 = packAbgr(r * shade[2], g * shade[2], b * shade[2], a);
        writeQuad(out, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0f, 0f, -1f, c2);
        // 3: SOUTH (+Z)
        int c3 = packAbgr(r * shade[3], g * shade[3], b * shade[3], a);
        writeQuad(out, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 0f, 1f, c3);
        // 4: WEST (-X)
        int c4 = packAbgr(r * shade[4], g * shade[4], b * shade[4], a);
        writeQuad(out, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1f, 0f, 0f, c4);
        // 5: EAST (+X)
        int c5 = packAbgr(r * shade[5], g * shade[5], b * shade[5], a);
        writeQuad(out, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1f, 0f, 0f, c5);
    }

    public static void writeQuad(ByteBuffer out,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float nx, float ny, float nz, int abgr) {
        writeVertex(out, x0, y0, z0, nx, ny, nz, 0f, 0f, abgr);
        writeVertex(out, x1, y1, z1, nx, ny, nz, 1f, 0f, abgr);
        writeVertex(out, x2, y2, z2, nx, ny, nz, 1f, 1f, abgr);
        writeVertex(out, x3, y3, z3, nx, ny, nz, 0f, 1f, abgr);
    }

    public static void writeVertex(ByteBuffer out, float x, float y, float z,
            float nx, float ny, float nz, float u, float v, int abgr) {
        int base = out.position();
        out.putFloat(base, x);
        out.putFloat(base + 4, y);
        out.putFloat(base + 8, z);
        out.putFloat(base + 12, nx);
        out.putFloat(base + 16, ny);
        out.putFloat(base + 20, nz);
        out.putFloat(base + 24, u);
        out.putFloat(base + 28, v);
        out.putInt(base + 32, abgr);
        out.putInt(base + 36, 0);
        out.putInt(base + 40, 0);
        out.putInt(base + 44, 0);
        out.putInt(base + 48, 0);
        out.putInt(base + 52, 0);
        out.putInt(base + 56, 0);
        out.putInt(base + 60, 0);
        out.position(base + HardcodedVertex.STRIDE);
    }

    public static int packAbgr(float r, float g, float b, float a) {
        int ri = Math.round(clamp01(r) * 255.0f);
        int gi = Math.round(clamp01(g) * 255.0f);
        int bi = Math.round(clamp01(b) * 255.0f);
        int ai = Math.round(clamp01(a) * 255.0f);
        return (ai << 24) | (bi << 16) | (gi << 8) | ri;
    }

    private static byte toByte(float v) {
        return (byte) Math.round(clamp01(v) * 255.0f);
    }

    private static float clamp01(float v) {
        return v <= 0.0f ? 0.0f : (Math.min(1.0f, v));
    }
}
