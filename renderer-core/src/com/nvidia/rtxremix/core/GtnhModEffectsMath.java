/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.LightInfoSphereEXT;

import java.nio.ByteBuffer;

/**
 * Pure-Java geometry and analytic RTX light math for GTNH 2.9.3 flagship mod effects that
 * bypass {@code Tessellator} or require custom area/beam/orb synthesis:
 * SGCraft Stargate Event Horizon &amp; Chevrons, Draconic Evolution energy/reactor beams,
 * Botania flying mana bursts, Thaumcraft 4 infusion beams, OpenComputers / IC2 Nuclear Control
 * glowing screens, and GTNL KuangBiao Giant Nuclear Fusion Reactor plasma rings &amp; beams.
 */
public final class GtnhModEffectsMath {
    public static final int SG_RADIAL_BANDS = 5;
    public static final int SG_POLAR_SEGMENTS = 32;
    public static final double SG_EH_BAND_WIDTH = 0.4;
    public static final double SG_RING_INNER_RADIUS = 2.0;
    public static final double SG_CHEVRON_INNER_RADIUS = 2.25;
    public static final double SG_CHEVRON_OUTER_RADIUS = 2.5625;
    public static final float SG_EVENT_HORIZON_EMISSIVE = 5.5f;
    public static final float SG_CHEVRON_EMISSIVE = 6.5f;
    public static final float SG_AREA_LIGHT_SIZE = 3.6f;
    public static final float SG_AREA_LIGHT_RADIANCE = 28.0f;

    public static final float BEAM_EMISSIVE_INTENSITY = 5.5f;
    public static final float ORB_EMISSIVE_INTENSITY = 5.5f;
    public static final float KUANGBIAO_RING_RADIUS = 7.8f;

    private static final double[] SG_COS = new double[SG_POLAR_SEGMENTS + 1];
    private static final double[] SG_SIN = new double[SG_POLAR_SEGMENTS + 1];
    static {
        for (int i = 0; i <= SG_POLAR_SEGMENTS; i++) {
            double a = (2.0 * Math.PI * i) / SG_POLAR_SEGMENTS;
            SG_COS[i] = Math.cos(a);
            SG_SIN[i] = Math.sin(a);
        }
    }

    private GtnhModEffectsMath() {}

    /**
     * Generates a procedural 64x64 RGBA8 animated blue water-ripple texture for SGCraft's
     * Event Horizon when host texture readback is unavailable, or for emissive ripple accents.
     */
    public static void fillStargateRippleTexture(ByteBuffer rgbaOut, int size, double timeSeconds) {
        rgbaOut.clear();
        float half = size * 0.5f;
        for (int y = 0; y < size; y++) {
            float dy = (y + 0.5f - half) / half;
            for (int x = 0; x < size; x++) {
                float dx = (x + 0.5f - half) / half;
                float r = (float) Math.hypot(dx, dy);
                float angle = (float) Math.atan2(dy, dx);
                float w1 = (float) Math.sin(r * 14.0 - timeSeconds * 4.2 + Math.sin(angle * 3.0) * 0.7);
                float w2 = (float) Math.cos(r * 23.0 + timeSeconds * 3.1 - angle * 5.0);
                float crest = clamp01(0.45f + 0.32f * w1 + 0.23f * w2);
                float centerBoost = (float) Math.exp(-r * r * 2.2) * 0.35f;
                float intensity = clamp01(crest + centerBoost);
                float red = clamp01(0.08f + 0.42f * intensity * intensity);
                float green = clamp01(0.46f + 0.52f * intensity);
                float blue = clamp01(0.88f + 0.12f * intensity);
                float alpha = clamp01(0.82f + 0.16f * intensity);
                rgbaOut.put((byte) Math.round(red * 255f))
                        .put((byte) Math.round(green * 255f))
                        .put((byte) Math.round(blue * 255f))
                        .put((byte) Math.round(alpha * 255f));
            }
        }
        rgbaOut.flip();
    }

