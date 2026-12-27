/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Pure-math procedural flame and rising smoke physics for hand-held open-flame
 * torches, ported directly from upstream {@code HeldItemFlame} and
 * {@code HeldItemSmoke} ({@code bf4d871}).
 */
public final class HeldTorchEffectMath {
    /** Torch wick centre in 1.7.10 {@code renderItemIn2D} local space ([0,1]x[0,1]x[-thickness,0]). */
    public static final float TIP_X = 0.5f;
    public static final float TIP_Y = 0.625f;
    public static final float TIP_Z_ITEM2D = -0.03125f;

    /** Vanilla 1.7.10 held-item display scales (0.4 * 1.5 first-person, 0.375 * 1.5 third-person). */
    public static final float DISPLAY_SCALE_FIRST_PERSON = 0.60f;
    public static final float DISPLAY_SCALE_THIRD_PERSON = 0.5625f;

    /** World-space flame constants matching upstream {@code HeldItemFlame}. */
    public static final float FLAME_RISE = 0.075f;
    public static final float HALF_EXTENT = 0.14f;
    public static final float FIRST_PERSON_CAMERA_OFFSET = 0.05f;
    public static final float FIRST_PERSON_DEPTH_FRACTION = 1.04f;
    public static final float FLICKER_AMPLITUDE = 0.12f;
    public static final float BOB_AMPLITUDE = 0.03f;

    /** Procedural smoke constants matching upstream {@code HeldItemSmoke}. */
    public static final int SMOKE_SLOTS = 3;
    public static final int SMOKE_PERIOD_TICKS = 24;
    public static final int SMOKE_MIN_LIFETIME_TICKS = 8;
    public static final int SMOKE_MAX_LIFETIME_TICKS = 16;
    public static final float SMOKE_DRAG_PER_TICK = 0.96f;
    public static final float SMOKE_RISE_PER_TICK = 0.004f;
    public static final float SMOKE_VELOCITY_MULTIPLIER = 0.1f;
    public static final float SMOKE_OPACITY = 0.75f;
    public static final float SMOKE_DORMANT_HALF_EXTENT = 1.0e-4f;
    private static final float SMOKE_PHASE_TICKS = 5.3f;
    private static final double TWO_PI = Math.PI * 2.0;
    private static final Quaternionfc WORLD_FRAME = new Quaternionf();

    /** One deterministic smoke puff slot evaluated at a moment, relative to the flame centre. */
    public static final class Puff {
        public boolean alive;
        public float x, y, z;
        public float halfExtent;
        public int age;
        public int maxAge;
    }

    private HeldTorchEffectMath() {}

    public static float cameraOffset(boolean firstPerson) {
        return firstPerson ? FIRST_PERSON_CAMERA_OFFSET : 0.0f;
    }

    public static float depthFraction(boolean firstPerson) {
        return firstPerson ? FIRST_PERSON_DEPTH_FRACTION : 1.0f;
    }

    public static float displayScale(boolean firstPerson) {
        return firstPerson ? DISPLAY_SCALE_FIRST_PERSON : DISPLAY_SCALE_THIRD_PERSON;
    }

    public static Quaternionfc riseFrame(boolean firstPerson, Quaternionfc facing) {
        return firstPerson ? facing : WORLD_FRAME;
    }

    public static boolean showsSmoke(boolean firstPerson, boolean firstPersonSmokeEnabled) {
        return !firstPerson || firstPersonSmokeEnabled;
    }

    /** Size multiplier in {@code [1 - FLICKER_AMPLITUDE, 1 + FLICKER_AMPLITUDE]}. */
    public static float flicker(double seconds, float phase) {
        return (float) (1.0 + FLICKER_AMPLITUDE * wave(seconds, phase));
    }

    /** Vertical bob offset in world blocks. */
    public static float bob(double seconds, float phase) {
        return (float) (BOB_AMPLITUDE * wave(seconds * 0.7, phase + 2.1f));
    }

