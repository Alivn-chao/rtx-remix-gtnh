package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.util.ResourceLocation;

import java.nio.ByteBuffer;

/** The paired dielectric material uses a normal map and the original diffuse texture. */
enum GlassFinish {
    SMOOTH(0f), PEBBLED(0.065f), SATIN(0.16f), PATTERNED(0.18f);

    private final float slope;

    GlassFinish(float slope) { this.slope = slope; }

    static GlassFinish sprite(ResourceLocation location) {
        String path = location.getResourcePath();
        return switch (location.getResourceDomain()) {
            case "galaxyspace" -> path.startsWith("overworld/blockfutureglass/futureglass_")
                    && !path.endsWith("_none") ? SATIN : null;
            case "tinker" -> !path.startsWith("glass/stained/") ? null
                    : path.endsWith("/glass_top") || path.endsWith("/glass_bottom") ? SMOOTH : PEBBLED;
            case "chisel" -> !path.startsWith("glassdyed/") ? null
                    : path.endsWith("-bubble") ? PEBBLED : path.endsWith("-forestry") ? PATTERNED : SMOOTH;
            default -> null;
        };
    }

    boolean hasDefaultNormal() { return slope != 0f; }

    static StainedGlassVolumes.Tint volumeTint(StainedGlassVolumes.Tint rgb, float strength) {
        return new StainedGlassVolumes.Tint(channel(rgb.red(), strength), channel(rgb.green(), strength),
                channel(rgb.blue(), strength));
    }

    private static float channel(float sampled, float strength) {
        return BlockLightColor.encodeSrgb(1f - strength * (1f - sampled));
    }

    void writeNormal(ByteBuffer output, int offset, int x, int y, int alpha, int alphaDx, int alphaDy) {
        float nx;
        float ny;
        if (this == PATTERNED) {
            // Emboss the existing print along its opacity edges.
            nx = -alphaDx * slope / 255f;
            ny = -alphaDy * slope / 255f;
        } else {
            // Keep clear texels and solid printed frames flat. Vary slope in the translucent surface.
            float coverage = 1f - Math.abs(2 * (alpha / 255f) - 1f);
            int seed = (x + 1) * 0x7feb352d ^ (y + 1) * 0x846ca68b;
            seed = (seed ^ seed >>> 16) * 0x7feb352d;
            seed ^= seed >>> 15;
            nx = noise(seed) * slope * coverage;
            ny = noise(seed >>> 8) * slope * coverage;
        }
        float oct = 1f / (1f + Math.abs(nx) + Math.abs(ny));
        output.put(offset, encode(nx * oct));
        output.put(offset + 1, encode(ny * oct));
        output.put(offset + 2, (byte) 255);
        output.put(offset + 3, (byte) 255);
    }

    private static float noise(int seed) { return (seed & 255) / 127.5f - 1f; }
    private static byte encode(float value) { return (byte) Math.round(127.5f * (value + 1f)); }
}
