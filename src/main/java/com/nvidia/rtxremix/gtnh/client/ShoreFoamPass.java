/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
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
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.ShoreFoamMath;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Animated RTX shoreline foam ribbons along water-to-solid-bank boundaries,
 * ported from NVIDIA RTX Remix Community Edition {@code ShoreFoam}.
 */
@Lwjgl3Aware
final class ShoreFoamPass implements AutoCloseable {
    private static final int SCAN_RADIUS = 36;
    private static final int SCAN_VERTICAL = 14;
    private static final int REBUILD_MOVE_THRESHOLD = 4;
    private static final int REBUILD_TICK_INTERVAL = 20;
    private static final int MAX_STRIPS = 4096;
    private static final int WHITE_COLOR = 0xFFFFFFFF;
    private static final int WRAP_CLAMP = 0;
    private static final int WRAP_REPEAT = 1;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x6000L);

    // Bitmask of cardinal solid shore sides: 1=North(-Z), 2=South(+Z), 4=West(-X), 8=East(+X)
    private static final int NORTH = 1;
    private static final int SOUTH = 2;
    private static final int WEST = 4;
    private static final int EAST = 8;

    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();

    private CompletableFuture<byte[]> spriteTask;
    private long foamTexture;
    private Material foamMaterial;
    private InstanceInfoBlendEXT decalBlend;
    private boolean initFailed;

    private int meshAnchorX = Integer.MIN_VALUE;
    private int meshAnchorZ = Integer.MIN_VALUE;
    private long lastBuildTick = Long.MIN_VALUE;
    private int lastWorldHash;
    private Mesh foamMesh;
    private int stripCount;

    private final int[] stripX = new int[MAX_STRIPS];
    private final int[] stripY = new int[MAX_STRIPS];
    private final int[] stripZ = new int[MAX_STRIPS];
    private final byte[] stripSide = new byte[MAX_STRIPS];
    private final float[] stripH00 = new float[MAX_STRIPS];
    private final float[] stripH10 = new float[MAX_STRIPS];
    private final float[] stripH01 = new float[MAX_STRIPS];
    private final float[] stripH11 = new float[MAX_STRIPS];

    ShoreFoamPass(MeshUploader uploader, RendererScene scene) {
        this.uploader = uploader;
        this.scene = scene;
        transform.setIdentity();
    }

    void updateAndDraw(World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ, boolean enabled) {
        if (!enabled || world == null || initFailed) {
            retireMesh();
            return;
        }
        if (!ensureAssetsReady()) return;

        int camX = (int) Math.floor(eyeX);
        int camY = (int) Math.floor(eyeY);
        int camZ = (int) Math.floor(eyeZ);
        int worldHash = System.identityHashCode(world);
        long tick = world.getTotalWorldTime();

        boolean needsRebuild = worldHash != lastWorldHash
                || Math.abs(camX - meshAnchorX) >= REBUILD_MOVE_THRESHOLD
                || Math.abs(camZ - meshAnchorZ) >= REBUILD_MOVE_THRESHOLD
                || Math.abs(tick - lastBuildTick) >= REBUILD_TICK_INTERVAL;
        if (needsRebuild) {
            rebuildMesh(world, camX, camY, camZ);
            lastWorldHash = worldHash;
            lastBuildTick = tick;
        }

        if (foamMesh != null && foamMesh.available() && stripCount > 0) {
            transform.setIdentity();
            transform.matrix[3] = (float) (meshAnchorX - originX);
            transform.matrix[11] = (float) (meshAnchorZ - originZ);
            foamMesh.draw(transform, InstanceCategoryBit.DECAL_STATIC, decalBlend.nativePtr);
        }
    }

    int stripCount() { return stripCount; }

    void clearWorld() {
        lastWorldHash = 0;
        lastBuildTick = Long.MIN_VALUE;
        meshAnchorX = Integer.MIN_VALUE;
        meshAnchorZ = Integer.MIN_VALUE;
        retireMesh();
    }

    void releaseTextures() {
        retireMesh();
        foamMaterial = null;
        SceneCleanup.runAll(
                () -> {
                    if (foamTexture != 0L) scene.textures().destroy(foamTexture);
                    foamTexture = 0L;
                },
                () -> {
                    if (decalBlend != null) decalBlend.freeNative();
                    decalBlend = null;
                });
    }

    @Override
    public void close() {
        clearWorld();
        releaseTextures();
    }

    private void retireMesh() {
        if (foamMesh != null) {
            foamMesh.retire();
            foamMesh = null;
        }
        stripCount = 0;
    }

    private boolean ensureAssetsReady() {
        if (foamMaterial != null && decalBlend != null) return true;
        if (initFailed) return false;
        if (spriteTask == null) {
            spriteTask = CompletableFuture.supplyAsync(ShoreFoamMath::generateSpriteSheet);
            return false;
        }
        if (!spriteTask.isDone()) return false;
        try {
            byte[] rgba = spriteTask.join();
            ByteBuffer nativeBuf = MemoryUtil.memAlloc(rgba.length);
            try {
                nativeBuf.put(rgba).flip();
                foamTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(NEXT_HASH.getAndIncrement())
                        .size(ShoreFoamMath.SHEET_WIDTH, ShoreFoamMath.SHEET_HEIGHT)
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .pixelData(nativeBuf)
                        .build());
            } finally {
                MemoryUtil.memFree(nativeBuf);
            }
            foamMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(foamTexture)
                    .filterMode(1)
                    .wrapMode(WRAP_REPEAT, WRAP_CLAMP)
                    .spriteSheetRow(ShoreFoamMath.SHEET_ROWS)
                    .spriteSheetCol(ShoreFoamMath.SHEET_COLUMNS)
                    .spriteSheetFps(ShoreFoamMath.FRAMES_PER_SECOND)
                    .opaqueExt(MaterialInfoOpaqueEXT.builder()
                            .albedoConstant(1f, 1f, 1f)
                            .roughnessConstant(0.55f)
                            .metallicConstant(0.0f)
                            .blendEnabled(true)
                            .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                            .useDrawCallAlphaState(false)
                            .build())
                    .build());
            decalBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(1);
            if (decalBlend.allocNative(0) == 0L) {
                throw new IllegalStateException("Unable to allocate shore foam decal blend state");
            }
            RemixClient.LOG.info("RTX Remix initialized procedural water shore foam ({}x{}, {} FPS).",
                    ShoreFoamMath.SHEET_WIDTH, ShoreFoamMath.SHEET_HEIGHT, ShoreFoamMath.FRAMES_PER_SECOND);
            return true;
        } catch (RuntimeException | LinkageError error) {
            initFailed = true;
            releaseTextures();
            RemixClient.LOG.warn("RTX Remix shore foam unavailable.", error);
            return false;
        } finally {
            spriteTask = null;
        }
    }

    private void rebuildMesh(World world, int camX, int camY, int camZ) {
        retireMesh();
        meshAnchorX = camX;
        meshAnchorZ = camZ;

        int minY = Math.max(1, camY - SCAN_VERTICAL);
        int maxY = Math.min(254, camY + SCAN_VERTICAL);
        int count = 0;

        for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS && count < MAX_STRIPS; dz++) {
            int bz = camZ + dz;
            for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS && count < MAX_STRIPS; dx++) {
                if (dx * dx + dz * dz > SCAN_RADIUS * SCAN_RADIUS) continue;
                int bx = camX + dx;
                if (!world.blockExists(bx, 64, bz)) continue;
                // Check surface water near precipitation height first (O(1) hit for lakes/oceans/rivers),
                // plus nearby cave/terrace pools within +-6 blocks of camera Y.
                int topY = world.getPrecipitationHeight(bx, bz) - 1;
                int foundY = findSurfaceWaterY(world, bx, bz, topY, minY, maxY, camY);
                if (foundY < 0) continue;

                int mask = 0;
                if (isSolidShore(world, bx, foundY, bz - 1)) mask |= NORTH;
                if (isSolidShore(world, bx, foundY, bz + 1)) mask |= SOUTH;
                if (isSolidShore(world, bx - 1, foundY, bz)) mask |= WEST;
                if (isSolidShore(world, bx + 1, foundY, bz)) mask |= EAST;
                if (mask == 0) continue;

                float h00 = cornerWaterHeight(world, bx, foundY, bz);
                float h10 = cornerWaterHeight(world, bx + 1, foundY, bz);
                float h01 = cornerWaterHeight(world, bx, foundY, bz + 1);
                float h11 = cornerWaterHeight(world, bx + 1, foundY, bz + 1);

                for (int side : new int[]{NORTH, SOUTH, WEST, EAST}) {
                    if ((mask & side) == 0 || count >= MAX_STRIPS) continue;
                    stripX[count] = bx;
                    stripY[count] = foundY;
                    stripZ[count] = bz;
                    stripSide[count] = (byte) side;
                    stripH00[count] = h00;
                    stripH10[count] = h10;
                    stripH01[count] = h01;
                    stripH11[count] = h11;
                    count++;
                }
            }
        }

        if (count == 0) return;
        int totalStrips = count;
        int vertices = totalStrips * 4;
        int anchorX = meshAnchorX;
        int anchorZ = meshAnchorZ;
        float invTile = 1.0f / ShoreFoamMath.TILE_BLOCKS;
        float w = ShoreFoamMath.WIDTH;
        float lift = ShoreFoamMath.LIFT;

        var source = new MeshUploader.Source(vertices, false, MeshUploader.Topology.QUADS, output -> {
            for (int i = 0; i < totalStrips; i++) {
                int bx = stripX[i];
                int by = stripY[i];
                int bz = stripZ[i];
                float rx = bx - anchorX;
                float rz = bz - anchorZ;
                float h00 = stripH00[i];
                float h10 = stripH10[i];
                float h01 = stripH01[i];
                float h11 = stripH11[i];
                int side = stripSide[i];

                if (side == NORTH) {
                    // Shore at z = 0, fades inward to z = w; along axis is X.
                    float u0 = bx * invTile;
                    float u1 = (bx + 1) * invTile;
                    float y00 = by + h00 + lift;
                    float y10 = by + h10 + lift;
                    float y0w = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, 0f, w) + lift;
                    float y1w = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, 1f, w) + lift;
                    writeVertex(output, rx, y00, rz, u0, ShoreFoamMath.V_SHORE);
                    writeVertex(output, rx, y0w, rz + w, u0, ShoreFoamMath.V_INNER);
                    writeVertex(output, rx + 1f, y1w, rz + w, u1, ShoreFoamMath.V_INNER);
                    writeVertex(output, rx + 1f, y10, rz, u1, ShoreFoamMath.V_SHORE);
                } else if (side == SOUTH) {
                    // Shore at z = 1, fades inward to z = 1 - w; along axis is X.
                    float u0 = bx * invTile;
                    float u1 = (bx + 1) * invTile;
                    float iw = 1f - w;
                    float y01 = by + h01 + lift;
                    float y11 = by + h11 + lift;
                    float y0w = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, 0f, iw) + lift;
                    float y1w = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, 1f, iw) + lift;
                    writeVertex(output, rx, y0w, rz + iw, u0, ShoreFoamMath.V_INNER);
                    writeVertex(output, rx, y01, rz + 1f, u0, ShoreFoamMath.V_SHORE);
                    writeVertex(output, rx + 1f, y11, rz + 1f, u1, ShoreFoamMath.V_SHORE);
                    writeVertex(output, rx + 1f, y1w, rz + iw, u1, ShoreFoamMath.V_INNER);
                } else if (side == WEST) {
                    // Shore at x = 0, fades inward to x = w; along axis is Z.
                    float u0 = bz * invTile;
                    float u1 = (bz + 1) * invTile;
                    float y00 = by + h00 + lift;
                    float y01 = by + h01 + lift;
                    float yw0 = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, w, 0f) + lift;
                    float yw1 = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, w, 1f) + lift;
                    writeVertex(output, rx, y00, rz, u0, ShoreFoamMath.V_SHORE);
                    writeVertex(output, rx, y01, rz + 1f, u1, ShoreFoamMath.V_SHORE);
                    writeVertex(output, rx + w, yw1, rz + 1f, u1, ShoreFoamMath.V_INNER);
                    writeVertex(output, rx + w, yw0, rz, u0, ShoreFoamMath.V_INNER);
                } else {
                    // EAST: Shore at x = 1, fades inward to x = 1 - w; along axis is Z.
                    float u0 = bz * invTile;
                    float u1 = (bz + 1) * invTile;
                    float iw = 1f - w;
                    float y10 = by + h10 + lift;
                    float y11 = by + h11 + lift;
                    float yw0 = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, iw, 0f) + lift;
                    float yw1 = by + ShoreFoamMath.interpolateCornerHeight(h00, h10, h01, h11, iw, 1f) + lift;
                    writeVertex(output, rx + iw, yw0, rz, u0, ShoreFoamMath.V_INNER);
                    writeVertex(output, rx + iw, yw1, rz + 1f, u1, ShoreFoamMath.V_INNER);
                    writeVertex(output, rx + 1f, y11, rz + 1f, u1, ShoreFoamMath.V_SHORE);
                    writeVertex(output, rx + 1f, y10, rz, u0, ShoreFoamMath.V_SHORE);
                }
            }
            output.flip();
            return new MeshUploader.WrittenSurface(vertices, foamMaterial);
        });
        foamMesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        stripCount = foamMesh != null ? totalStrips : 0;
    }

    private static int findSurfaceWaterY(World world, int bx, int bz, int topY, int minY, int maxY, int camY) {
        if (topY >= minY && topY <= maxY && isUncoveredWater(world, bx, topY, bz)) {
            return topY;
        }
        int lo = Math.max(minY, camY - 6);
        int hi = Math.min(maxY, camY + 6);
        for (int y = hi; y >= lo; y--) {
            if (isUncoveredWater(world, bx, y, bz)) return y;
        }
        return -1;
    }

    private static boolean isUncoveredWater(World world, int bx, int by, int bz) {
        Block block = world.getBlock(bx, by, bz);
        if (block != Blocks.water && block != Blocks.flowing_water) return false;
        Block above = world.getBlock(bx, by + 1, bz);
        return above.isAir(world, bx, by + 1, bz);
    }

    private static boolean isSolidShore(World world, int bx, int by, int bz) {
        Block block = world.getBlock(bx, by, bz);
        if (block == Blocks.water || block == Blocks.flowing_water || block.isAir(world, bx, by, bz)) {
            return false;
        }
        return block.getMaterial().isSolid();
    }

    private static float cornerWaterHeight(World world, int vx, int by, int bz) {
        int samples = 0;
        float sum = 0.0f;
        for (int oz = -1; oz <= 0; oz++) {
            for (int ox = -1; ox <= 0; ox++) {
                int bx = vx + ox;
                int cz = bz + oz;
                Block above = world.getBlock(bx, by + 1, cz);
                if (above == Blocks.water || above == Blocks.flowing_water) return 1.0f;
                Block b = world.getBlock(bx, by, cz);
                if (b == Blocks.water || b == Blocks.flowing_water) {
                    int meta = world.getBlockMetadata(bx, by, cz);
                    if (meta >= 8 || meta == 0) {
                        sum += 0.875f * 10.0f;
                        samples += 10;
                    } else {
                        float h = 1.0f - (meta + 1) / 9.0f;
                        sum += h;
                        samples++;
                    }
                } else if (!b.getMaterial().isSolid()) {
                    sum += 0.875f;
                    samples++;
                }
            }
        }
        return samples > 0 ? sum / samples : 0.875f;
    }

    private static void writeVertex(ByteBuffer out, float x, float y, float z, float u, float v) {
        int base = out.position();
        out.putFloat(base, x);
        out.putFloat(base + 4, y);
        out.putFloat(base + 8, z);
        out.putFloat(base + 12, 0.0f);
        out.putFloat(base + 16, 1.0f);
        out.putFloat(base + 20, 0.0f);
        out.putFloat(base + 24, u);
        out.putFloat(base + 28, v);
        out.putInt(base + 32, WHITE_COLOR);
        out.putInt(base + 36, 0);
        out.putInt(base + 40, 0);
        out.putInt(base + 44, 0);
        out.putInt(base + 48, 0);
        out.putInt(base + 52, 0);
        out.putInt(base + 56, 0);
        out.putInt(base + 60, 0);
        out.position(base + HardcodedVertex.STRIDE);
    }
}
