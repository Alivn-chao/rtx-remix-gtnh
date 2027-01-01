/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/**
 * FIFO queue for pacing chunk/section unloads across frames so dimension changes and
 * fast flight do not cause mass synchronous destruction hitches.
 *
 * <p>Ported from upstream Community Edition {@code PacedUnloadQueue}.</p>
 */
public final class PacedUnloadQueue {
    private final ArrayDeque<Long> queue = new ArrayDeque<>();
    private final HashSet<Long> queued = new HashSet<>();
    private final HashSet<Long> heldWhilePending = new HashSet<>();

    public void enqueue(long key) {
        if (heldWhilePending.contains(key)) return;
        if (queued.add(key)) queue.addLast(key);
    }

    public boolean cancel(long key) {
        heldWhilePending.remove(key);
        if (!queued.remove(key)) return false;
        queue.remove(key);
        return true;
    }

    public void holdPending(long key) {
        cancel(key);
        heldWhilePending.add(key);
    }

    public boolean dropPending(long key, boolean unloadOwed) {
        if (!heldWhilePending.remove(key)) return false;
        if (unloadOwed) enqueue(key);
        return unloadOwed;
    }

    public int size() {
        return queue.size();
    }

    public void clear() {
        queue.clear();
        queued.clear();
        heldWhilePending.clear();
    }

    public int drainAll(LongConsumer send) {
        int sent = 0;
        while (!queue.isEmpty()) {
            long key = queue.removeFirst();
            queued.remove(key);
            send.accept(key);
            sent++;
        }
        return sent;
    }

    public int drain(int budget, LongPredicate lastChance, LongConsumer send) {
        int sent = 0;
        if (lastChance != null && !queue.isEmpty()) {
            Iterator<Long> it = queue.iterator();
            while (it.hasNext()) {
                long key = it.next();
                if (lastChance.test(key)) {
                    it.remove();
                    queued.remove(key);
                    send.accept(key);
                    sent++;
                }
            }
        }
        while (sent < budget && !queue.isEmpty()) {
            long key = queue.removeFirst();
            queued.remove(key);
            send.accept(key);
            sent++;
        }
        return sent;
    }
}
