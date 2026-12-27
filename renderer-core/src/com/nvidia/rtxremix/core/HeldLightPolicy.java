/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Single decision point for whether a held light-emitting item is burning:
 * its dynamic analytic light, its procedural flame and smoke, and its
 * emissive torch head.
 *
 * <p>Ported directly from upstream {@code HeldLightPolicy} ({@code 70fa366}).</p>
 */
public final class HeldLightPolicy {
    private static volatile boolean localHeldLightsOff = false;
    private static volatile boolean flamesAllowedUnderwater = false;
    private static volatile boolean firstPersonSmokeEnabled = true;

    private HeldLightPolicy() {}

    /**
     * The local player's switch puts out everything in their hands; water puts
     * out open flames in anyone's hands unless flames are allowed under water.
     */
    public static boolean isLit(boolean localPlayer, boolean heldLightsOff,
            boolean openFlame, boolean submerged, boolean allowUnderwaterFlames) {
        if (localPlayer && heldLightsOff) return false;
        return !(openFlame && submerged && !allowUnderwaterFlames);
    }

    public static boolean isLit(boolean localPlayer, boolean openFlame, boolean submerged) {
        return isLit(localPlayer, localHeldLightsOff, openFlame, submerged, flamesAllowedUnderwater);
    }

    public static boolean isLocalHeldLightsOff() { return localHeldLightsOff; }

    public static void setLocalHeldLightsOff(boolean off) { localHeldLightsOff = off; }

    /** Puts the local player's held lights out, or relights them; returns the new off state. */
    public static boolean toggleLocalHeldLights() {
        boolean next = !localHeldLightsOff;
        localHeldLightsOff = next;
        return next;
    }

    public static boolean areFlamesAllowedUnderwater() { return flamesAllowedUnderwater; }

    public static void setFlamesAllowedUnderwater(boolean allowed) { flamesAllowedUnderwater = allowed; }

    public static boolean isFirstPersonSmokeEnabled() { return firstPersonSmokeEnabled; }

    public static void setFirstPersonSmokeEnabled(boolean enabled) { firstPersonSmokeEnabled = enabled; }
}
