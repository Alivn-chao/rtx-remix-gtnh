package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.util.ResourceLocation;

import java.nio.ByteBuffer;

/** The paired dielectric material uses a normal map and the original diffuse texture. */
enum GlassFinish {
    SMOOTH(0f), PEBBLED(0.065f), SATIN(0.16f), PATTERNED(0.18f), RELIEF(0.24f), BUBBLE(0.28f);

    private final float slope;

    GlassFinish(float slope) { this.slope = slope; }

    static GlassFinish sprite(ResourceLocation location) {
        String path = location.getResourcePath();
        return switch (location.getResourceDomain()) {
            case "ztones" -> path.startsWith("sets/glaxx/glaxx_") ? SMOOTH : null;
            case "galaxyspace" -> path.startsWith("overworld/blockfutureglass/futureglass_")
                    && !path.endsWith("_none") ? SATIN : null;
            case "tinker" -> !path.startsWith("glass/stained/") ? null
                    : path.endsWith("/glass_top") || path.endsWith("/glass_bottom") ? SMOOTH : PEBBLED;
            case "chisel" -> chiselFinish(path);
            default -> null;
        };
    }

    private static GlassFinish chiselFinish(String path) {
        if (path.startsWith("glassdyed/")) {
            if (path.endsWith("-bubble")) return BUBBLE;
            if (path.endsWith("-forestry")) return PATTERNED;
            if (path.endsWith("-panel") || path.endsWith("-panel-fancy")) return RELIEF;
            return SMOOTH;
        }
        if (path.startsWith("glasspanedyed/")) {
            if (path.endsWith("-top") || path.endsWith("-transparent-side")) return SMOOTH;
            if (path.endsWith("-bubble-side")) return BUBBLE;
            if (path.endsWith("-panel-side") || path.endsWith("-panel-fancy-side")
                    || path.endsWith("-quad-side") || path.endsWith("-quad-fancy-side")) return RELIEF;
            return SMOOTH;
        }
        return null;
    }

    boolean hasDefaultNormal() { return slope != 0f; }

    boolean usesTextureHeight() { return this == RELIEF || this == BUBBLE; }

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
            int seed = hash(x, y);
            nx = noise(seed) * slope * coverage;
            ny = noise(seed >>> 8) * slope * coverage;
        }
        writeOctahedral(output, offset, nx, ny);
    }

    void writeTexturedNormal(ByteBuffer output, int offset, ByteBuffer albedo, int atlasWidth,
            int sourceX, int sourceY, int originX, int originY, int endX, int endY) {
        int left = Math.max(originX, sourceX - 1);
        int right = Math.min(endX - 1, sourceX + 1);
        int up = Math.max(originY, sourceY - 1);
        int down = Math.min(endY - 1, sourceY + 1);
        float dx = height(albedo, atlasWidth, right, sourceY) - height(albedo, atlasWidth, left, sourceY);
        float dy = height(albedo, atlasWidth, sourceX, down) - height(albedo, atlasWidth, sourceX, up);
        float nx = -dx * slope;
        float ny = -dy * slope;
        if (this == BUBBLE) {
            int alpha = albedo.get((sourceY * atlasWidth + sourceX) * 4 + 3) & 255;
            float coverage = 1f - Math.abs(2 * (alpha / 255f) - 1f);
            int seed = hash(sourceX - originX, sourceY - originY);
            nx += noise(seed) * 0.03f * coverage;
            ny += noise(seed >>> 8) * 0.03f * coverage;
        }
        writeOctahedral(output, offset, nx, ny);
    }

    void writeNormalOth(ByteBuffer output, int offset, int x, int y, int alpha, int alphaDx, int alphaDy, byte[] rgScratch) {
        float nx;
        float ny;
        if (this == PATTERNED) {
            nx = -alphaDx * slope / 255f;
            ny = -alphaDy * slope / 255f;
        } else {
            float coverage = 1f - Math.abs(2 * (alpha / 255f) - 1f);
            int seed = hash(x, y);
            nx = noise(seed) * slope * coverage;
            ny = noise(seed >>> 8) * slope * coverage;
        }
        com.nvidia.rtxremix.core.OctahedralNormal.encode(nx, ny, 1.0f, rgScratch, 0);
        output.put(offset, rgScratch[0]);
        output.put(offset + 1, rgScratch[1]);
    }

    void writeTexturedNormalOth(ByteBuffer output, int offset, ByteBuffer albedo, int atlasWidth,
            int sourceX, int sourceY, int originX, int originY, int endX, int endY, byte[] rgScratch) {
        int left = Math.max(originX, sourceX - 1);
        int right = Math.min(endX - 1, sourceX + 1);
        int up = Math.max(originY, sourceY - 1);
        int down = Math.min(endY - 1, sourceY + 1);
        float dx = height(albedo, atlasWidth, right, sourceY) - height(albedo, atlasWidth, left, sourceY);
        float dy = height(albedo, atlasWidth, sourceX, down) - height(albedo, atlasWidth, sourceX, up);
        float nx = -dx * slope;
        float ny = -dy * slope;
        if (this == BUBBLE) {
            int alpha = albedo.get((sourceY * atlasWidth + sourceX) * 4 + 3) & 255;
            float coverage = 1f - Math.abs(2 * (alpha / 255f) - 1f);
            int seed = hash(sourceX - originX, sourceY - originY);
            nx += noise(seed) * 0.03f * coverage;
            ny += noise(seed >>> 8) * 0.03f * coverage;
        }
        com.nvidia.rtxremix.core.OctahedralNormal.encode(nx, ny, 1.0f, rgScratch, 0);
        output.put(offset, rgScratch[0]);
        output.put(offset + 1, rgScratch[1]);
    }

    private static float height(ByteBuffer albedo, int atlasWidth, int x, int y) {
        int index = (y * atlasWidth + x) * 4;
        int r = albedo.get(index) & 255;
        int g = albedo.get(index + 1) & 255;
        int b = albedo.get(index + 2) & 255;
        int a = albedo.get(index + 3) & 255;
        float luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
        return 0.55f * (a / 255f) + 0.45f * luma;
    }

    private static int hash(int x, int y) {
        int seed = (x + 1) * 0x7feb352d ^ (y + 1) * 0x846ca68b;
        seed = (seed ^ seed >>> 16) * 0x7feb352d;
        return seed ^ seed >>> 15;
    }

    private static void writeOctahedral(ByteBuffer output, int offset, float nx, float ny) {
        float oct = 1f / (1f + Math.abs(nx) + Math.abs(ny));
        output.put(offset, encode(nx * oct));
        output.put(offset + 1, encode(ny * oct));
        output.put(offset + 2, (byte) 255);
        output.put(offset + 3, (byte) 255);
    }

    private static float noise(int seed) { return (seed & 255) / 127.5f - 1f; }
    private static byte encode(float value) { return (byte) Math.round(127.5f * (value + 1f)); }
}