    private static double wave(double seconds, float phase) {
        double t = seconds * TWO_PI;
        return 0.5 * Math.sin(t * 1.7 + phase)
                + 0.35 * Math.sin(t * 4.3 + 1.7 * phase)
                + 0.15 * Math.sin(t * 9.1 + 0.4 * phase);
    }

    /**
     * Builds the rotation quaternion turning the unit quad's XY plane (+X right, +Y up, +Z toward viewer)
     * to match the camera basis from {@link SceneCamera#parameters()}.
     */
    public static Quaternionf facingRotation(
            float rightX, float rightY, float rightZ,
            float upX, float upY, float upZ,
            float forwardX, float forwardY, float forwardZ,
            Quaternionf dest) {
        // Basis matrix columns: X = right, Y = up, Z = -forward (toward viewer).
        Matrix4f basis = new Matrix4f(
                rightX, rightY, rightZ, 0f,
                upX, upY, upZ, 0f,
                -forwardX, -forwardY, -forwardZ, 0f,
                0f, 0f, 0f, 1f);
        return dest.setFromNormalized(basis);
    }

    /** Evaluates all {@link #SMOKE_SLOTS} deterministic smoke slots at fractional world time {@code ticks}. */
    public static int evaluateSmoke(double ticks, float phase, Puff[] out) {
        int live = 0;
        double shifted = ticks + phase * SMOKE_PHASE_TICKS;
        for (int slot = 0; slot < SMOKE_SLOTS; slot++) {
            double slotTime = shifted + slot * ((double) SMOKE_PERIOD_TICKS / SMOKE_SLOTS);
            long cycle = (long) Math.floor(slotTime / SMOKE_PERIOD_TICKS);
            float age = (float) (slotTime - cycle * (double) SMOKE_PERIOD_TICKS);
            long seed = seed(slot, cycle, phase);
            int maxAge = SMOKE_MIN_LIFETIME_TICKS
                    + (int) (unit(seed, 0) * (SMOKE_MAX_LIFETIME_TICKS - SMOKE_MIN_LIFETIME_TICKS + 1));
            if (age < maxAge) {
                fillPuff(out[slot], seed, age, maxAge);
                live++;
            } else {
                parkPuff(out[slot]);
            }
        }
        return live;
    }

    /** Maps puff age to vanilla 1.7.10 {@code particles.png} row-0 smoke column (7 fresh .. 0 faded). */
    public static int smokeSpriteColumn(int age, int maxAge) {
        if (maxAge <= 0) return 7;
        int col = 7 - (age * 8) / maxAge;
        return Math.max(0, Math.min(7, col));
    }

    private static void fillPuff(Puff puff, long seed, float age, int maxAge) {
        float dx = (unit(seed, 1) * 2.0f - 1.0f) * 0.4f;
        float dy = (unit(seed, 2) * 2.0f - 1.0f) * 0.4f;
        float dz = (unit(seed, 3) * 2.0f - 1.0f) * 0.4f;
        float speed = (unit(seed, 4) + unit(seed, 5) + 1.0f) * 0.15f;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float invLen = length > 1.0e-6f ? 1.0f / length : 0.0f;
        float vx = dx * invLen * speed * 0.4f * SMOKE_VELOCITY_MULTIPLIER;
        float vy = (dy * invLen * speed * 0.4f + 0.1f) * SMOKE_VELOCITY_MULTIPLIER;
        float vz = dz * invLen * speed * 0.4f * SMOKE_VELOCITY_MULTIPLIER;

        int wholeTicks = (int) age;
        float partial = age - wholeTicks;
        float x = 0.0f, y = 0.0f, z = 0.0f;
        for (int tick = 0; tick < wholeTicks; tick++) {
            vy += SMOKE_RISE_PER_TICK;
            x += vx;
            y += vy;
            z += vz;
            vx *= SMOKE_DRAG_PER_TICK;
            vy *= SMOKE_DRAG_PER_TICK;
            vz *= SMOKE_DRAG_PER_TICK;
        }
        vy += SMOKE_RISE_PER_TICK;
        puff.alive = true;
        puff.x = x + vx * partial;
        puff.y = y + vy * partial;
        puff.z = z + vz * partial;

        float scale = 0.1f * (unit(seed, 6) * 0.5f + 0.5f) * 2.0f * 0.75f;
        puff.halfExtent = scale * Math.min(1.0f, age / maxAge * 32.0f);
        puff.age = wholeTicks;
        puff.maxAge = maxAge;
    }

