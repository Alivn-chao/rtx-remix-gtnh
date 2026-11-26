package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.RemixTextureStore;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

@Lwjgl3Aware
final class WaterWaveNormals {
    static final int COLUMNS = 12;
    static final int ROWS = 10;
    private static final int TILE_PIXELS = 128;
    private static final int PHASE_COUNT = 4096;
    private static final int PHASE_MASK = PHASE_COUNT - 1;
    private static final float WAVE_SLOPE_SCALE = 0.39f;
    private static final Wave[] WAVES = {
            new Wave(3, 1, 4, 0.10f, 255), new Wave(4, -2, 6, 0.15f, 1120),
            new Wave(6, 3, 7, 0.18f, 647), new Wave(8, -1, 9, 0.16f, 3080),
            new Wave(9, 4, 11, 0.11f, 2710), new Wave(12, -5, 13, 0.10f, 1349),
            new Wave(15, 7, 15, 0.08f, 189), new Wave(18, -4, 17, 0.08f, 2190),
            new Wave(21, 6, 19, 0.055f, 3576), new Wave(16, -9, 18, 0.065f, 3981)
    };

    private WaterWaveNormals() {}

    static long upload(RemixTextureStore textures, long hash) {
        int width = TILE_PIXELS * COLUMNS, height = TILE_PIXELS * ROWS;
        var pixels = MemoryUtil.memAlloc(width * height * 2);
        try {
            generate(pixels, width);
            return textures.createFromMemory(TextureFromMemoryInfo.builder().hash(hash).size(width, height)
                    .format(TextureFormat.RG8_UNORM).purpose(TexturePurpose.NORMAL_OTH).pixelData(pixels).build());
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private static void generate(ByteBuffer pixels, int width) {
        float[] waveSlope = new float[PHASE_COUNT];
        for (int phase = 0; phase < PHASE_COUNT; phase++) {
            double angle = 2 * Math.PI * phase / PHASE_COUNT;
            // Steepen the crests while keeping the valleys wider and smoother.
            waveSlope[phase] = (float) (Math.sin(angle) + 0.28 * Math.sin(2 * angle));
        }
        int frames = COLUMNS * ROWS;
        int[] rowPhase = new int[WAVES.length];
        for (int frame = 0; frame < frames; frame++) {
            int tileX = (frame % COLUMNS) * TILE_PIXELS;
            int tileY = (frame / COLUMNS) * TILE_PIXELS;
            for (int y = 0; y < TILE_PIXELS; y++) {
                for (int i = 0; i < WAVES.length; i++) {
                    var wave = WAVES[i];
                    rowPhase[i] = wave.phase + wave.stepY * y - PHASE_COUNT * wave.cycles * frame / frames;
                }
                for (int x = 0; x < TILE_PIXELS; x++) {
                    float slopeX = 0, slopeY = 0;
                    for (int i = 0; i < WAVES.length; i++) {
                        var wave = WAVES[i];
                        float slope = waveSlope[(rowPhase[i] + x * wave.stepX) & PHASE_MASK];
                        slopeX += slope * wave.strengthX;
                        slopeY += slope * wave.strengthY;
                    }
                    int offset = ((tileY + y) * width + tileX + x) * 2;
                    // RG stores the tangent-space X/Y of the unit normal. Remix reconstructs Z.
                    float scale = 127.5f / (float) Math.sqrt(1 + slopeX * slopeX + slopeY * slopeY);
                    pixels.put(offset, (byte) Math.round(127.5f - slopeX * scale));
                    pixels.put(offset + 1, (byte) Math.round(127.5f - slopeY * scale));
                }
            }
        }
    }

    private static final class Wave {
        final int stepX, stepY, cycles, phase;
        final float strengthX, strengthY;

        Wave(int x, int y, int cycles, float strength, int phase) {
            stepX = x * (PHASE_COUNT / TILE_PIXELS);
            stepY = y * (PHASE_COUNT / TILE_PIXELS);
            this.cycles = cycles;
            this.phase = phase;
            float scale = WAVE_SLOPE_SCALE * strength / (float) Math.hypot(x, y);
            strengthX = scale * x;
            strengthY = scale * y;
        }
    }
}
