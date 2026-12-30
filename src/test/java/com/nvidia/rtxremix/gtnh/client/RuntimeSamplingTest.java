package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeSamplingTest {
    private static Map<String, String> sparse() {
        return new HashMap<>(Map.of(
                "rtx.sparseRendering.enableSparseRendering", "True",
                "rtx.sparseRendering.mode", "1",
                "rtx.upscalerType", "1",
                "rtx.enableRayReconstruction", "True",
                "rtx.integrateIndirectMode", "3",
                "rtx.sparseRendering.enableAdaptiveSamplingRate", "True",
                "rtx.sparseRendering.samplingRate", "0.25",
                "rtx.sparseRendering.samplingRateResolutionExponent", "1",
                "rtx.sparseRendering.maxSamplingRate", "0.75",
                "rtx.sparseRendering.quality", "0.5"));
    }

    @Test void sparseModeCanDisableThePassEvenWhenTheEnableFlagIsSet() {
        var options = sparse();
        String mode = "rtx.sparseRendering.mode";
        for (String active : new String[]{"1", "2"}) {
            options.put(mode, active);
            assertTrue(SparseSamplingReference.describe(new RuntimeSampling(options::get), 2227, 1238)
                    .endsWith("configGate=check-device-and-capacity"));
        }
        options.put(mode, "0");
        options.put("rtx.sparseRendering.quality", "1");
        assertTrue(SparseSamplingReference.describe(new RuntimeSampling(options::get), 2227, 1238)
                .endsWith("configGate=disabled"));
        for (String unknown : new String[]{"3", "True", "", "-1"}) {
            options.put(mode, unknown);
            assertTrue(SparseSamplingReference.describe(new RuntimeSampling(options::get), 2227, 1238)
                    .endsWith("configGate=n/a"));
        }
        options.remove(mode);
        options.put("rtx.sparseRendering.enableSparseRendering", "False");
        assertTrue(SparseSamplingReference.describe(new RuntimeSampling(options::get), 2227, 1238)
                .endsWith("configGate=disabled"));
    }

    @Test void sparseReferenceUsesTraceExtentAndLogQualityRatherThanOutputSize() {
        var options = sparse();
        var config = new RuntimeSampling(options::get);
        assertEquals(0.25f, SparseSamplingReference.calculateSamplingRate(config, 2227, 1238));
        assertEquals(0.5f, SparseSamplingReference.calculateSamplingRate(config, 2227, 619));
        assertTrue(SparseSamplingReference.describe(config, 960, 540).contains("above-maxSamplingRate"));
        assertTrue(SparseSamplingReference.describe(config, 2560, 1440).contains("check-device-and-capacity"));
        for (int i = 0; i <= 4; i++) {
            options.put("rtx.sparseRendering.quality", Float.toString(i / 4f));
            float actual = SparseSamplingReference.calculateSamplingRate(new RuntimeSampling(options::get), 2227, 1238);
            assertEquals((1 << i) / 16f, actual, 1e-6);
        }
        options.put("rtx.sparseRendering.samplingRateResolutionExponent", "0");
        options.put("rtx.sparseRendering.quality", "0.5");
        assertEquals(0.25f, SparseSamplingReference.calculateSamplingRate(new RuntimeSampling(options::get), 960, 540));
    }

    @Test void fixedRateIgnoresAdaptiveKnobsAndOnlyStrictlyHigherRateIsExcluded() {
        var options = sparse();
        options.put("rtx.sparseRendering.enableAdaptiveSamplingRate", "false");
        options.remove("rtx.sparseRendering.quality");
        options.remove("rtx.sparseRendering.samplingRateResolutionExponent");
        options.put("rtx.sparseRendering.samplingRate", "0.75");
        assertEquals("preGateRate=0.75 configGate=check-device-and-capacity",
                SparseSamplingReference.describe(new RuntimeSampling(options::get), 640, 360));
        options.put("rtx.sparseRendering.samplingRate", "0.751");
        assertTrue(SparseSamplingReference.describe(new RuntimeSampling(options::get), 640, 360)
                .endsWith("above-maxSamplingRate"));
    }

    @Test void sparseReferenceNeverFillsMissingSettingsWithOtherRuntimeDefaults() {
        var options = sparse();
        for (String key : options.keySet()) {
            var partial = new RuntimeSampling(k -> k.equals(key) ? null : options.get(k));
            assertTrue(SparseSamplingReference.describe(partial, 2227, 1238).endsWith("configGate=n/a"), key);
        }
        var config = new RuntimeSampling(options::get);
        assertTrue(SparseSamplingReference.describe(config, 0, 1238).startsWith("preGateRate=n/a"));
        for (String invalid : new String[]{"NaN", "1e999", "1.2", "-1", "true", "0x1.0p0", ""}) {
            options.put("rtx.sparseRendering.quality", invalid);
            var partial = new RuntimeSampling(options::get);
            assertTrue(Float.isNaN(SparseSamplingReference.calculateSamplingRate(partial, 2227, 1238)));
        }
    }

    @Test void sparseEarlyExitsAndExplicitOverridesStayIndependentOfResolvedData(@TempDir Path dir) {
        var options = sparse();
        var reads = new HashSet<String>();
        var config = new RuntimeSampling(key -> {
            assertTrue(reads.add(key));
            return options.get(key);
        });
        assertTrue(reads.contains("rtx.sparseRendering.enableSparseAwareAlphaBlendSearch"));
        assertTrue(reads.contains("rtx.sparseRendering.perPixelRateNoiseSource"));
        String report = config.declarations(dir, Map.of(), key -> key.startsWith("RTX_SPARSE_RENDERING_") ? "secret" : null);
        assertTrue(report.contains("RTX_SPARSE_RENDERING_ENABLE"));
        assertTrue(report.contains("RTX_SPARSE_RENDERING_SAMPLING_RATE"));
        assertTrue(report.contains("RTX_SPARSE_RENDERING_QUALITY"));
        assertFalse(report.contains("secret"));
        assertTrue(SparseSamplingReference.describe(config, 2227, 1238).endsWith("check-device-and-capacity"));
        for (var entry : Map.of("rtx.sparseRendering.enableSparseRendering", "disabled",
                "rtx.enableRayReconstruction", "requires-DLSS-RR", "rtx.upscalerType", "requires-DLSS-RR",
                "rtx.integrateIndirectMode", "ReSTIR-GI").entrySet()) {
            var changed = new RuntimeSampling(k -> !k.equals(entry.getKey()) ? options.get(k) : switch (k) {
                case "rtx.upscalerType" -> "3";
                case "rtx.integrateIndirectMode" -> "1";
                default -> "False";
            });
            assertTrue(SparseSamplingReference.describe(changed, 2227, 1238).endsWith(entry.getValue()));
        }
    }

    @Test void recordedRuntimeSampleKeepsUnavailableOptionsSeparateFromDisabledOptions() {
        var reads = new HashSet<String>();
        var report = new RuntimeSampling(key -> {
            assertTrue(reads.add(key), "read twice " + key);
            return switch (key) {
                case "rtx.di.initialSampleCount", "rtx.pathMaxBounces", "rtx.integrateIndirectMode" -> "3";
                case "rtx.di.spatialSamples" -> "2";
                case "rtx.di.enableSampleStealing", "rtx.dlfg.enable" -> "False";
                case "rtx.sparseRendering.quality" -> "0.3";
                case "rtx.sparseRendering.enableRtxdiReuseForInactivePixels" -> throw new IllegalArgumentException();
                case "rtx.di.enableTemporalReuse", "rtx.di.enableSpatialReuse", "rtx.useRTXDI" -> "True";
                case PrimaryRayQuery.GBUFFER -> "0";
                default -> null;
            };
        });
        String line = report.resolved();
        assertEquals("Ray Query (CS)", PrimaryRayQuery.describe(report::value));
        assertEquals("n/a", report.value("rtx.unknown"));
        assertTrue(line.contains("di.initialSampleCount=3"));
        assertTrue(line.contains("di.enableSampleStealing=False"));
        assertTrue(line.contains("sparseRendering.enableRtxdiReuseForInactivePixels=n/a"));
        assertTrue(line.contains("di.enableTemporalReuse=True di.enableSpatialReuse=True"));
        assertEquals(reads.size(), line.split(" ").length);
    }

    @Test void filesAreDeclarationsOnlyEvenWhenTheyDisagreeWithEachOtherAndTheRuntime(@TempDir Path dir)
            throws IOException {
        var sample = new RuntimeSampling(key -> key.equals("rtx.pathMaxBounces") ? "3" : null);
        String original = "\ufeffrtx.pathMaxBounces = 4 # profile\n# rtx.qualityDLSS=2\n"
                + "rtx.di.spatialSamples=2\nrtx.di.spatialSamples=3\nrtx.other=private\n"
                + "rtx.sparseRendering.enableRtxdiReuseForInactivePixels=True\n";
        Files.writeString(dir.resolve("rtx.conf"), original);
        Files.writeString(dir.resolve("user.conf"), "rtx.pathMaxBounces = 8\nrtx.qualityDLSS=private\n");
        var saved = Map.of(Option.INDIRECT_BOUNCES, "2", Option.FRAME_GENERATION, "0", Option.SATURATION, "1");
        String report = sample.declarations(dir, saved, key -> null);
        assertTrue(report.contains("rtx.conf[pathMaxBounces=4,di.spatialSamples=multiple,"));
        assertTrue(report.contains("user.conf[pathMaxBounces=8,qualityDLSS=specified]"));
        assertTrue(report.contains("saved.rtx.pathMaxBounces=2"));
        assertTrue(report.contains("saved.frameGenerationMultiplier=0"));
        assertFalse(report.contains("private"));
        assertFalse(report.contains("saturation"));
        assertTrue(report.contains("sparseRendering.enableRtxdiReuseForInactivePixels=True"));
        assertTrue(sample.resolved().contains("sparseRendering.enableRtxdiReuseForInactivePixels=n/a"));
        assertEquals("3", sample.value("rtx.pathMaxBounces"));
        assertEquals(original, Files.readString(dir.resolve("rtx.conf")));
    }

    @Test void redirectAndBrokenConfigAreVisibleWithoutFollowingPathsOrLeakingValues(@TempDir Path dir)
            throws IOException {
        var sample = new RuntimeSampling(key -> { throw new UnsatisfiedLinkError(); });
        assertEquals("none", sample.declarations(dir, Map.of(), key -> null));
        Files.writeString(dir.resolve("rtx.conf"), "rtx.pathMaxBounces=8");
        Files.writeString(dir.resolve("custom.conf"), "rtx.pathMaxBounces=5");
        Files.write(dir.resolve("dxvk.conf"), new byte[]{(byte) 0xff});
        var env = Map.of("DXVK_RTX_CONFIG_FILE", dir.resolve("custom.conf").toString(), "DXVK_USE_RTXDI", "private");
        String report = sample.declarations(dir, Map.of(), env::get);
        assertTrue(report.contains("DXVK_RTX_CONFIG_FILE"));
        assertTrue(report.contains("DXVK_USE_RTXDI"));
        assertTrue(report.contains("dxvk.conf[unavailable]"));
        assertFalse(report.contains("pathMaxBounces"));
        assertFalse(report.contains("custom.conf"));
        assertFalse(report.contains("private"));
        assertEquals("n/a", sample.value(PrimaryRayQuery.GBUFFER));
        assertEquals("sources-unavailable", sample.declarations(dir, Map.of(), key -> { throw new SecurityException(); }));
    }
}
