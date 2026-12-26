package com.nvidia.rtxremix.gtnh.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** One startup transaction. Runtime automatic presets publish their own deferred G-buffer write. */
final class PrimaryRayQuery {
    static final String PRESET = "rtx.raytraceModePreset";
    static final String GBUFFER = "rtx.renderPassGBufferRaytraceMode";
    private static final String[] OVERRIDES = {
            "DXVK_RENDER_PASS_GBUFFER_RAYTRACE_MODE", "DXVK_RAYTRACE_MODE_PRESET_TYPE",
            "DXVK_RENDER_PASS_INTEGRATE_DIRECT_RAYTRACE_MODE", "DXVK_RENDER_PASS_INTEGRATE_INDIRECT_RAYTRACE_MODE",
            "DXVK_RTX_CONFIG_FILE", "DXVK_CONFIG_FILE", "DXVK_USE_CONF_FOR_EXE"
    };
    private static final String[] CONFIG_FILES = {"rtx.conf", "user.conf", "dxvk.conf"};
    private static final String[] SAMPLING = {
            "graphicsPreset", "raytraceModePreset", "renderPassGBufferRaytraceMode",
            "renderPassIntegrateDirectRaytraceMode", "renderPassIntegrateIndirectRaytraceMode",
            "gpuResidentScene", "sparseRendering.enableSparseRendering", "sparseRendering.quality",
            "sparseRendering.mode", "useRTXDI", "di.enableTemporalReuse", "di.enableSpatialReuse",
            "di.spatialSamples", "integrateIndirectMode", "pathMinBounces", "pathMaxBounces",
            "upscalerType", "qualityDLSS", "enableRayReconstruction", "dlfg.enable"
    };

    enum Result { WAIT, UNCHANGED, APPLIED, NOT_APPLIED }

    private boolean requested;
    private long lastFrame = -1;

    static PrimaryRayQuery create(Path directory, String request, Function<String, String> env) {
        if (!Boolean.parseBoolean(request)) return null;
        try {
            for (String key : OVERRIDES) {
                if (env.apply(key) != null) return null;
            }
            for (String file : CONFIG_FILES) {
                Path path = directory.resolve(file);
                if (Files.notExists(path)) continue;
                // The resolved value alone cannot distinguish a user-authored CS from the vendor default.
                try (var lines = Files.lines(path, StandardCharsets.UTF_8)) {
                    if (lines.anyMatch(PrimaryRayQuery::explicitMode)) return null;
                }
            }
        } catch (IOException | RuntimeException ex) {
            return null;
        }
        return new PrimaryRayQuery();
    }

    private static boolean explicitMode(String line) {
        if (line.startsWith("\ufeff")) line = line.substring(1);
        int split = line.indexOf('=');
        if (split < 0) return false;
        String key = line.substring(0, split).trim();
        // Auto drives all three passes. A mod-specific config may override any of them.
        return PRESET.equalsIgnoreCase(key) || GBUFFER.equalsIgnoreCase(key)
                || "rtx.renderPassIntegrateDirectRaytraceMode".equalsIgnoreCase(key)
                || "rtx.renderPassIntegrateIndirectRaytraceMode".equalsIgnoreCase(key)
                || "rtx.baseGameModRegex".equalsIgnoreCase(key)
                || "rtx.baseGameModPathRegex".equalsIgnoreCase(key);
    }

    static String describe(Function<String, String> read) {
        try {
            return switch (read.apply(GBUFFER)) {
                case "0" -> "Ray Query (CS)";
                case "1" -> "Ray Query (RGS)";
                case "2" -> "Trace Ray (RGS)";
                default -> "unknown";
            };
        } catch (RuntimeException | LinkageError ex) {
            return "unavailable";
        }
    }

    // Only requested by the status command. Keep unknown options distinct from disabled features.
    static String sampling(Function<String, String> read) {
        var report = new StringBuilder();
        for (String option : SAMPLING) {
            if (!report.isEmpty()) report.append(' ');
            report.append(option).append('=');
            String value;
            try {
                value = read.apply("rtx." + option);
            } catch (RuntimeException | LinkageError ex) {
                value = null;
            }
            report.append(value == null || value.isBlank() ? "n/a" : value);
        }
        return report.toString();
    }

    // Called before applying queued graphics changes. Wait for at least one successful frame
    // after the last queued change. Stop after readback, even if a higher layer won.
    Result advance(long completed, boolean queued, Function<String, String> read, BiConsumer<String, String> write) {
        if (queued || completed == 0) {
            lastFrame = completed;
            return Result.WAIT;
        }
        if (lastFrame == completed) return Result.WAIT;
        lastFrame = completed;
        String preset = read.apply(PRESET);
        String mode = read.apply(GBUFFER);
        if (requested) {
            return "0".equals(preset) && "1".equals(mode) ? Result.APPLIED : Result.NOT_APPLIED;
        }
        if (!"1".equals(preset) || !"0".equals(mode)) return Result.UNCHANGED;
        write.accept(PRESET, "0");
        try {
            write.accept(GBUFFER, "1");
        } catch (RuntimeException | LinkageError error) {
            try {
                write.accept(PRESET, "1");
            } catch (RuntimeException | LinkageError restore) {
                error.addSuppressed(restore);
            }
            throw error;
        }
        requested = true;
        return Result.WAIT;
    }
}
