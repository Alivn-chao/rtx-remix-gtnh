/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.FrameTimeHistogram;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentText;

/**
 * In-game frame-time benchmark runner backed by {@link FrameTimeHistogram}.
 * Supports timed runs ({@code /rtxremix bench start [seconds]}) and camera-path runs
 * ({@code /rtxremix bench path <name>}).
 */
final class BenchmarkSession {
    private final FrameTimeHistogram histogram = new FrameTimeHistogram();
    private boolean active;
    private boolean trackCameraPath;
    private String label = "manual";
    private long deadlineNanos;
    private long lastFrameNanos;
    private String lastSummary = "No benchmark completed yet.";

    String startTimed(double seconds) {
        if (!Double.isFinite(seconds) || seconds <= 0.0) {
            return "RTX Remix bench duration must be a positive finite number of seconds.";
        }
        double clamped = Math.max(2.0, Math.min(300.0, seconds));
        histogram.reset();
        active = true;
        trackCameraPath = false;
        label = String.format(java.util.Locale.ROOT, "%.0fs", clamped);
        lastFrameNanos = 0L;
        deadlineNanos = System.nanoTime() + (long) (clamped * 1.0e9);
        return "RTX Remix bench started (" + label + "). Run '/rtxremix bench stop' anytime to finish early.";
    }

    String startCameraPath(String pathName) {
        if (CameraDirector.isControllingView()) {
            return "RTX Remix bench cannot start a new path during camera playback.";
        }
        String playResult = CameraDirector.handleCamCommand(new String[]{"cam", "play", pathName});
        if (!CameraDirector.isControllingView()) {
            return "RTX Remix bench path failed: " + playResult;
        }
        histogram.reset();
        active = true;
        trackCameraPath = true;
        label = "path:" + pathName;
        lastFrameNanos = 0L;
        deadlineNanos = 0L;
        return "RTX Remix bench started on camera path '" + pathName + "'.";
    }

    String stop() {
        if (!active) return lastSummary;
        active = false;
        trackCameraPath = false;
        lastSummary = histogram.formatSummary(label);
        RemixClient.LOG.info("{}", lastSummary);
        return lastSummary;
    }

    String status() {
        if (!active) return lastSummary;
        return histogram.formatSummary(label + " [running]");
    }

    void onFrame(long nowNanos) {
        if (!active) return;
        if (lastFrameNanos != 0L) {
            histogram.add(nowNanos - lastFrameNanos);
        }
        lastFrameNanos = nowNanos;
        boolean finished = trackCameraPath ? !CameraDirector.isControllingView()
                : nowNanos - deadlineNanos >= 0L;
        if (finished) {
            String summary = stop();
            var mc = Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null) {
                mc.thePlayer.addChatMessage(new ChatComponentText(summary));
            }
        }
    }

    void reset() {
        active = false;
        trackCameraPath = false;
        lastFrameNanos = 0L;
        histogram.reset();
    }
}
