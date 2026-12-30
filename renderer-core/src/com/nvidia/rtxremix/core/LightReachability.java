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
 * boundary we can still prove a light trapped inside a section or a pair of
 * adjacent sections by flooding inwards from their outer faces. This never gates geometry.
 */
public final class LightReachability {
    private static final int X = 1, Z = 16, Y = 256;
    private static final int[] STEP = {-X, X, -Z, Z, -Y, Y};
    private static final int[] SHIFT = {0, 0, 4, 4, 8, 8};
    private static final byte[] FACES = new byte[4096];
    static {
        for (int i = 0; i < FACES.length; i++) {
            for (int d = 0; d < STEP.length; d++) {
                if (((i ^ (i + STEP[d])) & ~(15 << SHIFT[d])) != 0) FACES[i] |= (byte) (1 << d);
            }
        }
    }
    private static final int SLICE = 8192;
    private static final int MAX_CELLS = 1 << 17;

    /** Built alongside block lights, published only with the matching mesh. Origins are in blocks. */
    public static final class Section {
        private final int x, y, z;
        private final long[] solid = new long[64];
        // Includes both air reached by the flood and the blocking faces that stopped it.
        private final long[] examined = new long[64];
        private final Section[] edges = new Section[6];
        // Built lazily for queried sections. Each cleared bit has a complete proof of enclosure.
        private long[] exterior;
        // Only components touching exactly one boundary face can be closed by a pair.
        // Allocate a bitmap only for faces with at least one such component.
        private long[][] soleExit;
        // A component sealed by a pair can touch only their shared face. Keep that face's
        // delta so editing a different neighbor cannot temporarily bring sealed lamps back.
        private long[][] sealedByEdge;
        private int testedEdges;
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
            soleExit = null;
            sealedByEdge = null;
            testedEdges = 0;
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

        private void buildExterior(int[] work) {
            exterior = solid.clone();
            for (int i = 0; i < FACES.length; i++) {
                int faces = FACES[i];
                if (faces == 0 || exits(i)) continue;
                exterior[i >>> 6] |= 1L << i;
                work[0] = i;
                int end = flood(work, 1, -1, exterior, null);
                // The queue still holds this entire component, including its other exits.
                for (int j = 1; j < end && Integer.bitCount(faces) == 1; j++) faces |= FACES[work[j]];
                if (Integer.bitCount(faces) != 1) continue;
                int edge = Integer.numberOfTrailingZeros(faces);
                if (soleExit == null) soleExit = new long[6][];
                if (soleExit[edge] == null) soleExit[edge] = new long[64];
                long[] cells = soleExit[edge];
                for (int j = 0; j < end; j++) cells[work[j] >>> 6] |= 1L << work[j];
            }
        }

        private int seedFaces(int[] work, int end, long[] visited, int half, int shared) {
            System.arraycopy(solid, 0, visited, 0, solid.length);
            for (int i = 0; i < FACES.length; i++) {
                if ((FACES[i] & ~(1 << shared)) != 0 && !blocked(i)) {
                    visited[i >>> 6] |= 1L << i;
                    work[end++] = half | i;
                }
            }
            return end;
        }

        private void floodPair(int[] work, int shared, long[] first, long[] second) {
            int end = seedFaces(work, 0, first, 0, shared);
            end = edges[shared].seedFaces(work, end, second, 4096, shared ^ 1);
            flood(work, end, shared, first, second);
        }

        // Bit 12 selects the other section. The shared face is traversable only where the
        // exact two touching cells are open. Never use an earlier pair's result as a wall.
        private static int flood(int[] work, int end, int shared, long[] first, long[] second) {
            for (int pos = 0; pos < end; pos++) {
                int i = work[pos] & 4095, half = work[pos] & 4096;
                for (int d = 0; d < STEP.length; d++) {
                    int next = i + STEP[d], target = half;
                    if (((i ^ next) & ~(15 << SHIFT[d])) != 0) {
                        if (d != (shared ^ (half >>> 12))) continue;
                        next = i ^ (15 << SHIFT[d]);
                        target ^= 4096;
                    }
                    long[] visited = target == 0 ? first : second;
                    if ((visited[next >>> 6] & (1L << next)) != 0) continue;
                    visited[next >>> 6] |= 1L << next;
                    work[end++] = target | next;
                }
            }
            return end;
        }

        private boolean canTest(int d) {
            return (testedEdges & (1 << d)) == 0 && soleExit[d] != null
                    && edges[d] != null && edges[d].hasSolid;
        }

