/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Arrays;
import java.util.HashMap;

/**
 * Render-thread adaptation of TerrainState.ensureReachabilityOnce and localFloodFill.
 * A missing section can be air or an unpublished build in 1.7.10. Only a completed,
 * closed flood is allowed to exclude lights. This never gates geometry.
 */
public final class LightReachability {
    private static final int X = 1, Z = 16, Y = 256;
    private static final int[] STEP = {-X, X, -Z, Z, -Y, Y};
    private static final int[] SHIFT = {0, 0, 4, 4, 8, 8};
    private static final int SLICE = 8192;
    private static final int MAX_CELLS = 1 << 17;

    /** Built alongside block lights, published only with the matching mesh. Origins are in blocks. */
    public static final class Section {
        private final int x, y, z;
        private final long[] solid = new long[64];
        private final long[] visited = new long[64];
        private final Section[] edges = new Section[6];
        private long epoch;

        public Section(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public void markSolid(int x, int y, int z) {
            int i = local(x, y, z);
            solid[i >>> 6] |= 1L << i;
        }

        private boolean blocked(int i) { return (solid[i >>> 6] & (1L << i)) != 0; }
        private boolean visited(int i) { return (visited[i >>> 6] & (1L << i)) != 0; }

        private long neighborKey(int d) {
            int delta = (d & 1) == 0 ? -16 : 16;
            return TerrainSection.key(d < 2 ? x + delta : x, d >= 4 ? y + delta : y,
                    d == 2 || d == 3 ? z + delta : z);
        }
    }

    private final HashMap<Long, Section> sections = new HashMap<>();
    private final Section[] queue = new Section[SLICE];
    private final int[] indices = new int[SLICE];
    private int head, tail;
    private long epoch;
    private boolean dirty = true, complete;
    private int seedX, seedY, seedZ;
    private int lastX, lastY, lastZ;
    private String fallback = "empty";

    private static int local(int x, int y, int z) { return (y & 15) << 8 | (z & 15) << 4 | (x & 15); }

    public void replace(Section previous, Section next) {
        if (previous == null && next == null) return;
        Section location = next == null ? previous : next;
        long key = TerrainSection.key(location.x, location.y, location.z);
        Section old = sections.get(key);
        if (old == next || old != null && next != null && Arrays.equals(old.solid, next.solid)) return;
        if (next == null) sections.remove(key);
        else sections.put(key, next);
        for (int d = 0; d < 6; d++) {
            Section neighbor = sections.get(location.neighborKey(d));
            if (neighbor != null) neighbor.edges[d ^ 1] = next;
            if (next != null) next.edges[d] = neighbor;
        }
        // A closed flood also stamps the solid boundary it touched. Remote changes cannot open it.
        if (!complete || old != null && old.epoch == epoch) dirty = true;
    }

    public void clear() {
        sections.clear();
        clearQueue();
        dirty = true;
        complete = false;
    }

    private void clearQueue() {
        if (head != tail) Arrays.fill(queue, null);
        head = tail = 0;
    }

    private Section section(int x, int y, int z) {
        return sections.get(TerrainSection.key(x & ~15, y & ~15, z & ~15));
    }

    /** True when the retained selection must be gathered again. No partial result is observable. */
    public boolean ensureReachabilityOnce(int x, int y, int z, boolean pending) {
        boolean prior = complete;
        boolean moved = seedX != x || seedY != y || seedZ != z;
        if (!dirty && complete) {
            // The mask and mesh share the publication boundary. An unrelated queued build
            // cannot change this closed room. A changed wall or retirement dirties it in replace.
            if (!moved) return false;
            Section s = section(x, y, z);
            if (s != null && s.epoch == epoch && s.visited(local(x, y, z))) {
                seedX = x;
                seedY = y;
                seedZ = z;
                return false;
            }
        }
        if (pending) {
            fallback = "pending";
            clearQueue();
            dirty = true;
            complete = false;
            return prior;
        }
        if (dirty || moved) {
            Section start = section(x, y, z);
            int i = local(x, y, z);
            seedX = x;
            seedY = y;
            seedZ = z;
            if (dirty || start == null || start.epoch != epoch || !start.visited(i)) {
                clearQueue();
                dirty = complete = false;
                if (start == null || start.blocked(i)) {
                    fallback = start == null ? "no-seed" : "blocked-seed";
                    return prior;
                }
                fallback = "building";
                epoch++;
                offer(start, i);
            }
        }
        if (head == tail) return prior != complete;
        int end = head + SLICE;
        while (head < tail && head < end) {
            int slot = head++ & (SLICE - 1);
            Section s = queue[slot];
            queue[slot] = null;
            int i = indices[slot];
            for (int d = 0; d < 6; d++) {
                int mask = 15 << SHIFT[d];
                int next = (i & ~mask) | ((i + STEP[d]) & mask);
                Section dst = next == i + STEP[d] ? s : s.edges[d];
                if (dst == null || !offer(dst, next)) {
                    fallback = dst == null ? "boundary" : "limit";
                    lastX = s.x + (i & 15);
                    lastY = s.y + (i >>> 8);
                    lastZ = s.z + ((i >>> 4) & 15);
                    clearQueue();
                    return prior;
                }
            }
        }
        complete = head == tail;
        return prior || complete;
    }

    private boolean offer(Section s, int i) {
        if (s.epoch != epoch) {
            Arrays.fill(s.visited, 0);
            s.epoch = epoch;
        }
        if (s.visited(i) || s.blocked(i)) return true;
        if (tail - head == queue.length || tail == MAX_CELLS) return false;
        s.visited[i >>> 6] |= 1L << i;
        int slot = tail++ & (SLICE - 1);
        queue[slot] = s;
        indices[slot] = i;
        return true;
    }

    public boolean complete() { return complete; }

    public String status() {
        if (complete) return "closed:" + tail;
        return fallback.equals("boundary") ? fallback + ":" + lastX + "/" + lastY + "/" + lastZ : fallback;
    }

    /** Test the actual emission point, including the offset on a one-sided face. */
    public boolean reachable(int x, int y, int z) {
        if (!complete) return true;
        Section s = section(x, y, z);
        if (s == null) return true;
        int i = local(x, y, z);
        return s.blocked(i) || s.epoch == epoch && s.visited(i);
    }
}
