/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Random;

/**
 * Shooting-star simulator and procedural streak texture generator ported from RTX Remix for
 * Minecraft Community Edition {@code Meteors} and {@code NightSkyTextures#meteor()}.
 *
 * <p>Spawns streaks along great circles across clear night skies (with periodic meteor shower
 * nights every 5th day and optional dimension frequency scaling for Galacticraft space worlds).
 */
public final class Meteors {
    public static final float MEAN_INTERVAL_SECONDS = 7.0f;
    public static final float SHOWER_INTERVAL_SECONDS = 1.6f;
    public static final int SHOWER_NIGHT_PERIOD = 5;
    public static final float RADIUS = 90.0f;
    public static final float HALF_WIDTH = 0.35f;
    public static final float MIN_VISIBILITY = 0.3f;
    public static final int TEXTURE_WIDTH = 128;
    public static final int TEXTURE_HEIGHT = 16;
    public static final float METEOR_RADIANCE = 12.0f;

    private final Random random;
    private long nextSpawnNanos = -1L;
    private boolean active;
    private long startNanos;
    private float durationSeconds;
    private float angularSpeed;
    private float trailAngle;
    private float peakBrightness;
    private final float[] start = new float[3];
    private final float[] axis = new float[3];

    private final float[] head = new float[3];
    private final float[] tail = new float[3];
    private float brightness;

    public Meteors() {
        this(new Random());
    }

    public Meteors(Random random) {
        this.random = random;
    }

    public void reset() {
        nextSpawnNanos = -1L;
        active = false;
        brightness = 0.0f;
    }

    /** Advances meteor state at {@code frequencyScale = 1.0f}. */
    public boolean update(long nowNanos, float visibility, long day) {
        return update(nowNanos, visibility, day, 1.0f);
    }

    /**
     * Advances meteor state with optional dimension frequency multiplier (e.g. Galacticraft space).
     *
     * @param nowNanos       monotonic clock in nanoseconds
     * @param visibility     star visibility in {@code [0, 1]}
     * @param day            world day number (every 5th night is a meteor shower)
     * @param frequencyScale positive multiplier for spawn rate ({@code 1.0} for Overworld)
     * @return true when a meteor is currently in flight
     */
    public boolean update(long nowNanos, float visibility, long day, float frequencyScale) {
        float rate = Math.max(0.1f, Math.min(10.0f, frequencyScale));
        boolean shower = Math.floorMod(day, SHOWER_NIGHT_PERIOD) == 0;
        if (nextSpawnNanos < 0L) {
            scheduleNext(nowNanos, shower, rate);
        }
        if (!active && visibility >= MIN_VISIBILITY && nowNanos >= nextSpawnNanos) {
            spawn(nowNanos);
        }
        if (!active) {
            return false;
        }
        float age = (nowNanos - startNanos) * 1.0e-9f;
        if (age >= durationSeconds || age < 0.0f) {
            active = false;
            scheduleNext(nowNanos, shower, rate);
            return false;
        }
        float travelled = age * angularSpeed;
        rotate(start, axis, travelled, head);
        rotate(start, axis, Math.max(0.0f, travelled - trailAngle), tail);
        brightness = peakBrightness * envelope(age / durationSeconds) * clamp01(visibility);
        return brightness > 0.0f;
    }

    public float[] head() { return head; }
    public float[] tail() { return tail; }
    public float brightness() { return brightness; }

    /**
     * Writes a 3x4 row-major transform mapping the unit streak quad (x: 0..1 tail-to-head,
     * y: -0.5..0.5 across width) onto the sky sphere around {@code (cameraX, cameraY, cameraZ)}.
     */
    public void writeTransform(double cameraX, double cameraY, double cameraZ, float[] matrix) {
        float ax = (head[0] - tail[0]) * RADIUS;
        float ay = (head[1] - tail[1]) * RADIUS;
        float az = (head[2] - tail[2]) * RADIUS;
        float sx = head[1] * az - head[2] * ay;
        float sy = head[2] * ax - head[0] * az;
        float sz = head[0] * ay - head[1] * ax;
        float length = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        float width = 2.0f * HALF_WIDTH;
        if (length > 1.0e-6f) {
            sx = sx / length * width;
            sy = sy / length * width;
            sz = sz / length * width;
        }
        matrix[0] = ax;
        matrix[1] = sx;
        matrix[2] = head[0];
        matrix[3] = (float) cameraX + tail[0] * RADIUS;
        matrix[4] = ay;
        matrix[5] = sy;
        matrix[6] = head[1];
        matrix[7] = (float) cameraY + tail[1] * RADIUS;
        matrix[8] = az;
        matrix[9] = sz;
        matrix[10] = head[2];
        matrix[11] = (float) cameraZ + tail[2] * RADIUS;
    }

