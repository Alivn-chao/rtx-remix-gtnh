package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeSamplingTest {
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