        private boolean needsPair(int i) {
            if (soleExit == null) return false;
            for (int d = 0; d < edges.length; d++) {
                if (canTest(d) && (soleExit[d][i >>> 6] & (1L << i)) != 0) return true;
            }
            return false;
        }

        private int nextEdge(long[] queried) {
            if (queried == null || soleExit == null) return -1;
            for (int d = 0; d < edges.length; d++) {
                if (!canTest(d)) continue;
                for (int j = 0; j < queried.length; j++) {
                    if ((queried[j] & soleExit[d][j]) != 0) return d;
                }
            }
            return -1;
        }

        private boolean applyPair(int edge, long[] open, long[] queried) {
            if (exterior == null || (testedEdges & (1 << edge)) != 0) return false;
            testedEdges |= 1 << edge;
            boolean changed = false;
            for (int j = 0; j < exterior.length; j++) {
                long sealed = exterior[j] & ~open[j];
                if (sealed == 0) continue;
                if (sealedByEdge == null) sealedByEdge = new long[6][];
                if (sealedByEdge[edge] == null) sealedByEdge[edge] = new long[64];
                sealedByEdge[edge][j] = sealed;
                if (queried != null && (queried[j] & sealed) != 0) changed = true;
                exterior[j] &= open[j];
            }
            return changed;
        }

        private boolean forgetPair(int edge, long[] queried) {
            testedEdges &= ~(1 << edge);
            if (sealedByEdge == null || sealedByEdge[edge] == null) return false;
            long[] released = sealedByEdge[edge];
            sealedByEdge[edge] = null;
            boolean changed = false;
            for (int j = 0; j < exterior.length; j++) {
                if (queried != null && (queried[j] & released[j]) != 0) changed = true;
                exterior[j] |= released[j];
            }
            return changed;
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
    private final LinkedHashSet<Long> pendingPairs = new LinkedHashSet<>();
    private final long[] first = new long[64], second = new long[64];
    private boolean boundary, selectionDirty;
    private long localFloods, pairFloods;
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
        if (next != null) {
            next.epoch = 0;
            for (int d = 0; d < 6; d++) next.forgetPair(d, null);
        }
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
            long neighborKey = location.neighborKey(d);
            Section neighbor = sections.get(neighborKey);
            if (neighbor != null) {
                int side = d ^ 1;
                neighbor.edges[side] = next;
                // A wall can change on the half with no emitter. A newly published neighbor
                // can also complete a proof that was impossible with a missing section.
                long[] queried = boundary ? emissionChecks.get(neighborKey) : null;
                selectionDirty |= neighbor.forgetPair(side, queried);
                if (next != null && neighbor.nextEdge(queried) >= 0) pendingPairs.add(neighborKey);
            }
            if (next != null) next.edges[d] = neighbor;
        }
    }

    public void clear() {
        sections.clear();
        emissionChecks.clear();
        pendingLocal.clear();
        pendingPairs.clear();
        boundary = selectionDirty = false;
        localFloods = pairFloods = 0;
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
            pendingPairs.clear();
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
                    section.buildExterior(indices);
                    localFloods++;
                }
                if (section.nextEdge(queried) >= 0) pendingPairs.add(key);
                for (int i = 0; i < queried.length; i++) {
                    if ((queried[i] & ~section.exterior[i]) != 0) {
                        refresh = true;
                        break;
                    }
                }
            }
        } else if (boundary && !pendingPairs.isEmpty()) {
            // A pair costs the entire 8192-cell slice. Give single-section proofs priority.
            var keys = pendingPairs.iterator();
            Long key = keys.next();
            keys.remove();
            Section section = sections.get(key);
            long[] queried = emissionChecks.get(key);
            int edge = section == null ? -1 : section.nextEdge(queried);
            if (edge >= 0) {
                section.floodPair(indices, edge, first, second);
                pairFloods++;
                refresh |= section.applyPair(edge, first, queried);
                refresh |= section.edges[edge].applyPair(edge ^ 1, second, emissionChecks.get(section.neighborKey(edge)));
                if (section.nextEdge(queried) >= 0) pendingPairs.add(key);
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
                // Even a failed seed abandons the old component. Otherwise returning to
                // any of its cells could reuse examined bits with an empty work queue.
                epoch++;
                if (start == null || start.blocked(i)) {
                    fallback = start == null ? "no-seed" : "blocked-seed";
                    return prior;
                }
                fallback = "building";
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
                + " pairFloods=" + pairFloods + " pairPending=" + pendingPairs.size()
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
        if (s.exterior != null) {
            if (!s.exits(i)) return false;
            if (s.needsPair(i)) pendingPairs.add(key);
            return true;
        }
        pendingLocal.add(key);
        return true;
    }
}
