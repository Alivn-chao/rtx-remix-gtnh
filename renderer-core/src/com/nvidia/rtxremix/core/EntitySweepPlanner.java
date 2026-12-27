/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Arrays;

/**
 * Allocation-free closest-first selection for entities omitted by the host's
 * visible frustum traversal, ported from NVIDIA {@code EntitySweepPlanner}
 * ({@code aca09afafe}).
 *
 * <p>Entities that own a scene light bypass the distance cull and rank ahead
 * of every ordinary entity so a saturated budget cannot submit a light without
 * its housing.</p>
 */
public final class EntitySweepPlanner<T> {
    public static final int DEFAULT_MAX_ENTITIES = 256;

    private final int maxEntities;
    private final Object[] items;
    private final double[] keys;
    private int limit;
    private int size;
    private int overflowCount;
    private boolean accepting;

    public EntitySweepPlanner(int maxEntities) {
        if (maxEntities < 1) {
            throw new IllegalArgumentException("maxEntities must be positive");
        }
        this.maxEntities = maxEntities;
        this.items = new Object[maxEntities];
        this.keys = new double[maxEntities];
    }

    /**
     * Resets the planner to the frame budget left after visible captures.
     *
     * @return whether any off-frustum candidate can be admitted
     */
    public boolean begin(int visibleCaptureCount) {
        int budget = maxEntities - Math.max(0, visibleCaptureCount);
        if (budget <= 0) {
            clear();
            return false;
        }
        clear();
        limit = budget;
        accepting = true;
        return true;
    }

    public void offer(T candidate, double distanceSquared, double maxDistanceSquared, boolean ownsLight) {
        if (!accepting || candidate == null || !admits(distanceSquared, maxDistanceSquared, ownsLight)) {
            return;
        }
        double key = priority(distanceSquared, ownsLight);
        if (size < limit) {
            int idx = size++;
            items[idx] = candidate;
            keys[idx] = key;
            siftUpMax(idx);
            return;
        }
        overflowCount++;
        if (key < keys[0]) {
            items[0] = candidate;
            keys[0] = key;
            siftDownMax(0);
        }
    }

    public int size() { return size; }

    @SuppressWarnings("unchecked")
    public T get(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return (T) items[index];
    }

    public int overflowCount() { return overflowCount; }

    public void clear() {
        Arrays.fill(items, 0, size, null);
        size = 0;
        limit = 0;
        overflowCount = 0;
        accepting = false;
    }

    public static boolean admits(double distanceSquared, double maxDistanceSquared, boolean ownsLight) {
        return ownsLight || distanceSquared <= maxDistanceSquared;
    }

    /**
     * Lower values win. A light owner ranks ahead of every non-owner, while
     * owners and non-owners each retain nearest-first ordering.
     */
    public static double priority(double distanceSquared, boolean ownsLight) {
        return ownsLight ? -1.0 / (1.0 + Math.max(0.0, distanceSquared)) : distanceSquared;
    }

    private void siftUpMax(int index) {
        Object item = items[index];
        double key = keys[index];
        while (index > 0) {
            int parent = (index - 1) >>> 1;
            if (keys[parent] >= key) break;
            items[index] = items[parent];
            keys[index] = keys[parent];
            index = parent;
        }
        items[index] = item;
        keys[index] = key;
    }

    private void siftDownMax(int index) {
        Object item = items[index];
        double key = keys[index];
        int half = size >>> 1;
        while (index < half) {
            int child = (index << 1) + 1;
            int right = child + 1;
            if (right < size && keys[right] > keys[child]) {
                child = right;
            }
            if (key >= keys[child]) break;
            items[index] = items[child];
            keys[index] = keys[child];
            index = child;
        }
        items[index] = item;
        keys[index] = key;
    }
}
