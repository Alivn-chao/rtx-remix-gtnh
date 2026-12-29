/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.regex.Pattern;

/** Strict filename-safe identifiers for saved CameraPaths and StillShots. */
public final class CameraNames {
    private static final Pattern VALID = Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    private CameraNames() {}

    public static boolean isValid(String name) {
        return name != null && VALID.matcher(name).matches();
    }

    public static String requireValid(String name) {
        if (!isValid(name)) {
            throw new IllegalArgumentException(
                    "Invalid name '" + name + "': must be 1-64 characters of [a-zA-Z0-9_-]");
        }
        return name;
    }

    /** Produces a safe directory key for a world/server name. */
    public static String sanitizeWorldKey(String raw) {
        if (raw == null || raw.isBlank()) return "default";
        var sb = new StringBuilder(Math.min(64, raw.length()));
        for (int i = 0; i < raw.length() && sb.length() < 64; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String key = sb.toString();
        return key.isEmpty() ? "default" : key;
    }
}
