/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry and plain-text persistence store for custom RTX atmosphere zones.
 * Multiple zones targeting the same channel merge via {@link Math#max(float, float)}.
 */
public final class ZoneRegistry {
    private final ConcurrentHashMap<String, ZoneDefinition> zones = new ConcurrentHashMap<>();

    public void define(ZoneDefinition zone) {
        zones.put(zone.name().toLowerCase(Locale.ROOT), zone);
    }

    public ZoneDefinition remove(String name) {
        if (name == null) return null;
        return zones.remove(name.trim().toLowerCase(Locale.ROOT));
    }

    public void clear() {
        zones.clear();
    }

    public int size() {
        return zones.size();
    }

    public List<ZoneDefinition> list() {
        var result = new ArrayList<>(zones.values());
        result.sort(Comparator.comparing(ZoneDefinition::name, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** Evaluates merged channel weights for the given dimension and camera position. */
    public Map<String, Float> channelWeights(int dimensionId, double x, double y, double z) {
        if (zones.isEmpty()) return Map.of();
        Map<String, Float> weights = null;
        for (ZoneDefinition zone : zones.values()) {
            float w = zone.weight(dimensionId, x, y, z);
            if (w <= 0.0f) continue;
            if (weights == null) weights = new HashMap<>(4);
            weights.merge(zone.channel(), w, Math::max);
        }
        return weights == null ? Map.of() : weights;
    }

    /** Loads zones from a plain-text config file (replaces existing registry contents). */
    public int loadFromFile(Path file) throws IOException {
        zones.clear();
        if (file == null || !Files.isRegularFile(file)) return 0;
        int loaded = 0;
        for (String rawLine : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] tokens = line.split("\\s+");
            int offset = (tokens.length > 0 && "define".equalsIgnoreCase(tokens[0])) ? 1 : 0;
            try {
                ZoneDefinition zone = ZoneDefinition.parseArgs(tokens, offset, 0.0, 64.0, 0.0, null);
                define(zone);
                loaded++;
            } catch (IllegalArgumentException ignored) {
                // Skip malformed user lines without failing valid zones.
            }
        }
        return loaded;
    }

    /** Persists all registered zones atomically to a plain-text config file. */
    public void saveToFile(Path file) throws IOException {
        if (file == null) return;
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        var lines = new ArrayList<String>(zones.size() + 3);
        lines.add("# RTX Remix custom atmosphere zones for GTNH");
        lines.add("# Format: <name> [--center x y z --inner r --outer r | --box x1 y1 z1 x2 y2 z2 --fade d] --dim <id|any> --channel mc.zone.<stem>");
        for (ZoneDefinition zone : list()) {
            lines.add(zone.toCanonicalLine());
        }
        Path tmp = Files.createTempFile(parent, "rtx-zones", ".tmp");
        try {
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
