package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.RemixAPI;

import java.util.StringJoiner;

/** Applies the upstream rain and thunder look over the resolved clear-weather settings. */
final class WeatherLook {
    private static final String[] KEYS = {
            "rtx.volumetrics.transmittanceMeasurementDistanceMeters", "rtx.volumetrics.transmittanceColor",
            "rtx.localtonemap.shadows", "rtx.autoExposure.evMaxValue"
    };
    private static final float[] RAIN = {10f, 0.996f, 1.75f, -1f};
    private static final float[] THUNDER = {10f, 0.97f, 2f, -1f};
    private static final int STEPS = 32;

    private final RemixAPI api;
    private final String[] baseline = new String[KEYS.length];
    private int rain, thunder;
    private boolean disabled;

    WeatherLook(RemixAPI api) { this.api = api; }

    void update(float rainStrength, float thunderStrength) {
        int nextRain = Math.round(rainStrength * STEPS), nextThunder = Math.round(thunderStrength * STEPS);
        if (disabled || (rain == nextRain && thunder == nextThunder)) return;
        try {
            if (nextRain == 0 && nextThunder == 0) {
                restore();
                return;
            }
            if (rain == 0 && thunder == 0) {
                for (int i = 0; i < KEYS.length; i++) baseline[i] = api.getConfigVariableResolved(KEYS[i]);
            }
            for (int i = 0; i < KEYS.length; i++) {
                if (baseline[i] == null || baseline[i].isBlank()) continue;
                var resolved = new StringJoiner(", ");
                for (String component : baseline[i].split(",")) {
                    float clear = Float.parseFloat(component.trim());
                    float wet = clear + (RAIN[i] - clear) * nextRain / STEPS;
                    resolved.add(Float.toString(wet + (THUNDER[i] - wet) * nextThunder / STEPS));
                }
                api.setConfigVariable(KEYS[i], resolved.toString());
            }
            rain = nextRain;
            thunder = nextThunder;
        } catch (RuntimeException | LinkageError error) {
            disabled = true;
            RemixClient.LOG.warn("Unable to apply the RTX weather look.", error);
            restore();
        }
    }

    void restore() {
        rain = thunder = 0;
        for (int i = 0; i < KEYS.length; i++) {
            String value = baseline[i];
            baseline[i] = null;
            if (value == null || value.isBlank()) continue;
            try {
                api.setConfigVariable(KEYS[i], value);
            } catch (RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("Unable to restore the RTX clear-weather setting {}.", KEYS[i], error);
            }
        }
    }
}
