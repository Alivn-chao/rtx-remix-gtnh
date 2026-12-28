package com.nvidia.rtxremix.gtnh.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.regex.Pattern;

/** On-demand diagnostic. Each key is read once. The Runtime does not promise an atomic multi-key read. */
final class RuntimeSampling {
    private static final String[] SAMPLING = {
            "graphicsPreset", "raytraceModePreset", "renderPassGBufferRaytraceMode",
            "renderPassIntegrateDirectRaytraceMode", "renderPassIntegrateIndirectRaytraceMode",
            "gpuResidentScene", "sparseRendering.enableSparseRendering", "sparseRendering.quality",
            "sparseRendering.mode", "sparseRendering.enableRtxdiReuseForInactivePixels",
            "sparseRendering.samplingRate", "sparseRendering.enableAdaptiveSamplingRate",
            "sparseRendering.samplingRateResolutionExponent", "sparseRendering.maxSamplingRate",
            "sparseRendering.perPixelRateNoiseSource", "sparseRendering.enableSparseAwareAlphaBlendSearch",
            "sparseRendering.enableSparsePrimaryRayMissComposition",
            "sparseRendering.enableSparseVolumetricsPrimaryHit", "sparseRendering.enableSparseVolumetricsPrimaryMiss",
            "useRTXDI", "di.enableTemporalReuse", "di.enableSpatialReuse",
            "di.spatialSamples", "di.initialSampleCount", "di.enableSampleStealing",
            "di.enableRayTracedBiasCorrection", "di.enableTemporalBiasCorrection", "di.enableInitialVisibility",
            "di.enableBestLightSampling", "di.enableBestLightJitter",
            "spatiallyHashedRadianceCache.queryForThinOpaquePrimaryView", "integrateIndirectMode",
            "pathMinBounces", "pathMaxBounces",
            "upscalerType", "qualityDLSS", "enableRayReconstruction", "dlfg.enable"
    };

    private static final List<String> ENVIRONMENT = List.of(
            "DXVK_UPSCALER_TYPE", "DXVK_GRAPHICS_PRESET_TYPE", "DXVK_RAY_RECONSTRUCTION", "RTX_QUALITY_DLSS",
            "DXVK_PATH_TRACING_MIN_BOUNCES", "DXVK_PATH_TRACING_MAX_BOUNCES", "DXVK_USE_RTXDI",
            "RTX_SPARSE_RENDERING_MODE", "RTX_INTEGRATE_INDIRECT_MODE", "RTX_SPARSE_RENDERING_ENABLE",
            "RTX_SPARSE_RENDERING_PER_PIXEL_RATE_NOISE_SOURCE", "RTX_SPARSE_RENDERING_SAMPLING_RATE",
            "RTX_SPARSE_RENDERING_QUALITY", "RTX_SPARSE_RENDERING_DIRECT_LIGHTING_SAMPLING_RATE",
            "RTX_SPARSE_RENDERING_INDIRECT_LIGHTING_SAMPLING_RATE");
    private static final Pattern SCALAR = Pattern.compile("(?i)true|false|[+-]?(?:[0-9]+(?:[.][0-9]*)?|[.][0-9]+)(?:e[+-]?[0-9]+)?");
    private final Map<String, String> values = new LinkedHashMap<>();

    RuntimeSampling(Function<String, String> read) {
        for (String option : SAMPLING) {
            String key = "rtx." + option;
            String value;
            try {
                value = read.apply(key);
            } catch (RuntimeException | LinkageError ex) {
                value = null;
            }
            values.put(key, value == null || value.isBlank() ? "n/a" : value);
        }
    }

    String value(String key) { return values.getOrDefault(key, "n/a"); }

    float sparseNumber(String option, float minimum) {
        String number = value("rtx.sparseRendering." + option);
        if (number.length() > 32 || !SCALAR.matcher(number).matches()) return Float.NaN;
        try {
            float result = Float.parseFloat(number);
            return result >= minimum && result <= 1f ? result : Float.NaN;
        } catch (NumberFormatException invalid) {
            return Float.NaN;
        }
    }

    String resolved() {
        var result = new StringJoiner(" ");
        values.forEach((key, value) -> result.add(key.substring(4) + "=" + value));
        return result.toString();
    }

    // Report declarations separately from resolved values. Do not infer precedence, log arbitrary
    // config strings or follow redirects supplied by environment variables.
    String declarations(Path directory, Map<GraphicsSettings.Option, String> saved, Function<String, String> env) {
        var result = new StringJoiner(" ").setEmptyValue("none");
        try {
            for (String key : PrimaryRayQuery.OVERRIDES) if (env.apply(key) != null) result.add(key);
            for (String key : ENVIRONMENT) if (env.apply(key) != null) result.add(key);
            for (String file : PrimaryRayQuery.CONFIG_FILES) {
                if (file.equals("rtx.conf") && redirected(env, "DXVK_RTX_CONFIG_FILE")) continue;
                if (file.equals("dxvk.conf") && redirected(env, "DXVK_CONFIG_FILE")) continue;
                appendDeclarations(result, directory.resolve(file));
            }
        } catch (SecurityException unavailable) {
            result.add("sources-unavailable");
        }
        for (var option : GraphicsSettings.Option.values()) {
            if (!saved.containsKey(option)) continue;
            if (values.containsKey(option.key) || option == GraphicsSettings.Option.FRAME_GENERATION) {
                result.add("saved." + option.key + "=" + scalar(saved.get(option)));
            }
        }
        return result.toString();
    }

    private static boolean redirected(Function<String, String> env, String key) {
        String value = env.apply(key);
        return value != null && !value.isEmpty();
    }

    private void appendDeclarations(StringJoiner report, Path path) {
        if (Files.notExists(path)) return;
        String name = path.getFileName().toString();
        var entries = new LinkedHashMap<String, String>();
        if (!Files.isRegularFile(path)) {
            report.add(name + "[unavailable]");
            return;
        }
        try (var lines = Files.newBufferedReader(path)) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (line.startsWith("\ufeff")) line = line.substring(1);
                int split = line.indexOf('=');
                if (split < 0) continue;
                String key = line.substring(0, split).trim();
                if (!values.containsKey(key)) continue;
                int comment = line.indexOf('#', split + 1);
                String value = line.substring(split + 1, comment < 0 ? line.length() : comment).trim();
                entries.merge(key.substring(4), scalar(value), (old, next) -> old.equals(next) ? old : "multiple");
            }
        } catch (IOException | SecurityException error) {
            report.add(name + "[unavailable]");
            return;
        }
        if (entries.isEmpty()) return;
        var declared = new StringJoiner(",", name + "[", "]");
        entries.forEach((key, value) -> declared.add(key + "=" + value));
        report.add(declared.toString());
    }

    private static String scalar(String value) {
        return value != null && value.length() <= 32 && SCALAR.matcher(value).matches() ? value : "specified";
    }
}
