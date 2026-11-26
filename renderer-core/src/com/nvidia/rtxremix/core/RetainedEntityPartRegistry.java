/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Retains a render-thread value for each visible owner identity and stable part slot. */
public final class RetainedEntityPartRegistry<O, V> {
    private final Map<O, Map<Integer, Entry<V>>> owners = new IdentityHashMap<>();
    private final Consumer<? super V> retire;
    private long frame;
    private boolean open;

    public RetainedEntityPartRegistry(Consumer<? super V> retire) {
        this.retire = retire;
    }

    public void beginFrame() {
        if (open) throw new IllegalStateException("Entity capture frame already open");
        frame++;
        open = true;
    }

    public V retain(O owner, int slot, Supplier<? extends V> create) {
        if (!open) throw new IllegalStateException("Entity capture frame is closed");
        var parts = owners.computeIfAbsent(owner, ignored -> new HashMap<>());
        var entry = parts.computeIfAbsent(slot, ignored -> new Entry<>(create.get()));
        entry.lastSeen = frame;
        return entry.value;
    }

    public void endFrame() {
        if (!open) throw new IllegalStateException("Entity capture frame is closed");
        open = false;
        retireParts(false);
    }

    public void clear() {
        open = false;
        retireParts(true);
    }

    private void retireParts(boolean all) {
        Throwable failure = null;
        var ownersIt = owners.values().iterator();
        while (ownersIt.hasNext()) {
            var parts = ownersIt.next();
            var partsIt = parts.values().iterator();
            while (partsIt.hasNext()) {
                var entry = partsIt.next();
                if (all || entry.lastSeen != frame) {
                    try {
                        retire.accept(entry.value);
                    } catch (RuntimeException | LinkageError error) {
                        // Keep the failed entry available for a later retirement attempt.
                        if (failure == null) failure = error;
                        else if (failure != error) failure.addSuppressed(error);
                        continue;
                    }
                    partsIt.remove();
                }
            }
            if (parts.isEmpty()) ownersIt.remove();
        }
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof LinkageError error) throw error;
    }

    private static final class Entry<V> {
        private final V value;
        private long lastSeen;

        private Entry(V value) { this.value = value; }
    }
}
