/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 RTX Remix for Minecraft Community Edition contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Physical-shutter motion blur via Remix post-effects with DLSS Frame Generation
 * anti-jelly adaptation (off by default).
 *
 * <p>Ported from upstream Community Edition {@code CameraEffectsSettings}.</p>
 */
public final class CameraEffectsSettings {
    public static final int OFF = 0;
    public static final int STANDARD = 1;
    public static final int HIGH = 2;
    public static final int CINEMATIC = 3;
    public static final int ULTRA = 4;
    public static final int DEFAULT_QUALITY = OFF;

    public static final float DEFAULT_SHUTTER_MS = 1000.0f / 48.0f;
    public static final float MIN_SHUTTER_MS = 4.0f;
    public static final float MAX_SHUTTER_MS = 1000.0f / 24.0f;
    public static final float DEFAULT_MAX_BLUR = 0.06f;
    public static final float MIN_EXPOSURE_FRACTION = 0.05f;
    public static final float MAX_EXPOSURE_FRACTION = 3.0f;

    static final float EXPOSURE_WRITE_THRESHOLD = 0.02f;
    static final float FRAME_TIME_SMOOTHING = 0.10f;
    static final float INITIAL_FRAME_SECONDS = 1.0f / 60.0f;
    static final float MIN_FRAME_SECONDS = 1.0f / 1000.0f;
    static final float MAX_FRAME_SECONDS = 0.25f;

    static final float FG_JITTER_STRENGTH = 0.35f;
    static final float FG_MIN_SCALE_FPS = 30.0f;
    static final float FG_FULL_SCALE_FPS = 60.0f;
    static final float FG_MIN_FPS_SCALE = 0.35f;
    static final float FG_MIN_MOTION_SCALE = 0.40f;
    static final float FG_MAX_STREAK_PX = 32.0f;
    static final float FG_REFERENCE_VIEWPORT_WIDTH_PX = 1920.0f;
    static final float FG_MAX_EXPOSURE_FRACTION = 1.0f;
    static final float FG_SCALE_ATTACK_SECONDS = 0.08f;
    static final float FG_SCALE_RELEASE_SECONDS = 0.60f;
    static final float ANGULAR_SPEED_SMOOTHING_SECONDS = 0.03f;
    static final long FG_MIN_WRITE_INTERVAL_NANOS = 50_000_000L;

    public static final String ENABLE_KEY = "rtx.postfx.enable";
    public static final String MOTION_BLUR_KEY = "rtx.postfx.enableMotionBlur";
    public static final String CHROMATIC_ABERRATION_KEY = "rtx.postfx.enableChromaticAberration";
    public static final String VIGNETTE_KEY = "rtx.postfx.enableVignette";
    public static final String SAMPLE_COUNT_KEY = "rtx.postfx.motionBlurSampleCount";
    public static final String NOISE_SAMPLE_KEY = "rtx.postfx.enableMotionBlurNoiseSample";
    public static final String JITTER_KEY = "rtx.postfx.motionBlurJitterStrength";
    public static final String EMISSIVE_KEY = "rtx.postfx.enableMotionBlurEmissive";
    public static final String MIN_VELOCITY_KEY = "rtx.postfx.motionBlurMinimumVelocityThresholdInPixel";
    public static final String SHUTTER_KEY = "rtx.postfx.exposureFraction";
    public static final String MAX_BLUR_KEY = "rtx.postfx.blurDiameterFraction";

    private final BiConsumer<String, String> configWriter;
    private final Function<String, String> configReader;
    private boolean enabledParent;
    private boolean restoreChromatic, restoreVignette;
    private final boolean fgAdaptive;

    private int quality = DEFAULT_QUALITY;
    private float shutterMs = DEFAULT_SHUTTER_MS;
    private float maxBlur = DEFAULT_MAX_BLUR;
    private float smoothedFrameSeconds = INITIAL_FRAME_SECONDS;
    private long lastFrameNanos;
    private boolean hasLastFrame;
    private float writtenExposureFraction = -1.0f;
    private boolean frameGeneration;
    private float fgScale = -1.0f;
    private long lastAdaptedWriteNanos;
    private boolean adaptedWriteTimed;
    private float lastYawDegrees;
    private float lastPitchDegrees;
    private boolean hasLastAngles;
    private float angularSpeedDegreesPerSecond;

    public CameraEffectsSettings(BiConsumer<String, String> configWriter) {
        this(configWriter, key -> null);
    }