    private static void parkPuff(Puff puff) {
        puff.alive = false;
        puff.x = 0.0f;
        puff.y = 0.0f;
        puff.z = 0.0f;
        puff.halfExtent = SMOKE_DORMANT_HALF_EXTENT;
        puff.age = 0;
        puff.maxAge = 1;
    }

    /**
     * Builds the pose of the unit flame quad ({@code [-1, 1] x [-1, 1]}) in the
     * capture's scene space from the torch's local-to-scene {@code itemPose}.
     */
    public static Matrix4f composeFlamePose(
            Matrix4fc itemPose, float tipX, float tipY, float tipZ,
            float displayScale, Quaternionfc facing, Quaternionfc frame,
            float flicker, float bob, float cameraOffset, Vector3fc eye, float depthFraction,
            Vector3f anchor, Vector3f scale, Matrix4f dest) {
        itemPose.transformPosition(anchor.set(tipX, tipY, tipZ));
        float itemScale = uniformScale(itemPose, scale);
        float worldScale = itemScale / displayScale;
        anchor.add(frame.transform(scale.set(0.0f, FLAME_RISE * worldScale, 0.0f)));
        anchor.add(facing.transform(scale.set(0.0f, 0.0f, cameraOffset * itemScale)));
        float depth = eye == null ? 1.0f : depthFraction;
        if (eye != null) towardEye(anchor, eye, depth);
        float depthScale = worldScale * depth;
        return dest.translation(anchor)
                .rotate(facing)
                .translate(0.0f, bob * depthScale, 0.0f)
                .scale(HALF_EXTENT * depthScale * flicker);
    }

    /** Builds the pose of a unit smoke puff quad ({@code [-1, 1] x [-1, 1]}) in scene space. */
    public static Matrix4f composeSmokePose(
            Matrix4fc itemPose, float tipX, float tipY, float tipZ,
            float displayScale, Quaternionfc facing, Quaternionfc frame,
            Puff puff, float cameraOffset, Vector3fc eye, float depthFraction,
            Vector3f anchor, Vector3f scale, Matrix4f dest) {
        itemPose.transformPosition(anchor.set(tipX, tipY, tipZ));
        float itemScale = uniformScale(itemPose, scale);
        float worldScale = itemScale / displayScale;
        anchor.add(frame.transform(scale.set(puff.x, FLAME_RISE + puff.y, puff.z).mul(worldScale)));
        anchor.add(facing.transform(scale.set(0.0f, 0.0f, cameraOffset * itemScale)));
        float depth = eye == null ? 1.0f : depthFraction;
        if (eye != null) towardEye(anchor, eye, depth);
        return dest.translation(anchor)
                .rotate(facing)
                .scale(puff.halfExtent * worldScale * depth);
    }

    /** Average column length handles slight FOV anisotropy in {@link SceneCamera#viewModelToScene}. */
    static float uniformScale(Matrix4fc pose, Vector3f scratch) {
        pose.getScale(scratch);
        return (Math.abs(scratch.x) + Math.abs(scratch.y) + Math.abs(scratch.z)) / 3.0f;
    }

    public static void towardEye(Vector3f point, Vector3fc eye, float fraction) {
        point.sub(eye).mul(fraction).add(eye);
    }

    private static long seed(int slot, long cycle, float phase) {
        return mix(cycle * 0x9E3779B97F4A7C15L + slot * 0xC2B2AE3D27D4EB4FL
                + Float.floatToIntBits(phase));
    }

    private static float unit(long seed, int index) {
        long bits = mix(seed + index * 0x165667B19E3779F9L);
        return (bits >>> 40) * 0x1.0p-24f;
    }

    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        return value ^ (value >>> 31);
    }
}
