/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.core.CameraPath.Waypoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dependency-free JSON v1 serializer &amp; deserializer for {@link CameraPath},
 * matching upstream CE schema ({@code "version": 1, "interpolation": "catmull-rom"}).
 */
public final class CameraPathCodec {
    public static final int FORMAT_VERSION = 1;
    public static final String INTERPOLATION = "catmull-rom";

    private CameraPathCodec() {}

    public static String encode(CameraPath path) {
        var sb = new StringBuilder(512);
        sb.append("{\n");
        sb.append("  \"version\": ").append(FORMAT_VERSION).append(",\n");
        sb.append("  \"interpolation\": \"").append(INTERPOLATION).append("\",\n");
        sb.append("  \"waypoints\": [\n");
        List<Waypoint> wps = path.waypoints();
        for (int i = 0; i < wps.size(); i++) {
            Waypoint w = wps.get(i);
            sb.append("    {\n");
            sb.append(String.format(Locale.ROOT, "      \"t\": %.6f,\n", w.timeSeconds()));
            sb.append(String.format(Locale.ROOT, "      \"x\": %.6f,\n", w.x()));
            sb.append(String.format(Locale.ROOT, "      \"y\": %.6f,\n", w.y()));
            sb.append(String.format(Locale.ROOT, "      \"z\": %.6f,\n", w.z()));
            sb.append(String.format(Locale.ROOT, "      \"yaw\": %.4f,\n", w.yaw()));
            sb.append(String.format(Locale.ROOT, "      \"pitch\": %.4f,\n", w.pitch()));
            sb.append(String.format(Locale.ROOT, "      \"timeOfDay\": %.2f", w.timeOfDay()));
            if (w.fov() != null) {
                sb.append(String.format(Locale.ROOT, ",\n      \"fov\": %.2f\n", w.fov()));
            } else {
                sb.append('\n');
            }
            sb.append(i + 1 < wps.size() ? "    },\n" : "    }\n");
        }
        sb.append("  ]\n}\n");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    public static CameraPath decode(String json) {
        Object parsed = BlockLightRuleSpec.parseJsonValue(json);
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("CameraPath root must be a JSON object");
        }
        Object verObj = root.get("version");
        if (verObj instanceof Number n && n.intValue() != FORMAT_VERSION) {
            throw new IllegalArgumentException("Unsupported CameraPath version: " + n.intValue());
        }
        Object wpsObj = root.get("waypoints");
        if (!(wpsObj instanceof List<?> list) || list.size() < 2) {
            throw new IllegalArgumentException("CameraPath requires a waypoints array with at least 2 entries");
        }
        var waypoints = new ArrayList<Waypoint>(list.size());
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("Waypoint[" + i + "] must be an object");
            }
            double t = reqNum(m, "t", i);
            double x = reqNum(m, "x", i);
            double y = reqNum(m, "y", i);
            double z = reqNum(m, "z", i);
            double yaw = reqNum(m, "yaw", i);
            double pitch = reqNum(m, "pitch", i);
            double tod = m.get("timeOfDay") instanceof Number n ? n.doubleValue() : 6000.0;
            Double fov = m.get("fov") instanceof Number n ? n.doubleValue() : null;
            waypoints.add(new Waypoint(t, x, y, z, yaw, pitch, tod, fov));
        }
        return new CameraPath(waypoints);
    }

    public static void write(Path file, CameraPath path) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "campath", ".tmp");
        try {
            Files.writeString(tmp, encode(path), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static CameraPath read(Path file) throws IOException {
        return decode(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static double reqNum(Map<?, ?> m, String key, int idx) {
        Object v = m.get(key);
        if (!(v instanceof Number n)) {
            throw new IllegalArgumentException("Waypoint[" + idx + "] missing numeric '" + key + "'");
        }
        return n.doubleValue();
    }
}