    /** Generates the 128x16 RGBA8 procedural meteor streak (hot white-cyan head, warm fading tail). */
    public static byte[] buildStreakTexture() {
        byte[] pixels = new byte[TEXTURE_WIDTH * TEXTURE_HEIGHT * 4];
        for (int y = 0; y < TEXTURE_HEIGHT; y++) {
            float v = (y + 0.5f) / TEXTURE_HEIGHT * 2.0f - 1.0f;
            for (int x = 0; x < TEXTURE_WIDTH; x++) {
                float u = (x + 0.5f) / TEXTURE_WIDTH;
                float halfWidth = 0.12f + 0.5f * u * u;
                float across = (float) Math.exp(-(v * v) / (halfWidth * halfWidth * 0.5f));
                float tail = (float) Math.pow(u, 2.2) * across;
                float headDistance = (u - 0.94f) / 0.06f;
                float headGlow = (float) Math.exp(-(headDistance * headDistance + v * v * 4.0f) * 1.5f);
                float hot = Math.min(1.0f, headGlow * 1.5f + u * u * 0.4f);
                float intensity = Math.min(1.0f, tail * 0.8f + headGlow);
                float r = intensity * lerp(1.00f, 0.85f, hot);
                float g = intensity * lerp(0.70f, 1.00f, hot);
                float b = intensity * lerp(0.45f, 0.92f, hot);
                int idx = (y * TEXTURE_WIDTH + x) * 4;
                pixels[idx] = toByte(r);
                pixels[idx + 1] = toByte(g);
                pixels[idx + 2] = toByte(b);
                pixels[idx + 3] = toByte(intensity);
            }
        }
        return pixels;
    }

    public static float envelope(float life) {
        if (life <= 0.0f || life >= 1.0f) return 0.0f;
        float rise = Math.min(1.0f, life / 0.15f);
        float fall = 1.0f - smoothstep(0.55f, 1.0f, life);
        return rise * rise * fall;
    }

    private void scheduleNext(long nowNanos, boolean shower, float frequencyScale) {
        float mean = (shower ? SHOWER_INTERVAL_SECONDS : MEAN_INTERVAL_SECONDS) / frequencyScale;
        float wait = (float) (-Math.log(1.0 - random.nextDouble() * 0.95)) * mean;
        wait = Math.max(0.4f * mean, Math.min(3.0f * mean, wait));
        nextSpawnNanos = nowNanos + (long) (wait * 1.0e9f);
    }

    private void spawn(long nowNanos) {
        double elevation = Math.toRadians(30.0 + 50.0 * random.nextDouble());
        double azimuth = random.nextDouble() * Math.PI * 2.0;
        start[0] = (float) (Math.cos(elevation) * Math.cos(azimuth));
        start[1] = (float) Math.sin(elevation);
        start[2] = (float) (Math.cos(elevation) * Math.sin(azimuth));

        double heading = Math.toRadians(-90.0 + (random.nextDouble() - 0.5) * 150.0);
        float[] east = {(float) -Math.sin(azimuth), 0.0f, (float) Math.cos(azimuth)};
        float[] up = cross(east, start);
        float c = (float) Math.cos(heading);
        float s = (float) Math.sin(heading);
        float[] travel = {
                east[0] * c + up[0] * s,
                east[1] * c + up[1] * s,
                east[2] * c + up[2] * s};
        float[] spin = cross(start, travel);
        normalize(spin);
        System.arraycopy(spin, 0, axis, 0, 3);

        angularSpeed = (float) Math.toRadians(15.0 + 20.0 * random.nextDouble());
        durationSeconds = 0.5f + 0.9f * random.nextFloat();
        trailAngle = (float) Math.toRadians(6.0 + 8.0 * random.nextDouble());
        peakBrightness = 0.5f + random.nextFloat();
        startNanos = nowNanos;
        active = true;
    }

    public static void rotate(float[] v, float[] axis, float angle, float[] out) {
        float c = (float) Math.cos(angle);
        float s = (float) Math.sin(angle);
        float dot = v[0] * axis[0] + v[1] * axis[1] + v[2] * axis[2];
        float cx = axis[1] * v[2] - axis[2] * v[1];
        float cy = axis[2] * v[0] - axis[0] * v[2];
        float cz = axis[0] * v[1] - axis[1] * v[0];
        out[0] = v[0] * c + cx * s + axis[0] * dot * (1.0f - c);
        out[1] = v[1] * c + cy * s + axis[1] * dot * (1.0f - c);
        out[2] = v[2] * c + cz * s + axis[2] * dot * (1.0f - c);
    }

    private static float[] cross(float[] a, float[] b) {
        return new float[]{
                a[1] * b[2] - a[2] * b[1],
                a[2] * b[0] - a[0] * b[2],
                a[0] * b[1] - a[1] * b[0]};
    }

    private static void normalize(float[] v) {
        float len = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len > 0.0f) {
            v[0] /= len;
            v[1] /= len;
            v[2] /= len;
        }
    }

    private static byte toByte(float value) {
        return (byte) Math.round(clamp01(value) * 255.0f);
    }

    private static float lerp(float from, float to, float amount) {
        return from + (to - from) * amount;
    }

    private static float smoothstep(float edge0, float edge1, float value) {
        float t = clamp01((value - edge0) / (edge1 - edge0));
        return t * t * (3.0f - 2.0f * t);
    }

    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
