package com.nvidia.rtxremix.gtnh.terrain;

import java.nio.ByteBuffer;

/** Subtle tangent-space detail for opaque surfaces that have no authored normal map. */
public enum SurfaceRelief {
    STONE(0.9f, 0.78f),
    POLISHED_STONE(0.35f, 0.61f),
    EARTH(0.55f, 0.94f),
    GRASS(0.32f, 0.90f),
    LEAVES(0.25f, 0.84f),
    WOOD(0.8f, 0.66f),
    MACHINE(0.7f, 0.49f),
    METAL_CHEST(0.65f, 0.38f),
    ENDER_CHEST(0.68f, 0.56f),
    LAMP_COVER(0.30f, 0.23f);

    private final float depth;
    private final float roughness;

    SurfaceRelief(float depth, float roughness) {
        this.depth = depth;
        this.roughness = roughness;
    }

    public float roughness() {
        return roughness;
    }

    public void writeNormal(ByteBuffer output, int offset, ByteBuffer albedo, int stride,
            int x, int y, int left, int top, int right, int bottom) {
        int center = (y * stride + x) * 4;
        float base = luma(albedo, center, 0f);
        // Clamp to this sprite and ignore transparent neighbours to keep silhouettes clean.
        float nx = depth * (luma(albedo, x > left ? center - 4 : center, base)
                - luma(albedo, x + 1 < right ? center + 4 : center, base));
        float ny = depth * (luma(albedo, y > top ? center - stride * 4 : center, base)
                - luma(albedo, y + 1 < bottom ? center + stride * 4 : center, base));
        nx = Math.min(0.27f, Math.max(-0.27f, nx));
        ny = Math.min(0.27f, Math.max(-0.27f, ny));
        float z = 1f / (float) Math.sqrt(1f + nx * nx + ny * ny);
        output.put(offset, encode(nx * z));
        output.put(offset + 1, encode(ny * z));
        output.put(offset + 2, (byte) Math.round(z * 255f));
        output.put(offset + 3, (byte) 255);
    }

    /** Writes tangent-space relief detail encoded as {@code RG8_UNORM} {@code NORMAL_OTH}. */
    void writeOctahedralNormal(ByteBuffer output, int offset, ByteBuffer albedo, int stride,
            int x, int y, int left, int top, int right, int bottom, byte[] rgScratch) {
        int center = (y * stride + x) * 4;
        float base = luma(albedo, center, 0f);
        float nx = depth * (luma(albedo, x > left ? center - 4 : center, base)
                - luma(albedo, x + 1 < right ? center + 4 : center, base));
        float ny = depth * (luma(albedo, y > top ? center - stride * 4 : center, base)
                - luma(albedo, y + 1 < bottom ? center + stride * 4 : center, base));
        nx = Math.min(0.27f, Math.max(-0.27f, nx));
        ny = Math.min(0.27f, Math.max(-0.27f, ny));
        com.nvidia.rtxremix.core.OctahedralNormal.encode(nx, ny, 1.0f, rgScratch, 0);
        output.put(offset, rgScratch[0]);
        output.put(offset + 1, rgScratch[1]);
    }

    static void writeAuthoredNormal(ByteBuffer output, int offset, int argb) {
        int red = argb >>> 16 & 255;
        int green = argb >>> 8 & 255;
        float nx = red / 127.5f - 1f;
        float ny = green / 127.5f - 1f;
        float nz = (float) Math.sqrt(Math.max(0f, 1f - nx * nx - ny * ny));
        // LabPBR and the RTX texture upload both use DirectX Y. Blue is reconstructed Z.
        output.put(offset, (byte) red);
        output.put(offset + 1, (byte) green);
        output.put(offset + 2, (byte) Math.round(nz * 255f));
        output.put(offset + 3, (byte) 255);
    }

    /** Writes a LabPBR DirectX normal texel encoded as {@code RG8_UNORM} {@code NORMAL_OTH}. */
    static void writeAuthoredOctahedralNormal(ByteBuffer output, int offset, int argb, byte[] rgScratch) {
        com.nvidia.rtxremix.core.OctahedralNormal.fromDxNormal(
                argb >>> 16 & 255, argb >>> 8 & 255, -1, rgScratch, 0);
        output.put(offset, rgScratch[0]);
        output.put(offset + 1, rgScratch[1]);
    }

    static byte authoredRoughness(int argb) {
        float inverseSmoothness = 1f - (argb >>> 16 & 255) / 255f;
        return (byte) Math.round(inverseSmoothness * inverseSmoothness * 255f);
    }

    /** LabPBR 1.3 _s blue channel 65..255 maps linearly to SSS intensity 0..255; 0..64 is porosity. */
    static byte authoredSss(int argb) {
        int blue = argb & 255;
        return blue >= 65 ? (byte) Math.min(255, (blue - 65) * 255 / 190) : 0;
    }

    /** Multiplies RGBA albedo RGB in-place by LabPBR _n blue-channel AO (0 = occluded, 255 = none). */
    static void applyAuthoredAo(ByteBuffer albedo, int offset, int ao) {
        if (ao >= 255) return;
        int clamped = Math.max(0, ao);
        albedo.put(offset, (byte) (Byte.toUnsignedInt(albedo.get(offset)) * clamped / 255));
        albedo.put(offset + 1, (byte) (Byte.toUnsignedInt(albedo.get(offset + 1)) * clamped / 255));
        albedo.put(offset + 2, (byte) (Byte.toUnsignedInt(albedo.get(offset + 2)) * clamped / 255));
    }

    private static float luma(ByteBuffer rgba, int offset, float transparent) {
        if (Byte.toUnsignedInt(rgba.get(offset + 3)) < 128) return transparent;
        return (54 * Byte.toUnsignedInt(rgba.get(offset)) + 183 * Byte.toUnsignedInt(rgba.get(offset + 1))
                + 19 * Byte.toUnsignedInt(rgba.get(offset + 2))) / (255f * 256f);
    }

    private static byte encode(float value) {
        return (byte) Math.round((value * 0.5f + 0.5f) * 255f);
    }
}
