/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Applies a render-only offset to the hidden local-player shadow/reflection
 * model so first-person analytic held lights (mainhand and offhand) have clear
 * space around their emitter, ported from NVIDIA
 * {@code FirstPersonShadowModelPlacement} ({@code aca09afafe}).
 */
public final class FirstPersonShadowModelPlacement {
    public static final double HEAD_KEEP_OUT_RADIUS = 0.58;
    public static final double TARGET_LIGHT_GAP = 0.39;
    public static final double MAX_MODEL_OFFSET = 0.40;
    public static final double COLLISION_EPSILON = 1.0e-4;
    public static final double SPRING_ANGULAR_FREQUENCY = 14.0;
    public static final double TARGET_CLEARANCE_HYSTERESIS = 0.01;
    public static final float MAX_FRAME_DT_SECONDS = 0.1f;

    private static final double DIRECTION_EPSILON_SQ = 1.0e-10;

    public record Vec3d(double x, double y, double z) {
        public static final Vec3d ZERO = new Vec3d(0.0, 0.0, 0.0);

        public Vec3d add(Vec3d o) { return new Vec3d(x + o.x, y + o.y, z + o.z); }
        public Vec3d subtract(Vec3d o) { return new Vec3d(x - o.x, y - o.y, z - o.z); }
        public Vec3d scale(double s) { return new Vec3d(x * s, y * s, z * s); }
        public Vec3d reverse() { return new Vec3d(-x, -y, -z); }
        public double dot(Vec3d o) { return x * o.x + y * o.y + z * o.z; }
        public double lengthSq() { return x * x + y * y + z * z; }
        public double distanceTo(Vec3d o) { return Math.sqrt(distanceToSq(o)); }
        public double distanceToSq(Vec3d o) {
            double dx = x - o.x, dy = y - o.y, dz = z - o.z;
            return dx * dx + dy * dy + dz * dz;
        }
        public Vec3d normalize() {
            double len = Math.sqrt(lengthSq());
            return len > 1.0e-9 ? new Vec3d(x / len, y / len, z / len) : ZERO;
        }
    }