    public CameraEffectsSettings(BiConsumer<String, String> configWriter, Function<String, String> configReader) {
        this(configWriter, configReader,
                Boolean.parseBoolean(System.getProperty("rtxremix.motionBlur.fgAdaptive", "true")));
    }

    public CameraEffectsSettings(BiConsumer<String, String> configWriter, boolean fgAdaptive) {
        this(configWriter, key -> null, fgAdaptive);
    }

    private CameraEffectsSettings(BiConsumer<String, String> configWriter, Function<String, String> configReader,
                                  boolean fgAdaptive) {
        this.configWriter = configWriter;
        this.configReader = configReader;
        this.fgAdaptive = fgAdaptive;
    }

    public int getQuality() {
        return quality;
    }

    public void setQuality(int value) {
        quality = Math.max(OFF, Math.min(ULTRA, value));
        apply();
    }

    public void setFrameGeneration(boolean enabled) {
        if (frameGeneration == enabled) return;
        frameGeneration = enabled;
        fgScale = -1.0f;
        adaptedWriteTimed = false;
        if (quality != OFF) apply();
    }

    public void reapply() {
        apply();
    }

    /** Updates physical shutter exposure fraction and FG anti-jelly scale once per frame. */
    public void onFrame(long nowNanos, float yawDegrees, float pitchDegrees, float fovYDegrees, int viewportWidthPx) {
        float dt = INITIAL_FRAME_SECONDS;
        if (hasLastFrame) {
            dt = (nowNanos - lastFrameNanos) * 1.0e-9f;
            if (dt >= MIN_FRAME_SECONDS && dt <= MAX_FRAME_SECONDS) {
                smoothedFrameSeconds += (dt - smoothedFrameSeconds) * FRAME_TIME_SMOOTHING;
            } else {
                dt = smoothedFrameSeconds;
            }
        }
        lastFrameNanos = nowNanos;
        hasLastFrame = true;

        if (hasLastAngles && dt > 1.0e-5f) {
            float dYaw = wrapDeltaDegrees(yawDegrees - lastYawDegrees);
            float dPitch = pitchDegrees - lastPitchDegrees;
            float instantSpeed = (float) Math.hypot(dYaw, dPitch) / dt;
            float alpha = 1.0f - (float) Math.exp(-dt / ANGULAR_SPEED_SMOOTHING_SECONDS);
            angularSpeedDegreesPerSecond += (instantSpeed - angularSpeedDegreesPerSecond) * alpha;
        }
        lastYawDegrees = yawDegrees;
        lastPitchDegrees = pitchDegrees;
        hasLastAngles = true;

        if (quality == OFF) return;

        float physical = computePhysicalExposureFraction(shutterMs, smoothedFrameSeconds);
        float desired = physical;
        if (frameGeneration && fgAdaptive) {
            float targetScale = computeFgExposureScale(smoothedFrameSeconds, angularSpeedDegreesPerSecond,
                    fovYDegrees, viewportWidthPx);
            if (fgScale < 0.0f) {
                fgScale = targetScale;
            } else {
                float tau = targetScale < fgScale ? FG_SCALE_ATTACK_SECONDS : FG_SCALE_RELEASE_SECONDS;
                float blend = 1.0f - (float) Math.exp(-dt / tau);
                fgScale += (targetScale - fgScale) * blend;
            }
            desired = Math.min(FG_MAX_EXPOSURE_FRACTION, Math.max(MIN_EXPOSURE_FRACTION, physical * fgScale));
            if (adaptedWriteTimed && (nowNanos - lastAdaptedWriteNanos) < FG_MIN_WRITE_INTERVAL_NANOS) {
                return;
            }
        }

        if (writtenExposureFraction < 0.0f
                || Math.abs(desired - writtenExposureFraction) / Math.max(0.01f, writtenExposureFraction) >= EXPOSURE_WRITE_THRESHOLD) {
            writeExposureFraction(desired);
            if (frameGeneration && fgAdaptive) {
                lastAdaptedWriteNanos = nowNanos;
                adaptedWriteTimed = true;
            }
        }
    }

    public static float computePhysicalExposureFraction(float shutterMs, float frameSeconds) {
        float frameMs = Math.max(1.0f, frameSeconds * 1000.0f);
        float fraction = shutterMs / frameMs;
        return Math.max(MIN_EXPOSURE_FRACTION, Math.min(MAX_EXPOSURE_FRACTION, fraction));
    }

