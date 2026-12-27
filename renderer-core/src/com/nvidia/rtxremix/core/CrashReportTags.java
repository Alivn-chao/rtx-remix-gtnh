/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds {@code rtx.crashReporting.sentryTags} so runtime crash reports identify
 * this mod, Minecraft version, and loader instead of {@code java.exe}.
 */
public final class CrashReportTags {
    public static final String OPTION = "rtx.crashReporting.sentryTags";

    private static final String GAME = "rtx-remix-gtnh";
    private static final Pattern BUILD_VERSION =
            Pattern.compile("(.+)-\\d{12}-([0-9a-f]{7,40}(?:-dirty)?)");
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9._+-]{1,64}");

    private CrashReportTags() {}

    public static String optionValue(String modVersion, String minecraftVersion, String loaderId) {
        StringBuilder value = new StringBuilder();
        append(value, "game", GAME);
        Matcher build = BUILD_VERSION.matcher(modVersion == null ? "" : modVersion);
        if (build.matches()) {
            append(value, "version", build.group(1));
            append(value, "commit", build.group(2));
        } else {
            append(value, "version", modVersion);
        }
        append(value, "mc_version", minecraftVersion);
        append(value, "loader", loaderId);
        return value.toString();
    }

    private static void append(StringBuilder option, String key, String value) {
        if (value == null || !VALUE.matcher(value).matches()) return;
        if (option.length() > 0) option.append(';');
        option.append(key).append('=').append(value);
    }
}