    public record Box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        public Box deflate(double e) {
            return new Box(minX + e, minY + e, minZ + e, maxX - e, maxY - e, maxZ - e);
        }
        public Box move(double dx, double dy, double dz) {
            return new Box(minX + dx, minY + dy, minZ + dz, maxX + dx, maxY + dy, maxZ + dz);
        }
        public Box move(Vec3d d) { return move(d.x, d.y, d.z); }
    }

    public record LightConstraint(Vec3d position, double emitterRadius, double targetGap) {
        public LightConstraint(Vec3d position, double emitterRadius) {
            this(position, emitterRadius, TARGET_LIGHT_GAP);
        }
    }

    public record SpringStep(Vec3d position, Vec3d velocity) {}

    @FunctionalInterface
    public interface BlockCollisionSampler {
        List<Box> sampleCollisions(Box queryBounds);
    }

    private Vec3d offset = Vec3d.ZERO;
    private Vec3d velocity = Vec3d.ZERO;

    public Vec3d resolve(
            Vec3d headCenter,
            float cameraYawDegrees,
            Box playerBounds,
            List<LightConstraint> lights,
            float dtSeconds,
            BlockCollisionSampler collisions) {
        Vec3d target = lights.isEmpty()
                ? Vec3d.ZERO
                : chooseTargetOffset(headCenter, cameraYawDegrees, playerBounds, lights, offset, collisions);

        SpringStep spring = advanceSpring(offset, velocity, target, dtSeconds, SPRING_ANGULAR_FREQUENCY);
        Vec3d collisionSafeOffset = clampToBlockCollisions(playerBounds, spring.position, collisions);
        boolean constrained = collisionSafeOffset.distanceToSq(spring.position) > DIRECTION_EPSILON_SQ;

        // Clearance is unilateral: a new occlusion constraint pushes immediately, while the spring relaxes.
        if (!lights.isEmpty()) {
            GapDeficit springDeficit = gapDeficit(headCenter.add(collisionSafeOffset), lights);
            GapDeficit targetDeficit = gapDeficit(headCenter.add(target), lights);
            if (isBetter(targetDeficit, springDeficit)) {
                collisionSafeOffset = target;
                constrained = true;
            }
        }

        velocity = constrained ? Vec3d.ZERO : spring.velocity;
        offset = collisionSafeOffset;
        return offset;
    }

    public void clear() {
        offset = Vec3d.ZERO;
        velocity = Vec3d.ZERO;
    }

    private static Vec3d chooseTargetOffset(
            Vec3d headCenter, float cameraYawDegrees, Box playerBounds,
            List<LightConstraint> lights, Vec3d currentOffset,
            BlockCollisionSampler collisions) {
        List<Vec3d> directions = new ArrayList<>(lights.size() + 7);
        Vec3d currentDir = horizontal(currentOffset);
        if (currentDir.lengthSq() > DIRECTION_EPSILON_SQ) {
            addUniqueDirection(directions, currentDir.normalize());
        }

        Vec3d averageAway = Vec3d.ZERO;
        for (LightConstraint light : lights) {
            Vec3d away = horizontal(headCenter.subtract(light.position));
            if (away.lengthSq() > DIRECTION_EPSILON_SQ) {
                away = away.normalize();
                addUniqueDirection(directions, away);
                averageAway = averageAway.add(away);
            }
        }
        if (averageAway.lengthSq() > DIRECTION_EPSILON_SQ) {
            addUniqueDirection(directions, averageAway.normalize());
        }
        Vec3d backward = horizontalForward(cameraYawDegrees).reverse();
        addUniqueDirection(directions, backward);

        Vec3d tangent = new Vec3d(-backward.z, 0.0, backward.x);
        addUniqueDirection(directions, backward.add(tangent).normalize());
        addUniqueDirection(directions, backward.subtract(tangent).normalize());
        addUniqueDirection(directions, tangent);
        addUniqueDirection(directions, tangent.reverse());

        List<Vec3d> candidates = new ArrayList<>(directions.size() + 1);
        candidates.add(clampToBlockCollisions(playerBounds, currentOffset, collisions));
        for (Vec3d direction : directions) {
            double requiredLength = 0.0;
            for (LightConstraint light : lights) {
                double requiredCenterDistance = HEAD_KEEP_OUT_RADIUS + light.emitterRadius + light.targetGap;
                requiredLength = Math.max(requiredLength,
                        requiredTranslation(headCenter.subtract(light.position), direction, requiredCenterDistance));
            }
            Vec3d desired = direction.scale(Math.min(requiredLength, MAX_MODEL_OFFSET));
            candidates.add(clampToBlockCollisions(playerBounds, desired, collisions));
        }
        return selectContinuousCandidate(currentOffset, headCenter, lights, candidates);
    }

    public static Vec3d horizontalForward(float yawDegrees) {
        double rad = Math.toRadians(yawDegrees);
        return new Vec3d(-Math.sin(rad), 0.0, Math.cos(rad));
    }

    public static Vec3d selectContinuousCandidate(
            Vec3d currentOffset, Vec3d headCenter,
            List<LightConstraint> lights, List<Vec3d> candidates) {
        GapDeficit optimum = new GapDeficit(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY);
        for (Vec3d candidate : candidates) {
            GapDeficit deficit = gapDeficit(headCenter.add(candidate), lights);
            if (isBetter(deficit, optimum)) optimum = deficit;
        }
        Vec3d selected = candidates.get(0);
        double selectedMotion = Double.POSITIVE_INFINITY;
        double totalHysteresis = TARGET_CLEARANCE_HYSTERESIS * lights.size();
        for (Vec3d candidate : candidates) {
            GapDeficit deficit = gapDeficit(headCenter.add(candidate), lights);
            if (deficit.max > optimum.max + TARGET_CLEARANCE_HYSTERESIS
                    || deficit.total > optimum.total + totalHysteresis) {
                continue;
            }
            double motion = candidate.distanceToSq(currentOffset);
            if (motion < selectedMotion) {
                selected = candidate;
                selectedMotion = motion;
            }
        }
        return selected;
    }

    public static double requiredTranslation(
            Vec3d headCenterFromLight, Vec3d direction, double requiredCenterDistance) {
        double distanceSquared = headCenterFromLight.lengthSq();
        double requiredSquared = requiredCenterDistance * requiredCenterDistance;
        if (distanceSquared >= requiredSquared) return 0.0;
        double projection = headCenterFromLight.dot(direction);
        double discriminant = projection * projection - distanceSquared + requiredSquared;
        return Math.max(0.0, -projection + Math.sqrt(Math.max(0.0, discriminant)));
    }

    public static SpringStep advanceSpring(
            Vec3d position, Vec3d velocity, Vec3d target,
            float dtSeconds, double angularFrequency) {
        double dt = Math.max(0.0, Math.min(dtSeconds, MAX_FRAME_DT_SECONDS));
        double omega = Math.max(0.0, angularFrequency);
        if (dt == 0.0 || omega == 0.0) return new SpringStep(position, velocity);
        double decay = Math.exp(-omega * dt);
        Vec3d displacement = position.subtract(target);
        Vec3d temporary = velocity.add(displacement.scale(omega)).scale(dt);
        Vec3d nextPosition = target.add(displacement.add(temporary).scale(decay));
        Vec3d nextVelocity = velocity.subtract(temporary.scale(omega)).scale(decay);
        return new SpringStep(nextPosition, nextVelocity);
    }

    private static Vec3d clampToBlockCollisions(
            Box playerBounds, Vec3d desiredOffset, BlockCollisionSampler collisions) {
        if (playerBounds == null || collisions == null || desiredOffset.lengthSq() <= DIRECTION_EPSILON_SQ) {
            return desiredOffset.lengthSq() <= DIRECTION_EPSILON_SQ ? Vec3d.ZERO : desiredOffset;
        }
        Box modelBounds = playerBounds.deflate(COLLISION_EPSILON);
        Box desiredBounds = modelBounds.move(desiredOffset);
        Box queryBounds = new Box(
                Math.min(modelBounds.minX, desiredBounds.minX) - COLLISION_EPSILON,
                Math.min(modelBounds.minY, desiredBounds.minY) - COLLISION_EPSILON,
                Math.min(modelBounds.minZ, desiredBounds.minZ) - COLLISION_EPSILON,
                Math.max(modelBounds.maxX, desiredBounds.maxX) + COLLISION_EPSILON,
                Math.max(modelBounds.maxY, desiredBounds.maxY) + COLLISION_EPSILON,
                Math.max(modelBounds.maxZ, desiredBounds.maxZ) + COLLISION_EPSILON);
        List<Box> nearbyBlocks = collisions.sampleCollisions(queryBounds);
        if (nearbyBlocks == null || nearbyBlocks.isEmpty()) return desiredOffset;
        return slideAgainstBlocks(modelBounds, desiredOffset, nearbyBlocks);
    }

    public static Vec3d slideAgainstBlocks(Box modelBounds, Vec3d desiredOffset, List<Box> nearbyBlocks) {
        double xFirstX = clampX(modelBounds, desiredOffset.x, nearbyBlocks);
        Box afterX = modelBounds.move(xFirstX, 0.0, 0.0);
        double xFirstZ = clampZ(afterX, desiredOffset.z, nearbyBlocks);
        Vec3d xFirst = new Vec3d(xFirstX, desiredOffset.y, xFirstZ);

        double zFirstZ = clampZ(modelBounds, desiredOffset.z, nearbyBlocks);
        Box afterZ = modelBounds.move(0.0, 0.0, zFirstZ);
        double zFirstX = clampX(afterZ, desiredOffset.x, nearbyBlocks);
        Vec3d zFirst = new Vec3d(zFirstX, desiredOffset.y, zFirstZ);

        return horizontalErrorSq(xFirst, desiredOffset) <= horizontalErrorSq(zFirst, desiredOffset)
                ? xFirst : zFirst;
    }

    private static double clampX(Box bounds, double desiredX, List<Box> blocks) {
        double allowedX = desiredX;
        for (Box block : blocks) {
            if (!overlaps(bounds.minY, bounds.maxY, block.minY, block.maxY)
                    || !overlaps(bounds.minZ, bounds.maxZ, block.minZ, block.maxZ)) {
                continue;
            }
            if (desiredX > 0.0 && bounds.maxX <= block.minX) {
                allowedX = Math.min(allowedX, block.minX - bounds.maxX);
            } else if (desiredX < 0.0 && bounds.minX >= block.maxX) {
                allowedX = Math.max(allowedX, block.maxX - bounds.minX);
            }
        }
        return allowedX;
    }

    private static double clampZ(Box bounds, double desiredZ, List<Box> blocks) {
        double allowedZ = desiredZ;
        for (Box block : blocks) {
            if (!overlaps(bounds.minY, bounds.maxY, block.minY, block.maxY)
                    || !overlaps(bounds.minX, bounds.maxX, block.minX, block.maxX)) {
                continue;
            }
            if (desiredZ > 0.0 && bounds.maxZ <= block.minZ) {
                allowedZ = Math.min(allowedZ, block.minZ - bounds.maxZ);
            } else if (desiredZ < 0.0 && bounds.minZ >= block.maxZ) {
                allowedZ = Math.max(allowedZ, block.maxZ - bounds.minZ);
            }
        }
        return allowedZ;
    }

    private static double horizontalErrorSq(Vec3d candidate, Vec3d desired) {
        double ex = candidate.x - desired.x;
        double ez = candidate.z - desired.z;
        return ex * ex + ez * ez;
    }

    private static boolean overlaps(double minA, double maxA, double minB, double maxB) {
        return maxA > minB && minA < maxB;
    }

    private static GapDeficit gapDeficit(Vec3d displacedHeadCenter, List<LightConstraint> lights) {
        double max = 0.0;
        double total = 0.0;
        for (LightConstraint light : lights) {
            double gap = displacedHeadCenter.distanceTo(light.position) - HEAD_KEEP_OUT_RADIUS - light.emitterRadius;
            double deficit = Math.max(0.0, light.targetGap - gap);
            max = Math.max(max, deficit);
            total += deficit;
        }
        return new GapDeficit(max, total);
    }

    private static boolean isBetter(GapDeficit candidate, GapDeficit reference) {
        return candidate.max < reference.max
                || (candidate.max == reference.max && candidate.total < reference.total);
    }

    private static Vec3d horizontal(Vec3d v) { return new Vec3d(v.x, 0.0, v.z); }

    private static void addUniqueDirection(List<Vec3d> directions, Vec3d dir) {
        for (Vec3d existing : directions) {
            if (existing.dot(dir) > 0.999) return;
        }
        directions.add(dir);
    }

    private record GapDeficit(double max, double total) {}
}
