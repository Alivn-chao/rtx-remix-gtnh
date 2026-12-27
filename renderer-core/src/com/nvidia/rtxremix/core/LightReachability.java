/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;

/**
 * Render-thread adaptation of TerrainState.ensureReachabilityOnce and localFloodFill.
 * A missing section can be air or an unpublished build in 1.7.10. Only a completed,
 * closed flood is allowed to exclude lights. When the camera reached an open
 * boundary we can still prove a light trapped inside one section by flooding
 * inwards from every face of that section. This never gates geometry.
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
        // Includes both air reached by the flood and the blocking faces that stopped it.
        private final long[] examined = new long[64];
        private final Section[] edges = new Section[6];
        // Built lazily for queried sections. Set bits include solids and all air with a route to any face.
        private long[] exterior;
        private boolean hasSolid;
        private long epoch;

        public Section(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public void markSolid(int x, int y, int z) {
            int i = local(x, y, z);
            solid[i >>> 6] |= 1L << i;
            hasSolid = true;
            exterior = null;
        }

        private boolean blocked(int i) { return (solid[i >>> 6] & (1L << i)) != 0; }
        private boolean examined(int i) { return (examined[i >>> 6] & (1L << i)) != 0; }

        private boolean connects(long flood, int i) {
            return epoch == flood && examined(i) && !blocked(i);
        }

        private boolean changed(Section replacement, long[] mask) {
            if (replacement == null) return true;
            for (int i = 0; i < mask.length; i++) {
                if (((solid[i] ^ replacement.solid[i]) & mask[i]) != 0) return true;
            }
            return false;
        }

        private boolean exits(int i) {
            return (exterior[i >>> 6] & (1L << i)) != 0;
        }

        private void floodFromFaces(int[] work) {
            exterior = solid.clone();
            int end = 0;
            for (int i = 0; i < 4096; i++) {
                int lx = i & 15, ly = i >>> 8, lz = (i >>> 4) & 15;
                if ((lx == 0 || lx == 15 || ly == 0 || ly == 15 || lz == 0 || lz == 15) && !blocked(i)) {
                    exterior[i >>> 6] |= 1L << i;
                    work[end++] = i;
                }
            }
            for (int pos = 0; pos < end; pos++) {
                int i = work[pos];
                for (int d = 0; d < STEP.length; d++) {
                    int next = i + STEP[d];
                    if (((i ^ next) & ~(15 << SHIFT[d])) != 0 || exits(next)) continue;
                    exterior[next >>> 6] |= 1L << next;
                    work[end++] = next;
                }
            }
        }

        private long neighborKey(int d) {
            int delta = (d & 1) == 0 ? -16 : 16;
            return TerrainSection.key(d < 2 ? x + delta : x, d >= 4 ? y + delta : y,
                    d == 2 || d == 3 ? z + delta : z);
        }
    }

    private final HashMap<Long, Section> sections = new HashMap<>();
    // A queried emitter outside the closed flood can change from unknown/solid
    // (conservatively kept) to disconnected air without changing the camera room.
    private final HashMap<Long, long[]> emissionChecks = new HashMap<>();
    // Queue keys, not section references. A replacement before its turn must use the new mask.
    private final LinkedHashSet<Long> pendingLocal = new LinkedHashSet<>();
    private boolean boundary, selectionDirty;
    private long localFloods;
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
        if (next != null) next.epoch = 0;
        if (!complete()) {
            if (boundary && emissionChecks.containsKey(key)) selectionDirty = true;
            dirty = true;
        } else {
            if (old != null && old.epoch == epoch) {
                if (old.changed(next, old.examined)) {
                    dirty = true;
                } else {
                    // Replacing blocks behind the wall preserves the exact same component.
                    System.arraycopy(old.examined, 0, next.examined, 0, old.examined.length);
                    next.epoch = epoch;
                }
            }
            long[] checks = emissionChecks.get(key);
            if (checks != null && (old == null || old.changed(next, checks))) selectionDirty = true;
        }
        if (next == null) sections.remove(key);
        else sections.put(key, next);
        for (int d = 0; d < 6; d++) {
            Section neighbor = sections.get(location.neighborKey(d));
            if (neighbor != null) neighbor.edges[d ^ 1] = next;
            if (next != null) next.edges[d] = neighbor;
        }
    }

    public void clear() {
        sections.clear();
        emissionChecks.clear();
        pendingLocal.clear();
        boundary = selectionDirty = false;
        localFloods = 0;
        fallback = "empty";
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
        boolean previousBoundary = boundary;
        boolean refresh = advanceCamera(x, y, z, pending) || selectionDirty;
        selectionDirty = false;
        if (previousBoundary != boundary) {
            emissionChecks.clear();
            pendingLocal.clear();
            refresh = true;
        }
        // The camera flood released its queue on reaching the boundary. Spend at most
        // one additional slice on complete section masks, reusing its index storage.
        if (boundary && !pendingLocal.isEmpty()) {
            var keys = pendingLocal.iterator();
            for (int remaining = SLICE; remaining >= 4096 && keys.hasNext(); remaining -= 4096) {
                Long key = keys.next();
                keys.remove();
                Section section = sections.get(key);
                long[] queried = emissionChecks.get(key);
                if (section == null || queried == null) continue;
                if (section.exterior == null) {
                    section.floodFromFaces(indices);
                    localFloods++;
                }
                for (int i = 0; i < queried.length; i++) {
                    if ((queried[i] & ~section.exterior[i]) != 0) {
                        refresh = true;
                        break;
                    }
                }
            }
        }
        return refresh;
    }

    private boolean advanceCamera(int x, int y, int z, boolean pending) {
        boolean prior = complete;
        boolean moved = seedX != x || seedY != y || seedZ != z;
        if (complete()) {
            // The mask and mesh share the publication boundary. An unrelated queued build
            // cannot change this closed room. A changed wall or retirement dirties it in replace.
            if (!moved) return false;
            Section s = section(x, y, z);
            if (s != null && s.connects(epoch, local(x, y, z))) {
                seedX = x;
                seedY = y;
                seedZ = z;
                return false;
            }
        }
        if (!boundary) emissionChecks.clear();
        if (pending) {
            boundary = false;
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
            if (dirty || start == null || !start.connects(epoch, i)) {
                clearQueue();
                dirty = complete = boundary = false;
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
                    boundary = dst == null;
                    fallback = boundary ? "boundary" : "limit";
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
            Arrays.fill(s.examined, 0);
            s.epoch = epoch;
        }
        if (s.examined(i)) return true;
        s.examined[i >>> 6] |= 1L << i;
        if (s.blocked(i)) return true;
        if (tail - head == queue.length || tail == MAX_CELLS) return false;
        int slot = tail++ & (SLICE - 1);
        queue[slot] = s;
        indices[slot] = i;
        return true;
    }

    public boolean complete() { return complete && !dirty; }

    public boolean canFilter() { return complete() || (boundary && !dirty); }

    /** Only the current set of emitting cells can affect the retained selection. */
    public void beginSelection() {
        if (boundary) emissionChecks.clear();
    }

    public String status() {
        if (complete()) return "closed:" + tail;
        if (complete) return "dirty";
        return boundary ? fallback + ":" + lastX + "/" + lastY + "/" + lastZ
                + " localFloods=" + localFloods + " localPending=" + pendingLocal.size() : fallback;
    }

    /** Test the actual emission point, including the offset on a one-sided face. */
    public boolean reachable(int x, int y, int z) {
        if (!canFilter()) return true;
        long key = TerrainSection.key(x & ~15, y & ~15, z & ~15);
        Section s = sections.get(key);
        int i = local(x, y, z);
        // During a boundary fallback even a previously visited point can become
        // enclosed after a wall edit. Remember its dependency before accepting it.
        boolean visited = s != null && s.epoch == epoch && s.examined(i);
        if (visited && !boundary) return true;
        long[] checks = emissionChecks.computeIfAbsent(key, ignored -> new long[64]);
        checks[i >>> 6] |= 1L << i;
        if (s == null || s.blocked(i)) return true;
        if (!boundary) return false;
        if (visited || !s.hasSolid) return true;
        if (s.exterior != null) return s.exits(i);
        pendingLocal.add(key);
        return true;
    }
}
