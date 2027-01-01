/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Near-field native RTX lit rain streaks and falling snowflakes around the camera.
 *
 * <p>Uses a non-emissive translucent {@code BLEND_TYPE_ALPHA} material so raindrops and
 * snowflakes within 11 blocks of the player genuinely catch RTX torchlight, beacons,
 * machine/wireless lights, and moonlight — and appear in glass/water/puddle reflections —
 * while leaving far precipitation to {@link RemixWeather}.</p>
 */
@Lwjgl3Aware
final class NativeWeatherPass implements AutoCloseable {
    private static final int RADIUS = 10;
    private static final int VERTICAL_SPAN = 14;
    private static final int MAX_PARTICLES = 320;
    private static final float RAIN_HALF_WIDTH = 0.016f;
    private static final float RAIN_HALF_HEIGHT = 0.28f;
    private static final float SNOW_HALF_SIZE = 0.055f;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x8100L);

    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();

    private long rainTexture;
    private long snowTexture;
    private Material rainMaterial;
    private Material snowMaterial;
    private InstanceInfoBlendEXT blend;
    private long blendPtr;
    private Mesh activeRainMesh;
    private Mesh activeSnowMesh;
    private int lastCount;

    private final float[] rainPos = new float[MAX_PARTICLES * 3];
    private final float[] snowPos = new float[MAX_PARTICLES * 3];

    NativeWeatherPass(MeshUploader uploader, RendererScene scene) {
        this.uploader = uploader;
        this.scene = scene;
        transform.setIdentity();
    }

    int lastParticleCount() { return lastCount; }

    int updateAndDraw(World world, SceneCamera camera, float partialTicks, boolean enabled) {
        retireMeshes();
        lastCount = 0;
        if (!enabled || world == null || camera == null || world.provider == null
                || world.provider.hasNoSky || world.provider.getWeatherRenderer() != null) {
            return 0;
        }
        float rainStrength = world.getRainStrength(partialTicks);
        if (rainStrength <= 0.05f) return 0;

        ensureMaterials();
        int camX = (int) Math.floor(camera.eyeX());
        int camY = (int) Math.floor(camera.eyeY());
        int camZ = (int) Math.floor(camera.eyeZ());
        int originX = camera.originX();
        int originZ = camera.originZ();
        double timeSec = ((double) world.getTotalWorldTime() + partialTicks) / 20.0;

        int rainCount = 0;
        int snowCount = 0;

        // Deterministic hashed columns around the camera so streaks fall smoothly without popping.
        for (int dz = -RADIUS; dz <= RADIUS; dz++) {
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                int distSq = dx * dx + dz * dz;
                if (distSq < 2 || distSq > RADIUS * RADIUS) continue;
                int wx = camX + dx;
                int wz = camZ + dz;
                int h = hash(wx, wz);
                if ((h & 3) != 0) continue; // sparse near-field density for crisp readability
                if (!world.blockExists(wx, 0, wz)) continue;
                int precipY = world.getPrecipitationHeight(wx, wz);
                if (precipY > camY + VERTICAL_SPAN / 2) continue;

                BiomeGenBase biome = world.getBiomeGenForCoords(wx, wz);
                if (biome == null || (!biome.canSpawnLightningBolt() && !biome.getEnableSnow())) continue;
                boolean snow = biome.getEnableSnow() || biome.getFloatTemperature(wx, Math.max(0, camY), wz) < 0.15f;

                float jitterX = ((h >>> 4) & 255) / 255.0f;
                float jitterZ = ((h >>> 12) & 255) / 255.0f;
                float phase = ((h >>> 20) & 255) / 255.0f;
                float speed = snow ? (1.4f + (phase * 0.6f)) : (11.5f + (phase * 3.0f));
                double fall = (timeSec * speed + phase * VERTICAL_SPAN) % VERTICAL_SPAN;
                float py = (float) (camY + VERTICAL_SPAN * 0.5 - fall);
                if (py < precipY + 0.15f) continue;

                float sx = (wx - originX) + jitterX;
                float sz = (wz - originZ) + jitterZ;
                if (snow) {
                    if (snowCount < MAX_PARTICLES) {
                        float drift = (float) Math.sin(timeSec * 2.0 + phase * 6.283) * 0.18f;
                        int idx = snowCount++ * 3;
                        snowPos[idx] = sx + drift;
                        snowPos[idx + 1] = py;
                        snowPos[idx + 2] = sz + drift * 0.6f;
                    }
                } else if (rainCount < MAX_PARTICLES) {
                    int idx = rainCount++ * 3;
                    rainPos[idx] = sx;
                    rainPos[idx + 1] = py;
                    rainPos[idx + 2] = sz;
                }
            }
        }

        var params = camera.parameters();
        float rx = params.right.x;
        float rz = params.right.z;
        float rLen = (float) Math.hypot(rx, rz);
        if (rLen > 1e-4f) {
            rx /= rLen;
            rz /= rLen;
        } else {
            rx = 1f;
            rz = 0f;
        }
        float nx = -params.forward.x;
        float ny = -params.forward.y;
        float nz = -params.forward.z;

        transform.setIdentity();
        if (rainCount > 0) {
            int alpha = Math.max(40, Math.min(180, Math.round(rainStrength * 145f)));
            int color = (alpha << 24) | (0xFF << 16) | (0xEE << 8) | 0xDC; // cool silver-blue tint (ABGR)
            activeRainMesh = buildBillboards(rainPos, rainCount, RAIN_HALF_WIDTH, RAIN_HALF_HEIGHT,
                    rx, rz, nx, ny, nz, color, rainMaterial);
            if (activeRainMesh != null) {
                activeRainMesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, blendPtr);
            }
        }
        if (snowCount > 0) {
            int alpha = Math.max(60, Math.min(220, Math.round(rainStrength * 200f)));
            int color = (alpha << 24) | 0x00FFFFFF;
            activeSnowMesh = buildBillboards(snowPos, snowCount, SNOW_HALF_SIZE, SNOW_HALF_SIZE,
                    rx, rz, nx, ny, nz, color, snowMaterial);
            if (activeSnowMesh != null) {
                activeSnowMesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, blendPtr);
            }
        }
        lastCount = rainCount + snowCount;
        return lastCount;
    }

    private Mesh buildBillboards(float[] positions, int count, float halfW, float halfH,
            float rx, float rz, float nx, float ny, float nz, int abgr, Material material) {
        int vertices = count * 4;
        float dx = rx * halfW;
        float dz = rz * halfW;
        var source = new MeshUploader.Source(vertices, false, MeshUploader.Topology.QUADS, out -> {
            for (int i = 0; i < count; i++) {
                int idx = i * 3;
                float cx = positions[idx];
                float cy = positions[idx + 1];
                float cz = positions[idx + 2];
                writeVertex(out, cx - dx, cy - halfH, cz - dz, nx, ny, nz, 0f, 1f, abgr);
                writeVertex(out, cx + dx, cy - halfH, cz + dz, nx, ny, nz, 1f, 1f, abgr);
                writeVertex(out, cx + dx, cy + halfH, cz + dz, nx, ny, nz, 1f, 0f, abgr);
                writeVertex(out, cx - dx, cy + halfH, cz - dz, nx, ny, nz, 0f, 0f, abgr);
            }
            out.flip();
            return new MeshUploader.WrittenSurface(vertices, material);
        });
        return uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
    }

    private static void writeVertex(ByteBuffer out, float x, float y, float z,
            float nx, float ny, float nz, float u, float v, int abgr) {
        int base = out.position();
        out.putFloat(base, x);
        out.putFloat(base + 4, y);
        out.putFloat(base + 8, z);
        out.putFloat(base + 12, nx);
        out.putFloat(base + 16, ny);
        out.putFloat(base + 20, nz);
        out.putFloat(base + 24, u);
        out.putFloat(base + 28, v);
        out.putInt(base + 32, abgr);
        out.putInt(base + 36, 0);
        out.putInt(base + 40, 0);
        out.putInt(base + 44, 0);
        out.putInt(base + 48, 0);
        out.putInt(base + 52, 0);
        out.putInt(base + 56, 0);
        out.putInt(base + 60, 0);
        out.position(base + HardcodedVertex.STRIDE);
    }

    private void ensureMaterials() {
        if (blend == null) {
            blend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(8);
            blend.alphaTestEnabled = 1;
            blend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER;
            blendPtr = blend.allocNative(0);
        }
        if (rainTexture == 0) {
            ByteBuffer px = MemoryUtil.memAlloc(8 * 16 * 4);
            try {
                for (int y = 0; y < 16; y++) {
                    float vy = (y + 0.5f) / 16.0f;
                    float vFade = (float) Math.sin(vy * Math.PI);
                    for (int x = 0; x < 8; x++) {
                        float vx = Math.abs((x + 0.5f) / 4.0f - 1.0f);
                        float hFade = Math.max(0f, 1.0f - vx);
                        int a = Math.round(vFade * hFade * hFade * 235.0f);
                        px.put((byte) 215).put((byte) 230).put((byte) 255).put((byte) a);
                    }
                }
                px.flip();
                rainTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(NEXT_HASH.getAndIncrement())
                        .size(8, 16)
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .pixelData(px)
                        .build());
            } finally {
                MemoryUtil.memFree(px);
            }
            rainMaterial = createWeatherMaterial(rainTexture, 0.25f);
        }
        if (snowTexture == 0) {
            ByteBuffer px = MemoryUtil.memAlloc(16 * 16 * 4);
            try {
                for (int y = 0; y < 16; y++) {
                    float dy = (y + 0.5f - 8.0f) / 7.5f;
                    for (int x = 0; x < 16; x++) {
                        float dx = (x + 0.5f - 8.0f) / 7.5f;
                        float r2 = dx * dx + dy * dy;
                        float fade = Math.max(0f, 1.0f - r2);
                        int a = Math.round(fade * fade * 245.0f);
                        px.put((byte) 245).put((byte) 250).put((byte) 255).put((byte) a);
                    }
                }
                px.flip();
                snowTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(NEXT_HASH.getAndIncrement())
                        .size(16, 16)
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .pixelData(px)
                        .build());
            } finally {
                MemoryUtil.memFree(px);
            }
            snowMaterial = createWeatherMaterial(snowTexture, 0.85f);
        }
    }

    private Material createWeatherMaterial(long tex, float roughness) {
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(roughness)
                .metallicConstant(0f)
                .blendEnabled(true)
                .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                .useDrawCallAlphaState(true)
                .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER)
                .alphaReferenceValue(8)
                .build();
        return scene.entityMaterials().create(MaterialInfo.builder()
                .hash(NEXT_HASH.getAndIncrement())
                .albedoTexture(tex)
                .filterMode(1)
                .opaqueExt(opaque)
                .build());
    }

    private void retireMeshes() {
        if (activeRainMesh != null) {
            activeRainMesh.retire();
            activeRainMesh = null;
        }
        if (activeSnowMesh != null) {
            activeSnowMesh.retire();
            activeSnowMesh = null;
        }
    }

    void clearWorld() {
        retireMeshes();
        lastCount = 0;
    }

    void releaseTextures() {
        retireMeshes();
        rainMaterial = null;
        snowMaterial = null;
        SceneCleanup.runAll(() -> {
            if (rainTexture != 0) scene.textures().destroy(rainTexture);
            rainTexture = 0;
        }, () -> {
            if (snowTexture != 0) scene.textures().destroy(snowTexture);
            snowTexture = 0;
        });
    }

    @Override
    public void close() {
        SceneCleanup.runAll(this::clearWorld, this::releaseTextures, () -> {
            if (blend != null) {
                blend.freeNative();
                blend = null;
                blendPtr = 0;
            }
        });
    }

    private static int hash(int x, int z) {
        int h = x * 374761393 + z * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return h ^ (h >>> 16);
    }
}
