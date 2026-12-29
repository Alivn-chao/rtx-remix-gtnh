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
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** JSON persistence for a world's named {@link StillShot} catalog. */
public final class StillShotCodec {
    public static final int FORMAT_VERSION = 1;

    private StillShotCodec() {}

    public static String encode(Map<String, StillShot> shots) {
        var sb = new StringBuilder(256);
        sb.append("{\n  \"version\": ").append(FORMAT_VERSION).append(",\n  \"shots\": {\n");
        int idx = 0;
        int total = shots.size();
        for (StillShot s : shots.values()) {
            sb.append("    \"").append(s.name()).append("\": {\n");
            sb.append("      \"dimension\": ").append(s.dimensionId()).append(",\n");
            sb.append(String.format(Locale.ROOT, "      \"x\": %.6f,\n", s.x()));
            sb.append(String.format(Locale.ROOT, "      \"y\": %.6f,\n", s.y()));
            sb.append(String.format(Locale.ROOT, "      \"z\": %.6f,\n", s.z()));
            sb.append(String.format(Locale.ROOT, "      \"yaw\": %.4f,\n", s.yaw()));
            sb.append(String.format(Locale.ROOT, "      \"pitch\": %.4f,\n", s.pitch()));
            sb.append("      \"timeOfDay\": ").append(s.timeOfDay()).append(",\n");
            sb.append(String.format(Locale.ROOT, "      \"fov\": %.2f\n", s.fov()));
            sb.append(++idx < total ? "    },\n" : "    }\n");
        }
        sb.append("  }\n}\n");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, StillShot> decode(String json) {
        Object parsed = BlockLightRuleSpec.parseJsonValue(json);
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("StillShot catalog must be a JSON object");
        }
        Object shotsObj = root.get("shots");
        if (!(shotsObj instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("StillShot catalog missing 'shots' object");
        }
        var out = new LinkedHashMap<String, StillShot>();
        for (var entry : map.entrySet()) {
            String name = String.valueOf(entry.getKey());
            if (!(entry.getValue() instanceof Map<?, ?> m)) continue;
            int dim = num(m, "dimension", 0).intValue();
            double x = reqNum(m, "x", name);
            double y = reqNum(m, "y", name);
            double z = reqNum(m, "z", name);
            float yaw = (float) reqNum(m, "yaw", name);
            float pitch = (float) reqNum(m, "pitch", name);
            long tod = num(m, "timeOfDay", 6000L).longValue();
            float fov = num(m, "fov", 70.0).floatValue();
            out.put(name, new StillShot(name, dim, x, y, z, yaw, pitch, tod, fov));
        }
        return out;
    }

    public static Map<String, StillShot> load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return new LinkedHashMap<>();
        return decode(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static void save(Path file, Map<String, StillShot> shots) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "stillshots", ".tmp");
        try {
            Files.writeString(tmp, encode(shots), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static double reqNum(Map<?, ?> m, String key, String shotName) {
        Object v = m.get(key);
        if (!(v instanceof Number n)) {
            throw new IllegalArgumentException("StillShot '" + shotName + "' missing numeric '" + key + "'");
        }
        return n.doubleValue();
    }

    private static Number num(Map<?, ?> m, String key, Number fallback) {
        Object v = m.get(key);
        return v instanceof Number n ? n : fallback;
    }
}