    /**
     * Emits the rippling 3D SGCraft Event Horizon disc (`(SG_RADIAL_BANDS - 1) * SG_POLAR_SEGMENTS`
     * quads plus `SG_POLAR_SEGMENTS` inner-cap quads = `5 * 32 = 160` quads).
     *
     * @param ehGrid  SGBaseTE's `ehGrid[0]` (`[polar+2][radial+1]`), or {@code null} for procedural wave fallback
     * @param rot     row-major 3x3 local-to-world rotation matrix from {@code SGBaseTE.localToGlobalTransformation}
     */
    public static int writeStargateEventHorizonQuads(ByteBuffer out, double[][] ehGrid,
            double centerX, double centerY, double centerZ, double[] rot,
            double maxRadius, double timeSeconds, int abgr) {
        int quads = 0;
        float nx = (float) rot[2];
        float ny = (float) rot[5];
        float nz = (float) rot[8];
        // Outer rings r = 1..4 (each connects band r and r+1 across 32 polar segments)
        for (int r = 1; r < SG_RADIAL_BANDS; r++) {
            for (int p = 0; p < SG_POLAR_SEGMENTS; p++) {
                int pNext = p + 1;
                writeEhVertex(out, ehGrid, r, p, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
                writeEhVertex(out, ehGrid, r + 1, p, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
                writeEhVertex(out, ehGrid, r + 1, pNext, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
                writeEhVertex(out, ehGrid, r, pNext, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
                quads++;
            }
        }
        // Center fan (r = 0..1) encoded as degenerate-tip quads so all geometry stays in one QUADS batch.
        for (int p = 0; p < SG_POLAR_SEGMENTS; p++) {
            int pNext = p + 1;
            writeEhVertex(out, ehGrid, 0, p, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
            writeEhVertex(out, ehGrid, 1, p, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
            writeEhVertex(out, ehGrid, 1, pNext, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
            writeEhVertex(out, ehGrid, 0, pNext, maxRadius, timeSeconds, centerX, centerY, centerZ, rot, nx, ny, nz, abgr);
            quads++;
        }
        return quads;
    }

    private static void writeEhVertex(ByteBuffer out, double[][] ehGrid, int radial, int polar,
            double maxRadius, double timeSeconds,
            double cx, double cy, double cz, double[] rot,
            float nx, float ny, float nz, int abgr) {
        double radius = radial * SG_EH_BAND_WIDTH;
        double lx = radius * SG_COS[polar];
        double ly = radius * SG_SIN[polar];
        double lz;
        if (ehGrid != null && polar + 1 < ehGrid.length && ehGrid[polar + 1] != null
                && radial < ehGrid[polar + 1].length) {
            lz = ehGrid[polar + 1][radial];
        } else {
            lz = 0.08 * Math.sin(radius * 3.5 - timeSeconds * 4.5 + polar * 0.4);
        }
        if (radius >= maxRadius) lz = Math.min(lz, 0.0);
        double wx = cx + rot[0] * lx + rot[1] * ly + rot[2] * lz;
        double wy = cy + rot[3] * lx + rot[4] * ly + rot[5] * lz;
        double wz = cz + rot[6] * lx + rot[7] * ly + rot[8] * lz;
        float u = (float) (0.5 + lx / (SG_RING_INNER_RADIUS * 2.0));
        float v = (float) (0.5 + ly / (SG_RING_INNER_RADIUS * 2.0));
        writeVertex(out, (float) wx, (float) wy, (float) wz, nx, ny, nz, u, v, abgr);
    }

    /**
     * Emits glowing front &amp; back chevron face quads at a Stargate ring angle (degrees).
     * Returns number of quads written (2 per engaged chevron).
     */
    public static int writeStargateChevronQuads(ByteBuffer out, float angleDeg,
            double cx, double cy, double cz, double[] rot, int abgr) {
        double rad = Math.toRadians(angleDeg);
        double sinA = Math.sin(rad);
        double cosA = Math.cos(rad);
        // SGCraft rotates chevrons around Z starting from top (+Y): local x = sin, y = cos
        double rx = cosA, ry = -sinA; // tangent
        double ux = sinA, uy = cosA;  // radial outward
        double halfW = 0.16;
        double r0 = SG_CHEVRON_INNER_RADIUS + 0.04;
        double r1 = SG_CHEVRON_OUTER_RADIUS - 0.04;
        double zOff = 0.285;
        float nx = (float) rot[2];
        float ny = (float) rot[5];
        float nz = (float) rot[8];
        for (int face = 0; face < 2; face++) {
            double z = face == 0 ? zOff : -zOff;
            double lx0 = ux * r0 - rx * halfW, ly0 = uy * r0 - ry * halfW;
            double lx1 = ux * r0 + rx * halfW, ly1 = uy * r0 + ry * halfW;
            double lx2 = ux * r1 + rx * (halfW * 0.7), ly2 = uy * r1 + ry * (halfW * 0.7);
            double lx3 = ux * r1 - rx * (halfW * 0.7), ly3 = uy * r1 - ry * (halfW * 0.7);
            writeTransformedPoint(out, cx, cy, cz, rot, lx0, ly0, z, nx, ny, nz, 0f, 1f, abgr);
            writeTransformedPoint(out, cx, cy, cz, rot, lx1, ly1, z, nx, ny, nz, 1f, 1f, abgr);
            writeTransformedPoint(out, cx, cy, cz, rot, lx2, ly2, z, nx, ny, nz, 1f, 0f, abgr);
            writeTransformedPoint(out, cx, cy, cz, rot, lx3, ly3, z, nx, ny, nz, 0f, 0f, abgr);
        }
        return 2;
    }

    private static void writeTransformedPoint(ByteBuffer out, double cx, double cy, double cz, double[] rot,
            double lx, double ly, double lz, float nx, float ny, float nz, float u, float v, int abgr) {
        float wx = (float) (cx + rot[0] * lx + rot[1] * ly + rot[2] * lz);
        float wy = (float) (cy + rot[3] * lx + rot[4] * ly + rot[5] * lz);
        float wz = (float) (cz + rot[6] * lx + rot[7] * ly + rot[8] * lz);
        writeVertex(out, wx, wy, wz, nx, ny, nz, u, v, abgr);
    }

    /** Builds one side of the SGCraft Stargate's strong blue Event Horizon {@link LightInfoRectEXT}. */
    public static LightInfo buildStargateAreaLight(float cx, float cy, float cz, double[] rot,
            boolean frontFace, float intensityScale) {
        float sign = frontFace ? 1.0f : -1.0f;
        float nx = (float) rot[2] * sign;
        float ny = (float) rot[5] * sign;
        float nz = (float) rot[8] * sign;
        float ux = (float) rot[0];
        float uy = (float) rot[3];
        float uz = (float) rot[6];
        float vx = (float) rot[1];
        float vy = (float) rot[4];
        float vz = (float) rot[7];
        float px = cx + nx * 0.22f;
        float py = cy + ny * 0.22f;
        float pz = cz + nz * 0.22f;
        float rad = SG_AREA_LIGHT_RADIANCE * intensityScale;
        var rect = LightInfoRectEXT.builder()
                .position(px, py, pz)
                .xAxis(ux, uy, uz).xSize(SG_AREA_LIGHT_SIZE)
                .yAxis(vx, vy, vz).ySize(SG_AREA_LIGHT_SIZE)
                .direction(nx, ny, nz)
                .volumetricRadianceScale(0.85f)
                .build();
        return LightInfo.builder()
                .radiance(0.16f * rad, 0.56f * rad, 1.00f * rad)
                .rectExt(rect)
                .build();
    }

    /** Builds an oriented rectangular RTX monitor area light for OpenComputers / IC2 Nuclear Control screens. */
    public static LightInfo buildScreenAreaLight(float cx, float cy, float cz,
            float nx, float ny, float nz,
            float ux, float uy, float uz, float width,
            float vx, float vy, float vz, float height,
            float r, float g, float b, float radiance) {
        var rect = LightInfoRectEXT.builder()
                .position(cx, cy, cz)
                .xAxis(ux, uy, uz).xSize(Math.max(0.25f, width))
                .yAxis(vx, vy, vz).ySize(Math.max(0.25f, height))
                .direction(nx, ny, nz)
                .volumetricRadianceScale(0.20f)
                .build();
        return LightInfo.builder()
                .radiance(r * radiance, g * radiance, b * radiance)
                .rectExt(rect)
                .build();
    }

    /** Builds a dynamic colored sphere light (Botania mana bursts, KuangBiao fusion core, dialing chevrons). */
    public static LightInfo buildSphereLight(float x, float y, float z,
            float r, float g, float b, float radius, float radiance, float volScale) {
        var sphere = LightInfoSphereEXT.builder()
                .position(x, y, z)
                .radius(Math.max(0.06f, radius))
                .volumetricRadianceScale(volScale)
                .build();
        return LightInfo.builder()
                .radiance(r * radiance, g * radiance, b * radiance)
                .sphereExt(sphere)
                .build();
    }

    /**
     * Emits two orthogonal crossed quads along a 3D beam segment (DE energy beams, reactor beams,
     * Thaumcraft infusion beams, GTNL KuangBiao plasma beams). Returns 2 quads written.
     */
    public static int writeCrossedBeamQuads(ByteBuffer out,
            float x0, float y0, float z0, float x1, float y1, float z1,
            float halfWidth, int abgr) {
        float dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-4f) return 0;
        float dirX = dx / len, dirY = dy / len, dirZ = dz / len;
        // Build orthonormal basis (a, b) perpendicular to beam direction.
        float refX = Math.abs(dirY) < 0.9f ? 0f : 1f;
        float refY = Math.abs(dirY) < 0.9f ? 1f : 0f;
        float refZ = 0f;
        float ax = dirY * refZ - dirZ * refY;
        float ay = dirZ * refX - dirX * refZ;
        float az = dirX * refY - dirY * refX;
        float aLen = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        if (aLen < 1e-5f) return 0;
        ax /= aLen; ay /= aLen; az /= aLen;
        float bx = dirY * az - dirZ * ay;
        float by = dirZ * ax - dirX * az;
        float bz = dirX * ay - dirY * ax;

        float sax = ax * halfWidth, say = ay * halfWidth, saz = az * halfWidth;
        float sbx = bx * halfWidth, sby = by * halfWidth, sbz = bz * halfWidth;

        // Plane 1 along axis A (normal = B)
        writeVertex(out, x0 - sax, y0 - say, z0 - saz, bx, by, bz, 0f, 0f, abgr);
        writeVertex(out, x0 + sax, y0 + say, z0 + saz, bx, by, bz, 1f, 0f, abgr);
        writeVertex(out, x1 + sax, y1 + say, z1 + saz, bx, by, bz, 1f, 1f, abgr);
        writeVertex(out, x1 - sax, y1 - say, z1 - saz, bx, by, bz, 0f, 1f, abgr);

        // Plane 2 along axis B (normal = A)
        writeVertex(out, x0 - sbx, y0 - sby, z0 - sbz, ax, ay, az, 0f, 0f, abgr);
        writeVertex(out, x0 + sbx, y0 + sby, z0 + sbz, ax, ay, az, 1f, 0f, abgr);
        writeVertex(out, x1 + sbx, y1 + sby, z1 + sbz, ax, ay, az, 1f, 1f, abgr);
        writeVertex(out, x1 - sbx, y1 - sby, z1 - sbz, ax, ay, az, 0f, 1f, abgr);
        return 2;
    }

    /**
     * Emits a glowing 3D torus ring (used for GTNL KuangBiao Giant Nuclear Fusion Reactor's
     * counter-rotating plasma rings). Returns `majorSegs * minorSegs` quads written.
     */
    public static int writeTorusQuads(ByteBuffer out, float cx, float cy, float cz,
            float majorRadius, float minorRadius, float yawRad, float tiltRad,
            int majorSegs, int minorSegs, int abgr) {
        float cosY = (float) Math.cos(yawRad), sinY = (float) Math.sin(yawRad);
        float cosT = (float) Math.cos(tiltRad), sinT = (float) Math.sin(tiltRad);
        int quads = 0;
        for (int i = 0; i < majorSegs; i++) {
            double phi0 = (2.0 * Math.PI * i) / majorSegs;
            double phi1 = (2.0 * Math.PI * (i + 1)) / majorSegs;
            float cp0 = (float) Math.cos(phi0), sp0 = (float) Math.sin(phi0);
            float cp1 = (float) Math.cos(phi1), sp1 = (float) Math.sin(phi1);
            for (int j = 0; j < minorSegs; j++) {
                double th0 = (2.0 * Math.PI * j) / minorSegs;
                double th1 = (2.0 * Math.PI * (j + 1)) / minorSegs;
                float ct0 = (float) Math.cos(th0), st0 = (float) Math.sin(th0);
                float ct1 = (float) Math.cos(th1), st1 = (float) Math.sin(th1);
                writeTorusVertex(out, cx, cy, cz, majorRadius, minorRadius, cp0, sp0, ct0, st0, cosY, sinY, cosT, sinT, abgr);
                writeTorusVertex(out, cx, cy, cz, majorRadius, minorRadius, cp1, sp1, ct0, st0, cosY, sinY, cosT, sinT, abgr);
                writeTorusVertex(out, cx, cy, cz, majorRadius, minorRadius, cp1, sp1, ct1, st1, cosY, sinY, cosT, sinT, abgr);
                writeTorusVertex(out, cx, cy, cz, majorRadius, minorRadius, cp0, sp0, ct1, st1, cosY, sinY, cosT, sinT, abgr);
                quads++;
            }
        }
        return quads;
    }

    private static void writeTorusVertex(ByteBuffer out, float cx, float cy, float cz,
            float majorR, float minorR, float cp, float sp, float ct, float st,
            float cosY, float sinY, float cosT, float sinT, int abgr) {
        float r = majorR + minorR * ct;
        float lx = r * cp;
        float ly = minorR * st;
        float lz = r * sp;
        // Tilt around X then rotate around Y
        float ty = ly * cosT - lz * sinT;
        float tz = ly * sinT + lz * cosT;
        float wx = cx + lx * cosY + tz * sinY;
        float wy = cy + ty;
        float wz = cz - lx * sinY + tz * cosY;
        float lnx = ct * cp, lny = st, lnz = ct * sp;
        float tny = lny * cosT - lnz * sinT;
        float tnz = lny * sinT + lnz * cosT;
        float nx = lnx * cosY + tnz * sinY;
        float ny = tny;
        float nz = -lnx * sinY + tnz * cosY;
        writeVertex(out, wx, wy, wz, nx, ny, nz, 0.5f, 0.5f, abgr);
    }

    /** Emits a glowing 6-quad axis-aligned cube (e.g. Botania Mana Burst core / halo). Returns 6 quads. */
    public static int writeGlowingCubeQuads(ByteBuffer out, float cx, float cy, float cz, float halfSize, int abgr) {
        float x0 = cx - halfSize, x1 = cx + halfSize;
        float y0 = cy - halfSize, y1 = cy + halfSize;
        float z0 = cz - halfSize, z1 = cz + halfSize;
        // +Y
        writeQuad(out, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0f, 1f, 0f, abgr);
        // -Y
        writeQuad(out, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, -1f, 0f, abgr);
        // +Z
        writeQuad(out, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 0f, 1f, abgr);
        // -Z
        writeQuad(out, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0f, 0f, -1f, abgr);
        // +X
        writeQuad(out, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1f, 0f, 0f, abgr);
        // -X
        writeQuad(out, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1f, 0f, 0f, abgr);
        return 6;
    }

    public static void writeQuad(ByteBuffer out,
            float x0, float y0, float z0, float x1, float y1, float z1,
            float x2, float y2, float z2, float x3, float y3, float z3,
            float nx, float ny, float nz, int abgr) {
        writeVertex(out, x0, y0, z0, nx, ny, nz, 0f, 1f, abgr);
        writeVertex(out, x1, y1, z1, nx, ny, nz, 1f, 1f, abgr);
        writeVertex(out, x2, y2, z2, nx, ny, nz, 1f, 0f, abgr);
        writeVertex(out, x3, y3, z3, nx, ny, nz, 0f, 0f, abgr);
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
        int ri = Math.round(clamp01(r) * 255f);
        int gi = Math.round(clamp01(g) * 255f);
        int bi = Math.round(clamp01(b) * 255f);
        int ai = Math.round(clamp01(a) * 255f);
        return (ai << 24) | (bi << 16) | (gi << 8) | ri;
    }

    private static float clamp01(float v) {
        return v <= 0f ? 0f : Math.min(1f, v);
    }
}
