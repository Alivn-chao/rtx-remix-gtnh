package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static com.nvidia.rtxremix.gtnh.client.PrimaryRayQuery.*;
import static com.nvidia.rtxremix.gtnh.client.PrimaryRayQuery.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class RayQueryModeTest {
    @Test void automaticVendorPolicyWinsUnlessExplicitlyRequested(@TempDir Path dir) {
        assertNull(PrimaryRayQuery.create(dir, null, key -> null));
        assertNull(PrimaryRayQuery.create(dir, "false", key -> null));
        assertNotNull(PrimaryRayQuery.create(dir, "true", key -> null));
    }

    @Test void explicitExperimentStillHonorsCustomOrUnknownRuntimeModes() {
        for (var values : java.util.List.of(Map.of(PRESET, "0", GBUFFER, "0"),
                Map.of(PRESET, "1", GBUFFER, "2"), Map.<String, String>of())) {
            assertEquals(UNCHANGED, new PrimaryRayQuery().advance(2, false, values::get,
                    (key, value) -> fail("unexpected write")));
        }
    }

    @Test void startupWaitsForPresetAndReadsBackOnAnotherSubmittedFrame() {
        var query = new PrimaryRayQuery();
        var options = new HashMap<>(Map.of(PRESET, "1", GBUFFER, "0"));
        assertEquals(WAIT, query.advance(0, false, options::get, options::put));
        assertEquals(WAIT, query.advance(1, true, options::get, options::put));
        assertEquals(WAIT, query.advance(1, false, options::get, options::put));
        assertEquals("1", options.get(PRESET));
        assertEquals(WAIT, query.advance(2, false, options::get, options::put));
        assertEquals(Map.of(PRESET, "0", GBUFFER, "1"), options);
        assertEquals(WAIT, query.advance(2, false, options::get, options::put));
        assertEquals(APPLIED, query.advance(3, false, options::get, options::put));
        assertEquals("Ray Query (RGS)", PrimaryRayQuery.describe(options::get));
    }

    @Test void neverReassertsModeAgainstLaterOverride() {
        var options = new HashMap<>(Map.of(PRESET, "0", GBUFFER, "0"));
        var unchanged = new PrimaryRayQuery();
        assertEquals(UNCHANGED, unchanged.advance(7, false, options::get, options::put));
        options.put(PRESET, "1");
        var query = new PrimaryRayQuery();
        assertEquals(WAIT, query.advance(8, false, options::get, options::put));
        options.put(GBUFFER, "2");
        assertEquals(NOT_APPLIED, query.advance(9, false, options::get, options::put));
        assertEquals("Trace Ray (RGS)", PrimaryRayQuery.describe(options::get));
        assertEquals("unavailable", PrimaryRayQuery.describe(key -> { throw new IllegalStateException(); }));
    }

    @Test void failedWriteRestoresAuto() {
        var options = new HashMap<>(Map.of(PRESET, "1", GBUFFER, "0"));
        var query = new PrimaryRayQuery();
        assertThrows(IllegalArgumentException.class, () -> query.advance(5, false, options::get, (key, value) -> {
            if (key.equals(GBUFFER)) throw new IllegalArgumentException();
            options.put(key, value);
        }));
        assertEquals(Map.of(PRESET, "1", GBUFFER, "0"), options);
    }

    @Test void samplingReportUsesResolvedValuesAndSurvivesMissingOptions() {
        String report = new RuntimeSampling(key -> switch (key) {
            case GBUFFER -> "1";
            case "rtx.useRTXDI" -> "False";
            case "rtx.pathMaxBounces" -> "3";
            case "rtx.sparseRendering.quality" -> throw new IllegalArgumentException();
            default -> null;
        }).resolved();
        assertTrue(report.contains("renderPassGBufferRaytraceMode=1"));
        assertTrue(report.contains("sparseRendering.quality=n/a"));
        assertTrue(report.contains("useRTXDI=False"));
        assertTrue(report.contains("pathMaxBounces=3"));
    }

    @Test void configAndEnvironmentWinEvenWhenTheirValueMatchesTheDefault(@TempDir Path dir) throws IOException {
        assertNull(PrimaryRayQuery.create(dir, "true",
                key -> "DXVK_RENDER_PASS_GBUFFER_RAYTRACE_MODE".equals(key) ? "0" : null));
        assertNull(PrimaryRayQuery.create(dir, "true",
                key -> "DXVK_RTX_CONFIG_FILE".equals(key) ? "custom.conf" : null));
        Files.writeString(dir.resolve("rtx.conf"), "# " + GBUFFER + " = 0\nrtx.gpuResidentScene = True\n");
        assertNotNull(PrimaryRayQuery.create(dir, "true", key -> null));
        Files.writeString(dir.resolve("rtx.conf"), "\ufeff  " + GBUFFER + " = 0\n");
        assertNull(PrimaryRayQuery.create(dir, "true", key -> null));
        Files.writeString(dir.resolve("rtx.conf"), "");
        Files.writeString(dir.resolve("user.conf"), PRESET + "=1\n");
        assertNull(PrimaryRayQuery.create(dir, "true", key -> null));
    }

    @Test void honorsOtherPassesControlledByAutoAndUnknownConfigSources(@TempDir Path dir) throws IOException {
        assertNull(PrimaryRayQuery.create(dir, "true",
                key -> "DXVK_RENDER_PASS_INTEGRATE_INDIRECT_RAYTRACE_MODE".equals(key) ? "2" : null));
        assertNull(PrimaryRayQuery.create(dir, "true", key -> { throw new SecurityException(); }));
        Path config = dir.resolve("dxvk.conf");
        Files.writeString(config, "rtx.renderPassIntegrateDirectRaytraceMode = 0\n");
        assertNull(PrimaryRayQuery.create(dir, "true", key -> null));
        Files.writeString(config, "rtx.baseGameModPathRegex = custom\n");
        assertNull(PrimaryRayQuery.create(dir, "true", key -> null));
        Files.write(config, new byte[]{(byte) 0xff});
        assertNull(PrimaryRayQuery.create(dir, "true", key -> null));
    }
}