    public static float computeFgExposureScale(float frameSeconds, float angularSpeedDegPerSec,
            float fovYDegrees, int viewportWidthPx) {
        float fps = 1.0f / Math.max(MIN_FRAME_SECONDS, frameSeconds);
        float fpsT = clamp01((fps - FG_MIN_SCALE_FPS) / (FG_FULL_SCALE_FPS - FG_MIN_SCALE_FPS));
        float fpsScale = FG_MIN_FPS_SCALE + (1.0f - FG_MIN_FPS_SCALE) * fpsT;

        float width = viewportWidthPx > 0 ? viewportWidthPx : FG_REFERENCE_VIEWPORT_WIDTH_PX;
        float maxStreak = FG_MAX_STREAK_PX * (width / FG_REFERENCE_VIEWPORT_WIDTH_PX);
        float fov = Math.max(30.0f, Math.min(130.0f, fovYDegrees));
        float degPerFrame = angularSpeedDegPerSec * frameSeconds;
        float pxPerFrame = (degPerFrame / fov) * width;
        float motionScale = pxPerFrame > maxStreak
                ? Math.max(FG_MIN_MOTION_SCALE, maxStreak / pxPerFrame)
                : 1.0f;
        return Math.min(fpsScale, motionScale);
    }

    public static int sampleCount(int quality) {
        return switch (quality) {
            case STANDARD -> 4;
            case HIGH -> 6;
            case CINEMATIC -> 8;
            case ULTRA -> 12;
            default -> 4;
        };
    }

    private void apply() {
        if (quality == OFF) {
            write(MOTION_BLUR_KEY, "False");
            if (enabledParent) {
                write(ENABLE_KEY, "False");
                if (restoreChromatic) write(CHROMATIC_ABERRATION_KEY, "True");
                if (restoreVignette) write(VIGNETTE_KEY, "True");
                enabledParent = false;
            }
            writtenExposureFraction = -1.0f;
            return;
        }
        // The parent switch also gates vignette and chromatic aberration. Only mask those
        // effects when turning on a previously disabled parent, and restore their old flags.
        if (!enabledParent && Boolean.FALSE.equals(readFlag(ENABLE_KEY))) {
            restoreChromatic = Boolean.TRUE.equals(readFlag(CHROMATIC_ABERRATION_KEY));
            restoreVignette = Boolean.TRUE.equals(readFlag(VIGNETTE_KEY));
            enabledParent = true;
        }
        if (enabledParent) {
            if (restoreChromatic) write(CHROMATIC_ABERRATION_KEY, "False");
            if (restoreVignette) write(VIGNETTE_KEY, "False");
        }
        write(ENABLE_KEY, "True");
        write(MOTION_BLUR_KEY, "True");
        write(SAMPLE_COUNT_KEY, Integer.toString(sampleCount(quality)));
        write(NOISE_SAMPLE_KEY, "True");
        write(JITTER_KEY, formatFloat(frameGeneration && fgAdaptive ? FG_JITTER_STRENGTH : 0.6f));
        write(EMISSIVE_KEY, "True");
        write(MIN_VELOCITY_KEY, "0.5");
        write(MAX_BLUR_KEY, formatFloat(maxBlur));
        float fraction = computePhysicalExposureFraction(shutterMs, smoothedFrameSeconds);
        if (frameGeneration && fgAdaptive) {
            fraction = Math.min(FG_MAX_EXPOSURE_FRACTION, fraction * (fgScale > 0f ? fgScale : 0.7f));
        }
        writeExposureFraction(fraction);
    }

    private void writeExposureFraction(float fraction) {
        writtenExposureFraction = fraction;
        write(SHUTTER_KEY, formatFloat(fraction));
    }

    private Boolean readFlag(String key) {
        try {
            String value = configReader.apply(key);
            if ("1".equals(value) || "True".equalsIgnoreCase(value)) return true;
            if ("0".equals(value) || "False".equalsIgnoreCase(value)) return false;
        } catch (RuntimeException ignored) {
            // Some paired runtimes do not expose every resolved option.
        }
        return null;
    }

    private void write(String key, String value) {
        try {
            configWriter.accept(key, value);
        } catch (RuntimeException ignored) {}
    }

    private static String formatFloat(float v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static float wrapDeltaDegrees(float delta) {
        float d = delta % 360.0f;
        if (d > 180.0f) d -= 360.0f;
        if (d < -180.0f) d += 360.0f;
        return d;
    }

    private static float clamp01(float v) {
        return v <= 0.0f ? 0.0f : Math.min(1.0f, v);
    }
}
