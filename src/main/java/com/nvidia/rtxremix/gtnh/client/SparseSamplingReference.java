/*
 * Copyright (c) 2025-2026, NVIDIA CORPORATION. All rights reserved.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a
 * copy of this software and associated documentation files (the "Software"),
 * to deal in the Software without restriction, including without limitation
 * the rights to use, copy, modify, merge, publish, distribute, sublicense,
 * and/or sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.  IN NO EVENT SHALL
 * THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
 * DEALINGS IN THE SOFTWARE.
 */
package com.nvidia.rtxremix.gtnh.client;

/** Read-only port of the rate gate in dxvk-remix 98b84ec8, rtx_sparse_rendering.cpp.
 * The paired Runtime exposes resolved settings, not device capability, capacity or dispatch. */
final class SparseSamplingReference {
    private static final float MIN_RATE = 1f / 16f;
    private static final float REFERENCE_PIXELS = 2227f * 1238f;

    private SparseSamplingReference() {}

    static String describe(RuntimeSampling config, int width, int height) {
        float rate = calculateSamplingRate(config, width, height);
        float limit = config.sparseNumber("maxSamplingRate", MIN_RATE);
        return "preGateRate=" + (Float.isFinite(rate) ? Float.toString(rate) : "n/a")
                + " configGate=" + configGate(config, rate, limit);
    }

    // Match the public SparseRendering::isEnabledByOptions before the rate gate.
    // The device's atomic capabilities and allocated capacity are not API settings.
    private static String configGate(RuntimeSampling config, float rate, float limit) {
        String enabled = config.value("rtx.sparseRendering.enableSparseRendering");
        String mode = config.value("rtx.sparseRendering.mode");
        String rr = config.value("rtx.enableRayReconstruction");
        String upscaler = config.value("rtx.upscalerType");
        String indirect = config.value("rtx.integrateIndirectMode");
        if ("false".equalsIgnoreCase(enabled) || "0".equals(mode)) return "disabled";
        if (!"1".equals(mode) && !"2".equals(mode)) return "n/a";
        if ("false".equalsIgnoreCase(rr) || switch (upscaler) {
            case "0", "2", "3", "4" -> true;
            default -> false;
        }) return "requires-DLSS-RR";
        if ("1".equals(indirect)) return "ReSTIR-GI";
        if (rate > limit) return "above-maxSamplingRate";
        if (!"true".equalsIgnoreCase(enabled) || !"true".equalsIgnoreCase(rr) || !"1".equals(upscaler)
                || !Float.isFinite(rate) || !Float.isFinite(limit)) return "n/a";
        return switch (indirect) {
            case "0", "2", "3" -> "check-device-and-capacity";
            default -> "n/a";
        };
    }

    // SparseRendering::calculateSamplingRate uses the primary trace extent before any upscaling.
    // Never insert current public defaults for options missing from a different DLL.
    static float calculateSamplingRate(RuntimeSampling config, int width, int height) {
        float rate = config.sparseNumber("samplingRate", MIN_RATE);
        String adaptive = config.value("rtx.sparseRendering.enableAdaptiveSamplingRate");
        if ("false".equalsIgnoreCase(adaptive)) return rate;
        if (!"true".equalsIgnoreCase(adaptive) || width <= 0 || height <= 0) return Float.NaN;
        float exponent = config.sparseNumber("samplingRateResolutionExponent", 0f);
        float quality = config.sparseNumber("quality", 0f);
        if (!Float.isFinite(rate) || !Float.isFinite(exponent) || !Float.isFinite(quality)) return Float.NaN;
        float scaled = rate * (float) Math.pow(REFERENCE_PIXELS / ((long) width * height), exponent);
        float calculated = Math.max(MIN_RATE, Math.min(scaled, 1f));
        float bound = quality >= 0.5f ? 1f : MIN_RATE;
        float adjusted = calculated * (float) Math.pow(bound / calculated, Math.abs(2f * quality - 1f));
        return Math.max(Math.min(calculated, bound), Math.min(adjusted, Math.max(calculated, bound)));
    }
}
